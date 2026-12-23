"""Точка входа сервера forgetmenot."""

from __future__ import annotations

import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse

from . import db, keys, security
from .api import ai, attachments, auth, calendar_feed, imports, items, sync, telegram
from .api import releases as releases_api
from .config import settings
from .crypto import DecryptionError, MasterKeyError

VERSION = "0.10.0"

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)-7s %(name)s: %(message)s",
)
log = logging.getLogger("fmn")


class RedactFeedTokens(logging.Filter):
    """Строка журнала доступа uvicorn несёт путь запроса, а в пути ленты
    календаря — токен, то есть пароль от неё. В журнал он не попадает."""

    def filter(self, record: logging.LogRecord) -> bool:
        if isinstance(record.args, tuple):
            record.args = tuple(calendar_feed.redact(a) if isinstance(a, str) else a for a in record.args)
        elif isinstance(record.msg, str):
            record.msg = calendar_feed.redact(record.msg)
        return True


logging.getLogger("uvicorn.access").addFilter(RedactFeedTokens())


@asynccontextmanager
async def lifespan(app: FastAPI):
    # Порядок важен. Сначала ключ: без него сервер не должен подниматься вовсе —
    # данные в базе зашифрованы, и работать с ними без ключа нельзя.
    keys.master_key()
    db.wait_for_database()
    db.migrate()
    # Затем проверка, что ключ подходит к этой базе: чужой ключ — отказ на старте,
    # а не ошибки на каждом запросе.
    with db.connection() as conn:
        keys.check_master_key(conn)
    security.warm_up()
    log.info("forgetmenot %s готов", VERSION)
    yield
    log.info("остановка")


_cfg = settings()

app = FastAPI(
    title="forgetmenot",
    version=VERSION,
    summary="Заметки с задачами, дедлайнами и напоминаниями",
    lifespan=lifespan,
    # Описание API — готовая карта для атакующего. По умолчанию выключено;
    # для разработки включается переменной EXPOSE_API_DOCS=1.
    docs_url="/api/docs" if _cfg.expose_api_docs else None,
    openapi_url="/api/openapi.json" if _cfg.expose_api_docs else None,
    redoc_url=None,
)


class RequestTooLarge(HTTPException):
    def __init__(self) -> None:
        super().__init__(status_code=413, detail="Запрос слишком большой")


class BodySizeLimit:
    """Потолок размера тела запроса.

    Основное ограничение стоит в Caddy. Это — второй рубеж на случай, если
    приложение когда-нибудь окажется доступно мимо прокси. Проверяется и
    заголовок Content-Length, и фактически прочитанный объём: тело без
    заголовка длины (передача кусками) тоже не пройдёт. Больше — только у
    загрузки файла вложения и у выкладки сборки (0.9.0), и только на их адресах.
    """

    UPLOAD_PREFIX = "/api/v1/attachments/"
    RELEASE_PREFIX = "/api/v1/releases/"

    def __init__(self, app, max_bytes: int, upload_bytes: int, release_bytes: int) -> None:
        self.app = app
        self.default_bytes = max_bytes
        self.upload_bytes = upload_bytes
        self.release_bytes = release_bytes

    def _limit(self, scope) -> int:
        if scope.get("method") != "PUT":
            return self.default_bytes
        path = scope.get("path", "")
        if path.startswith(self.UPLOAD_PREFIX):
            return self.upload_bytes
        if path.startswith(self.RELEASE_PREFIX):
            return self.release_bytes
        return self.default_bytes

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)

        max_bytes = self._limit(scope)

        for name, value in scope.get("headers", []):
            if name == b"content-length":
                try:
                    declared = int(value)
                except ValueError:
                    return await self._reply(scope, send, 400, "Неверный заголовок Content-Length")
                if declared > max_bytes:
                    return await self._reply(scope, send, 413, "Запрос слишком большой")

        received = 0

        async def limited_receive():
            nonlocal received
            message = await receive()
            if message["type"] == "http.request":
                received += len(message.get("body", b""))
                if received > max_bytes:
                    raise RequestTooLarge()
            return message

        await self.app(scope, limited_receive, send)

    @staticmethod
    async def _reply(scope, send, status_code: int, detail: str) -> None:
        async def no_body():
            return {"type": "http.disconnect"}
        response = JSONResponse({"detail": detail}, status_code=status_code)
        await response(scope, no_body, send)


app.add_middleware(BodySizeLimit, max_bytes=_cfg.max_request_bytes, upload_bytes=_cfg.max_attachment_bytes,
                   release_bytes=_cfg.max_release_bytes)

app.include_router(auth.router, prefix="/api/v1")
app.include_router(items.router, prefix="/api/v1")
app.include_router(sync.router, prefix="/api/v1")
app.include_router(attachments.router, prefix="/api/v1")
app.include_router(calendar_feed.router, prefix="/api/v1")
app.include_router(telegram.router, prefix="/api/v1")
app.include_router(imports.router, prefix="/api/v1")
app.include_router(ai.router, prefix="/api/v1")
app.include_router(releases_api.router, prefix="/api/v1")
# Адрес ленты — без /api/v1: его вставляют в календари, и он не должен
# меняться вместе с версией API.
app.include_router(calendar_feed.public)


@app.exception_handler(DecryptionError)
async def on_decryption_error(request: Request, exc: DecryptionError) -> JSONResponse:
    # Шифротекст не прошёл проверку целостности. Это не «неверный запрос»,
    # а сигнал, что данные в базе испорчены или подменены. Подробности — только
    # в журнал; наружу — ровно столько, чтобы было понятно, куда смотреть.
    log.error("проверка целостности не пройдена: %s %s — %s", request.method, request.url.path, exc)
    return JSONResponse(
        status_code=500,
        content={"detail": "Данные не прошли проверку целостности и не могут быть прочитаны. "
                           "Подробности в журнале сервера."},
    )


@app.exception_handler(MasterKeyError)
async def on_master_key_error(request: Request, exc: MasterKeyError) -> JSONResponse:
    log.error("проблема с мастер-ключом: %s", exc)
    return JSONResponse(status_code=500, content={"detail": "Сервер не может работать с ключом шифрования."})


@app.get("/health", include_in_schema=False)
def health() -> JSONResponse:
    """Открыт без токена: по нему ходит внешняя проверка доступности.

    Поэтому отдаёт только статус — без версии и времени: номер версии
    подсказал бы, какие известные уязвимости пробовать.
    """
    database_ok = True
    try:
        with db.connection() as conn:
            conn.execute("select 1")
    except Exception:  # noqa: BLE001 — здесь любая причина означает «нет базы»
        database_ok = False
        log.exception("проверка живости не смогла достучаться до базы")

    return JSONResponse(
        status_code=200 if database_ok else 503,
        content={"status": "ok" if database_ok else "degraded"},
    )
