"""Команды бота и нажатия кнопок.

Бот отвечает только в личной переписке и только привязанному чату; чужому —
коротко, как подключиться, и не чаще раза в 10 минут. Нажатие кнопки
проверяется по базе: сообщение должно быть из этого чата и про эту запись, а
запись — ещё не закрытой и с тем же сроком, о котором было сообщение. Поэтому
подделанные данные кнопки ни к чему не приводят.
"""

from __future__ import annotations

import logging
import re
import time as clock
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any, Optional

from .. import item_actions
from ..db import connection
from ..keys import data_key
from . import notify, store, texts
from .client import BotApi, TelegramError

log = logging.getLogger("fmn.telegram")

STRANGER_PAUSE = 600.0
UNDO_TTL = timedelta(days=2)
_strangers: dict[int, float] = {}


def _send(api: BotApi, chat_id: int, text: str) -> None:
    try:
        api.call("sendMessage", chat_id=chat_id, text=text, parse_mode="HTML",
                 link_preview_options={"is_disabled": True})
    except TelegramError as exc:
        log.warning("ответ не отправлен: %s", exc)


def _stranger(api: BotApi, chat_id: int) -> None:
    last = _strangers.get(chat_id)
    now = clock.monotonic()
    if last is not None and now - last < STRANGER_PAUSE:
        return
    _strangers[chat_id] = now
    _send(api, chat_id, texts.STRANGER)


def _answer(api: BotApi, callback_id: str, text: str, alert: bool = False) -> None:
    try:
        api.call("answerCallbackQuery", callback_query_id=callback_id, text=text, show_alert=alert or None)
    except TelegramError as exc:
        log.warning("ответ на нажатие не отправлен: %s", exc)


def _edit(api: BotApi, message: dict[str, Any], text: str, markup: Optional[dict[str, Any]]) -> None:
    try:
        api.call("editMessageText", chat_id=message["chat"]["id"], message_id=message["message_id"],
                 text=text, entities=message.get("entities") or [],
                 link_preview_options={"is_disabled": True},
                 reply_markup=markup or {"inline_keyboard": []})
    except TelegramError as exc:
        log.warning("сообщение не изменено: %s", exc)


# ---------------------------------------------------------------------- команды

def on_message(api: BotApi, message: dict[str, Any], now: datetime) -> None:
    chat = message.get("chat") or {}
    if chat.get("type") != "private":
        return  # в группах бот молчит, даже на команды
    chat_id = int(chat["id"])
    text = (message.get("text") or "").strip()
    command, _, argument = text.partition(" ")
    command = command.split("@", 1)[0].lower()

    if command == "/start" and argument.strip():
        with connection() as conn:
            login = store.redeem_link_code(conn, argument.strip(), chat_id, now)
        if login:
            log.info("Telegram подключён для пользователя %s", login)
        _send(api, chat_id, texts.linked(login) if login else texts.LINK_EXPIRED)
        return

    with connection() as conn:
        link = store.link_by_chat(conn, chat_id)
    if link is None:
        _stranger(api, chat_id)
        return

    if command == "/stop":
        with connection() as conn:
            store.unlink_chat(conn, chat_id)
        _send(api, chat_id, texts.UNLINKED)
    elif command in ("/summary", "/today"):
        with connection() as conn:
            body = notify.summary_text(conn, link.user_id, link.timezone, now)
        _send(api, chat_id, body)
    else:
        _send(api, chat_id, texts.HELP)


# ----------------------------------------------------------------------- кнопки

def on_callback(api: BotApi, callback: dict[str, Any], now: datetime) -> None:
    data = callback.get("data") or ""
    message = callback.get("message") or {}
    chat_id = (message.get("chat") or {}).get("id")
    if chat_id is None:
        _answer(api, callback["id"], "Кнопка устарела")
        return
    with connection() as conn:
        link = store.link_by_chat(conn, int(chat_id))
    if link is None:
        _answer(api, callback["id"], "Этот чат больше не подключён к forgetmenot")
        return

    done = re.fullmatch(r"d:(\d{1,18})", data)
    undo = re.fullmatch(r"u:([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})", data)
    if done:
        _done(api, callback, message, link, int(done.group(1)), now)
    elif undo:
        _undo(api, callback, message, link, uuid.UUID(undo.group(1)), now)
    else:
        _answer(api, callback["id"], "Кнопка устарела")


def _done(api: BotApi, callback: dict[str, Any], message: dict[str, Any], link: store.Link, sent_id: int,
          now: datetime) -> None:
    with connection() as conn:
        sent = store.sent_row(conn, sent_id)
        if (sent is None or sent["user_id"] != link.user_id or sent["chat_id"] != link.chat_id
                or sent["item_id"] is None):
            result = None
        else:
            dk = data_key(conn, link.user_id)
            result = item_actions.complete(conn, dk, link.user_id, sent["item_id"], now,
                                           expect_deadline=sent["deadline_at"])
            if result is not None:
                if sent["kind"] == "remind" and sent["offset_min"] is not None:
                    # Звонящие устройства видят ответ и замолкают — как после «Готово» на другом устройстве.
                    conn.execute(
                        """
                        insert into reminder_acks (item_id, device_id, offset_min, action, acted_at, fire_at)
                             values (%s, null, %s, 'done', %s, %s)
                        """,
                        (sent["item_id"], sent["offset_min"], now, sent["fire_at"]),
                    )
                action_id = uuid.uuid4()
                conn.execute(
                    """
                    insert into telegram_actions (id, user_id, item_id, sent_id, before_enc, rev_after, expense_id)
                         values (%s, %s, %s, %s, %s, %s, %s)
                    """,
                    (action_id, link.user_id, sent["item_id"], sent_id,
                     dk.encrypt_json(result.before, "telegram-action", action_id), result.rev, result.expense_id),
                )
    if result is None:
        _answer(api, callback["id"], "Уже отмечено")
        _edit(api, message, message.get("text") or "", None)
        return

    tz = texts.zone(link.timezone)
    label = "Оплачено" if result.paid else "Готово"
    note = label
    if result.next_deadline is not None:
        note += f" · следующий раз {texts.day_label(result.next_deadline.astimezone(tz).date())}"
    _answer(api, callback["id"], f"{note} ✓")
    _edit(api, message, texts.stamped(message.get("text") or "", label, now, tz),
          notify.keyboard("↩️ Отменить", f"u:{action_id}"))


def _undo(api: BotApi, callback: dict[str, Any], message: dict[str, Any], link: store.Link, action_id: uuid.UUID,
          now: datetime) -> None:
    with connection() as conn:
        row = conn.execute(
            "select * from telegram_actions where id = %s and user_id = %s for update", (action_id, link.user_id)
        ).fetchone()
        ok = False
        sent = None
        if row is not None and row["undone_at"] is None and row["created_at"] > now - UNDO_TTL:
            dk = data_key(conn, link.user_id)
            before = dk.decrypt_json(row["before_enc"], "telegram-action", action_id)
            ok = item_actions.undo(conn, dk, link.user_id, row["item_id"], before, row["rev_after"], row["expense_id"])
            if ok:
                conn.execute("update telegram_actions set undone_at = %s where id = %s", (now, action_id))
                sent = store.sent_row(conn, row["sent_id"]) if row["sent_id"] else None
    if not ok:
        _answer(api, callback["id"], "Запись уже изменили в приложении — отмените там", alert=True)
        _edit(api, message, message.get("text") or "", None)
        return
    _answer(api, callback["id"], "Отменено")
    markup = None
    text = message.get("text") or ""
    if sent is not None:
        label = "✅ Оплачено" if texts.is_payment_text(text) else "✅ Готово"
        markup = notify.keyboard(label, f"d:{sent['id']}")
    _edit(api, message, texts.unstamped(text), markup)


def handle(api: BotApi, update: dict[str, Any], now: Optional[datetime] = None) -> None:
    now = now or datetime.now(timezone.utc)
    if "message" in update:
        on_message(api, update["message"], now)
    elif "callback_query" in update:
        on_callback(api, update["callback_query"], now)
