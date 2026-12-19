"""Содержимое вложений (этап 4).

Описание вложения — имя, тип, размер, отпечаток sha256 — едет вместе с записью
через /sync и сливается как набор. Здесь — только сам файл:

* PUT /attachments/{id} — загрузить содержимое. Принимается, только если
  описание уже пришло с записью и файл совпал с ним по размеру и отпечатку.
  Повторная загрузка того же файла ничего не делает: устройство может
  спокойно повторять её после обрыва связи;
* GET /attachments/{id} — скачать.

Файлы лежат на диске зашифрованными ключом пользователя (AES-256-GCM),
каждый привязан к своему id: файл, переложенный под чужое имя, не
расшифруется. Имени файла на диске нет — только id.

Файл передаётся сырым телом запроса, без форм: форма потребовала бы ещё одну
зависимость (python-multipart), у которой за год набралось шесть уязвимостей.
"""

from __future__ import annotations

import hashlib
import logging
import os
import shutil
import threading
from pathlib import Path
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from fastapi.concurrency import run_in_threadpool

from ..config import settings
from ..db import connection
from ..keys import data_key
from .deps import Caller, current_caller
from .items import ATTACHMENT_CONTENT, ATTACHMENT_SHA256

router = APIRouter(tags=["Вложения"])
log = logging.getLogger("fmn.attachments")

# Файл целиком держится в памяти при шифровании: не больше двух загрузок и
# четырёх скачиваний одновременно — это 25 МБ × 2 на каждую, с запасом в лимите контейнера.
_uploads = threading.BoundedSemaphore(2)
_downloads = threading.BoundedSemaphore(4)
_WAIT_SECONDS = 20

# Свободного места на диске должно остаться не меньше этого — база и журналы важнее файлов.
DISK_RESERVE = 2 * 1024 * 1024 * 1024


def _root() -> Path:
    return Path(settings().attachments_dir)


def _busy() -> HTTPException:
    return HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, "Сервер занят, повторите позже")


def _store(attachment_id: UUID, caller: Caller, content: bytes) -> None:
    cfg = settings()
    with connection() as conn:
        row = conn.execute(
            """
            select a.item_id, a.size_bytes, a.sha256_enc, a.storage_key, a.uploaded_at
              from attachments a
              join items i on i.id = a.item_id
             where a.id = %s and i.user_id = %s
               for update of a
            """,
            (attachment_id, caller.user_id),
        ).fetchone()
        if row is None:
            # Описание ещё не доехало (или это чужой файл): сначала /sync с записью.
            raise HTTPException(status.HTTP_404_NOT_FOUND, "Вложение не найдено")
        if row["uploaded_at"] is not None:
            return
        dk = data_key(conn, caller.user_id)
        expected = dk.decrypt_text(row["sha256_enc"], ATTACHMENT_SHA256, attachment_id) if row["sha256_enc"] else None
        if len(content) != row["size_bytes"] or hashlib.sha256(content).hexdigest() != expected:
            raise HTTPException(status.HTTP_409_CONFLICT, "Файл не совпадает с описанием вложения")

        used = conn.execute(
            """
            select coalesce(sum(a.size_bytes), 0) as used
              from attachments a join items i on i.id = a.item_id
             where i.user_id = %s and a.uploaded_at is not null
            """,
            (caller.user_id,),
        ).fetchone()["used"]
        if used + len(content) > cfg.attachments_quota_bytes:
            raise HTTPException(status.HTTP_507_INSUFFICIENT_STORAGE, "quota")

        root = _root()
        root.mkdir(parents=True, exist_ok=True)
        if shutil.disk_usage(root).free - len(content) < DISK_RESERVE:
            log.error("на диске заканчивается место — вложения больше не принимаются")
            raise HTTPException(status.HTTP_507_INSUFFICIENT_STORAGE, "disk")

        blob = dk.encrypt(content, ATTACHMENT_CONTENT, attachment_id)
        target = root / row["storage_key"]
        target.parent.mkdir(parents=True, exist_ok=True)
        part = target.with_name(target.name + ".part")
        with open(part, "wb") as handle:
            handle.write(blob)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(part, target)

        conn.execute("update attachments set uploaded_at = now() where id = %s", (attachment_id,))
        # Запись уходит на устройства заново: теперь файл можно скачать.
        conn.execute(
            "update items set updated_by_device = %s where id = %s", (caller.device_id, row["item_id"])
        )


@router.put("/attachments/{attachment_id}", status_code=status.HTTP_204_NO_CONTENT,
            summary="Загрузить содержимое вложения")
async def upload(attachment_id: UUID, request: Request, caller: Caller = Depends(current_caller)) -> Response:
    limit = settings().max_attachment_bytes
    chunks: list[bytes] = []
    received = 0
    async for chunk in request.stream():
        received += len(chunk)
        if received > limit:
            raise HTTPException(status.HTTP_413_CONTENT_TOO_LARGE, "Файл больше допустимого")
        chunks.append(chunk)
    content = b"".join(chunks)
    if not content:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, "Пустой файл")

    if not await run_in_threadpool(_uploads.acquire, True, _WAIT_SECONDS):
        raise _busy()
    try:
        await run_in_threadpool(_store, attachment_id, caller, content)
    finally:
        _uploads.release()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.get("/attachments/{attachment_id}", summary="Скачать вложение")
def download(attachment_id: UUID, caller: Caller = Depends(current_caller)) -> Response:
    if not _downloads.acquire(timeout=_WAIT_SECONDS):
        raise _busy()
    try:
        with connection() as conn:
            row = conn.execute(
                """
                select a.storage_key, a.uploaded_at
                  from attachments a
                  join items i on i.id = a.item_id
                 where a.id = %s and i.user_id = %s
                """,
                (attachment_id, caller.user_id),
            ).fetchone()
            if row is None:
                raise HTTPException(status.HTTP_404_NOT_FOUND, "Вложение не найдено")
            if row["uploaded_at"] is None:
                raise HTTPException(status.HTTP_409_CONFLICT, "not_uploaded")
            dk = data_key(conn, caller.user_id)
        path = _root() / row["storage_key"]
        try:
            blob = path.read_bytes()
        except FileNotFoundError:
            log.error("файла вложения нет на диске: %s", row["storage_key"])
            raise HTTPException(status.HTTP_404_NOT_FOUND, "Файл вложения потерян") from None
        content = dk.decrypt(blob, ATTACHMENT_CONTENT, attachment_id)
    finally:
        _downloads.release()
    return Response(
        content=content,
        media_type="application/octet-stream",
        headers={"Cache-Control": "no-store", "Content-Disposition": "attachment"},
    )
