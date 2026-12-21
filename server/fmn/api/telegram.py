"""Telegram в приложении (этап 6): привязка чата и что присылать.

Сам бот работает в отдельном сервисе (fmn/telegram). Здесь — только то, что
нужно экрану настроек: настроен ли бот на сервере, привязан ли чат, ссылка для
привязки и выбор уведомлений. Ссылка ведёт на t.me/<бот>?start=<код>: код
одноразовый, живёт 15 минут, в базе — только его хеш.
"""

from __future__ import annotations

from datetime import datetime, time
from typing import Optional

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel

from ..db import connection
from ..telegram import store
from .deps import Caller, current_caller

router = APIRouter(tags=["Telegram"])


class TelegramSettings(BaseModel):
    payments: bool = True
    tasks: bool = True
    summary: bool = True
    summary_at: time = time(9, 0)
    # Ответы ИИ (этап 7). Приложение 0.6 этого поля не знает и не присылает —
    # тогда остаётся как было.
    ai: Optional[bool] = None


class TelegramState(BaseModel):
    # Бот настроен на сервере и запущен: известно его имя.
    available: bool
    bot: Optional[str] = None
    linked: bool = False
    settings: TelegramSettings


class TelegramLink(BaseModel):
    url: str
    expires_at: datetime


def _state(conn, caller: Caller) -> TelegramState:
    username = store.bot_username(conn)
    value = store.load_settings(conn, caller.user_id)
    return TelegramState(
        available=bool(username),
        bot=f"@{username}" if username else None,
        linked=store.link_by_user(conn, caller.user_id) is not None,
        settings=TelegramSettings(payments=value.payments, tasks=value.tasks, summary=value.summary,
                                  summary_at=value.summary_at, ai=value.ai),
    )


@router.get("/telegram", response_model=TelegramState, summary="Telegram: состояние и настройки")
def get_state(caller: Caller = Depends(current_caller)) -> TelegramState:
    with connection() as conn:
        return _state(conn, caller)


@router.post("/telegram/link", response_model=TelegramLink, summary="Ссылка для привязки Telegram")
def create_link(caller: Caller = Depends(current_caller)) -> TelegramLink:
    with connection() as conn:
        username = store.bot_username(conn)
        if not username:
            raise HTTPException(status.HTTP_409_CONFLICT, "Telegram на сервере не настроен.")
        code, expires = store.new_link_code(conn, caller.user_id)
    return TelegramLink(url=f"https://t.me/{username}?start={code}", expires_at=expires)


@router.delete("/telegram/link", status_code=status.HTTP_204_NO_CONTENT, summary="Отвязать Telegram")
def delete_link(caller: Caller = Depends(current_caller)) -> None:
    with connection() as conn:
        store.unlink_user(conn, caller.user_id)


@router.put("/telegram/settings", response_model=TelegramState, summary="Что присылать в Telegram")
def put_settings(body: TelegramSettings, caller: Caller = Depends(current_caller)) -> TelegramState:
    with connection() as conn:
        ai = body.ai if body.ai is not None else store.load_settings(conn, caller.user_id).ai
        store.save_settings(conn, caller.user_id, store.Settings(
            payments=body.payments, tasks=body.tasks, summary=body.summary,
            summary_at=body.summary_at.replace(second=0, microsecond=0, tzinfo=None), ai=ai,
        ))
        return _state(conn, caller)
