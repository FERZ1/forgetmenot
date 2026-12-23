"""Обновления приложений по кнопке (0.9.0).

* PUT /releases/{platform}?version=…&build=…&notes=… — выложить сборку. Только с
  токеном выкладки (fmn release-token), его знает GitHub Actions. Тело — сам
  файл, без форм; у Windows в заголовке X-Fmn-Signature — подпись обновления
  (содержимое файла .sig от tauri build);
* GET /updates/{platform} — последний выпуск: версия, сборка, размер, sha256,
  что нового и адрес файла. Нет выпуска — 204. Формат подходит и программе
  обновления Tauri;
* GET /updates/{platform}/{build} — сам файл.

Скачивают устройства со своим обычным токеном: выпуски видны только тем, кто
вошёл на этот сервер.
"""

from __future__ import annotations

import hashlib
import logging
import os
import uuid
from typing import Optional

from fastapi import APIRouter, Depends, Header, HTTPException, Query, Request, Response, status
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import FileResponse, JSONResponse

from .. import releases
from ..config import settings
from ..db import connection
from .deps import Caller, current_caller

router = APIRouter(tags=["Обновления"])
log = logging.getLogger("fmn.releases")

MEDIA = {"android": "application/vnd.android.package-archive", "windows": "application/octet-stream"}


def _error(exc: releases.ReleaseError) -> HTTPException:
    return HTTPException(exc.status, exc.message)


@router.put("/releases/{platform}", status_code=status.HTTP_201_CREATED, summary="Выложить сборку")
async def upload(
    platform: str,
    request: Request,
    version: str = Query(..., max_length=20),
    build: int = Query(...),
    notes: str = Query(default="", max_length=8000),
    authorization: str = Header(default=""),
    x_fmn_signature: Optional[str] = Header(default=None),
) -> JSONResponse:
    # Токен — первым: без него сервер даже не смотрит, что ему прислали.
    def allowed() -> bool:
        with connection() as conn:
            return releases.token_ok(conn, authorization)

    if not await run_in_threadpool(allowed):
        log.warning("выкладка отклонена: неверный токен выкладки")
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Нужен токен выкладки (fmn release-token)",
                            headers={"WWW-Authenticate": "Bearer"})
    try:
        signature = releases.check_meta(platform, version, build, x_fmn_signature)
        await run_in_threadpool(releases.check_space)
    except releases.ReleaseError as exc:
        raise _error(exc) from None

    limit = settings().max_release_bytes
    part = releases.incoming() / f"{uuid.uuid4().hex}.part"
    digest = hashlib.sha256()
    size = 0
    head = b""
    try:
        with open(part, "wb") as handle:
            async for chunk in request.stream():
                if not chunk:
                    continue
                size += len(chunk)
                if size > limit:
                    raise HTTPException(status.HTTP_413_CONTENT_TOO_LARGE, "Файл больше допустимого (MAX_RELEASE_MB)")
                if len(head) < 8:
                    head = (head + chunk)[:8]
                digest.update(chunk)
                await run_in_threadpool(handle.write, chunk)
            await run_in_threadpool(handle.flush)
            await run_in_threadpool(os.fsync, handle.fileno())
        if size == 0:
            raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, "Пустой файл")
        try:
            releases.check_head(platform, head)
        except releases.ReleaseError as exc:
            raise _error(exc) from None

        sha256 = digest.hexdigest()

        def store() -> releases.Release:
            with connection() as conn:
                return releases.save(conn, platform, version, build, signature, releases.clean_notes(notes),
                                     part, size, sha256)

        release = await run_in_threadpool(store)
    finally:
        # Принятый файл уже переложен на место; здесь остаётся только недокачанный.
        try:
            part.unlink()
        except FileNotFoundError:
            pass

    log.info("выложена сборка %s %d (%s), %.1f МБ", platform, build, version, size / 1024 / 1024)
    return JSONResponse(release.describe(str(request.base_url)), status_code=status.HTTP_201_CREATED)


@router.get("/updates/{platform}", summary="Последний выпуск приложения")
def latest(platform: str, request: Request, caller: Caller = Depends(current_caller)) -> Response:
    try:
        releases.check_platform(platform)
    except releases.ReleaseError as exc:
        raise _error(exc) from None
    with connection() as conn:
        release = releases.latest(conn, platform)
    if release is None:
        return Response(status_code=status.HTTP_204_NO_CONTENT)
    return JSONResponse(release.describe(str(request.base_url)), headers={"Cache-Control": "no-store"})


@router.get("/updates/{platform}/{build}", summary="Скачать выпуск")
def download(platform: str, build: int, caller: Caller = Depends(current_caller)) -> Response:
    try:
        releases.check_platform(platform)
    except releases.ReleaseError as exc:
        raise _error(exc) from None
    with connection() as conn:
        release = releases.get(conn, platform, build)
    if release is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Такой сборки нет — спросите последний выпуск заново")
    path = release.path()
    if not path.is_file():
        log.error("файла выпуска нет на диске: %s", release.file_name)
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Файл выпуска потерян")
    log.info("сборку %s %d скачивает %s", platform, build, caller.login)
    extension = releases.PLATFORMS[platform][0]
    return FileResponse(
        path,
        media_type=MEDIA[platform],
        filename=f"forgetmenot-{release.version}-{release.build}{extension}",
        headers={"Cache-Control": "no-store"},
    )
