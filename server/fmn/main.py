"""Точка входа сервера forgetmenot."""

from __future__ import annotations

import logging
from contextlib import asynccontextmanager
from datetime import datetime, timezone

from fastapi import FastAPI
from fastapi.responses import JSONResponse

from . import db
from .api import auth, items
from .schemas import HealthOut

VERSION = "0.1.0"

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)-7s %(name)s: %(message)s",
)
log = logging.getLogger("fmn")


@asynccontextmanager
async def lifespan(app: FastAPI):
    # База может подниматься дольше, чем приложение: ждём и накатываем миграции.
    db.wait_for_database()
    db.migrate()
    log.info("forgetmenot %s готов", VERSION)
    yield
    log.info("остановка")


app = FastAPI(
    title="forgetmenot",
    version=VERSION,
    summary="Заметки с задачами, дедлайнами и напоминаниями",
    lifespan=lifespan,
    docs_url="/api/docs",
    openapi_url="/api/openapi.json",
)

app.include_router(auth.router, prefix="/api/v1")
app.include_router(items.router, prefix="/api/v1")


@app.get("/health", response_model=HealthOut, tags=["Служебное"], summary="Проверка живости")
def health() -> JSONResponse:
    """Отвечает всегда, но честно сообщает, если база недоступна.

    Этот адрес открыт без токена: по нему будет ходить внешняя проверка,
    которая сообщит в Telegram, что сервер перестал отвечать.
    """
    database_ok = True
    try:
        with db.connection() as conn:
            conn.execute("select 1")
    except Exception:  # noqa: BLE001 — здесь любая причина означает «нет базы»
        database_ok = False
        log.exception("проверка живости не смогла достучаться до базы")

    payload = HealthOut(
        status="ok" if database_ok else "degraded",
        database=database_ok,
        version=VERSION,
        time=datetime.now(timezone.utc),
    )
    return JSONResponse(
        status_code=200 if database_ok else 503,
        content=payload.model_dump(mode="json"),
    )
