"""Что и когда присылать в Telegram.

* **Напоминания** — в те же моменты, что звонят устройства: срок минус каждое
  смещение напоминаний записи. У записи с суммой (платежа) — текст платежа и
  кнопка «Оплачено», у задачи — «Готово». В тихие часы сообщение приходит без
  звука, кроме критичного приоритета — то же правило, что у звонка.
* **Просроченный платёж** — раз в день, в то же время суток, что его срок,
  пока не нажмут «Оплачено» (как в платёжном боте), но не дольше двух месяцев.
  У платежа без напоминаний — молча.
* **Ответ ИИ** (этап 7) — когда ответ готов или не получился; начало ответа
  простым текстом, полностью — в карточке задачи.
* **Утренняя сводка** — в выбранное время: задачи на сегодня, просроченное,
  платежи на неделю. Опоздала больше чем на три часа (сервис лежал) — не
  приходит: утренняя сводка вечером только мешает.

Каждое сообщение сначала «столбится» в telegram_sent и только потом уходит:
после перезапуска сервиса второй раз то же самое не придёт. Напоминание,
пропущенное, пока сервис лежал, догоняется не дольше 15 минут.

Тексты задач в журнал не пишутся — только количество.
"""

from __future__ import annotations

import logging
import time as clock
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta, timezone
from typing import Any, Optional
from uuid import UUID

from ..api.items import ITEM_PAYLOAD
from ..crypto import DataKey
from ..db import connection
from ..keys import data_key
from ..reminders import CRITICAL, in_quiet_hours
from . import store, texts
from .client import BotApi, Forbidden, TelegramError

log = logging.getLogger("fmn.telegram")

WINDOW = timedelta(minutes=15)
OVERDUE_DAYS = 62
SUMMARY_LATE = timedelta(hours=3)
UPCOMING_DAYS = 30


@dataclass
class Outgoing:
    user_id: UUID
    chat_id: int
    kind: str
    fire_at: datetime
    text: str
    item_id: Optional[UUID] = None
    deadline_at: Optional[datetime] = None
    offset_min: Optional[int] = None
    button: Optional[str] = None
    silent: bool = False


@dataclass
class _Keys:
    """Ключи пользователей на один круг: расшифровка без повторного разворачивания."""

    conn: Any
    cache: dict[UUID, DataKey] = field(default_factory=dict)

    def __call__(self, user_id: UUID) -> DataKey:
        if user_id not in self.cache:
            self.cache[user_id] = data_key(self.conn, user_id)
        return self.cache[user_id]


def _content(keys: _Keys, row: dict[str, Any]) -> dict[str, Any]:
    return keys(row["user_id"]).decrypt_json(row["payload"], ITEM_PAYLOAD, row["id"])


def _silent(row: dict[str, Any], moment: datetime, priority: str = "normal") -> bool:
    if not row["quiet_enabled"] or priority == CRITICAL:
        return False
    local = moment.astimezone(texts.zone(row["timezone"])).time()
    return in_quiet_hours(local, row["quiet_from"], row["quiet_to"])


def _midnight(day: date, tz) -> datetime:
    return datetime.combine(day, time(0), tzinfo=tz).astimezone(timezone.utc)


# ------------------------------------------------------------------- напоминания

def reminders_due(conn, now: datetime) -> list[Outgoing]:
    rows = conn.execute(
        """
        select i.id, i.user_id, i.payload, i.deadline_at, i.priority, r.offset_min,
               i.deadline_at - make_interval(mins => r.offset_min) as fire_at,
               l.chat_id, u.timezone, u.quiet_enabled, u.quiet_from, u.quiet_to,
               coalesce(s.payments, true) as payments, coalesce(s.tasks, true) as tasks
          from telegram_links l
          join users u on u.id = l.user_id and u.disabled_at is null
          left join telegram_settings s on s.user_id = l.user_id
          join items i on i.user_id = l.user_id
         cross join lateral unnest(i.reminders) as r(offset_min)
         where i.deleted_at is null
           and i.status in ('planned', 'active')
           and i.deadline_at is not null
           and i.deadline_at - make_interval(mins => r.offset_min) <= %s
           and i.deadline_at - make_interval(mins => r.offset_min) > %s
           and not exists (
                 select 1 from telegram_sent t
                  where t.user_id = i.user_id and t.item_id = i.id and t.kind = 'remind'
                    and t.fire_at = i.deadline_at - make_interval(mins => r.offset_min))
         order by fire_at
         limit 200
        """,
        (now, now - WINDOW),
    ).fetchall()
    keys = _Keys(conn)
    out: list[Outgoing] = []
    for row in rows:
        content = _content(keys, row)
        tz = texts.zone(row["timezone"])
        amount = content.get("money")
        if amount:
            if not row["payments"]:
                continue
            text = texts.payment_reminder(content["title"], amount, row["deadline_at"], content.get("repeat"),
                                          row["offset_min"], tz, now)
            button = "✅ Оплачено"
        else:
            if not row["tasks"]:
                continue
            text = texts.task_reminder(content["title"], row["deadline_at"], row["offset_min"], row["priority"],
                                       tz, now)
            button = "✅ Готово"
        out.append(Outgoing(
            user_id=row["user_id"], chat_id=row["chat_id"], kind="remind", fire_at=row["fire_at"], text=text,
            item_id=row["id"], deadline_at=row["deadline_at"], offset_min=row["offset_min"], button=button,
            silent=_silent(row, row["fire_at"], row["priority"]),
        ))
    return out


def overdue_due(conn, now: datetime) -> list[Outgoing]:
    rows = conn.execute(
        """
        select i.id, i.user_id, i.payload, i.deadline_at, i.priority,
               l.chat_id, u.timezone, u.quiet_enabled, u.quiet_from, u.quiet_to
          from telegram_links l
          join users u on u.id = l.user_id and u.disabled_at is null
          left join telegram_settings s on s.user_id = l.user_id
          join items i on i.user_id = l.user_id
         where coalesce(s.payments, true)
           and i.deleted_at is null
           and i.status in ('planned', 'active')
           and i.deadline_at < %s
           and i.deadline_at > %s
           and cardinality(i.reminders) > 0
         order by i.deadline_at
         limit 500
        """,
        (now, now - timedelta(days=OVERDUE_DAYS)),
    ).fetchall()
    keys = _Keys(conn)
    out: list[Outgoing] = []
    for row in rows:
        tz = texts.zone(row["timezone"])
        local_now = now.astimezone(tz)
        local_deadline = row["deadline_at"].astimezone(tz)
        # В день срока хватает обычных напоминаний; дальше — раз в день в то же время.
        if local_now.date() <= local_deadline.date() or local_now.time() < local_deadline.time():
            continue
        content = _content(keys, row)
        amount = content.get("money")
        if not amount:
            continue
        out.append(Outgoing(
            user_id=row["user_id"], chat_id=row["chat_id"], kind="overdue",
            fire_at=_midnight(local_now.date(), tz), item_id=row["id"], deadline_at=row["deadline_at"],
            text=texts.payment_overdue(content["title"], amount, row["deadline_at"], content.get("repeat"), tz, now),
            button="✅ Оплачено", silent=_silent(row, now),
        ))
    return out


# ----------------------------------------------------------------------- сводка

def summary_text(conn, user_id: UUID, tz_name: str, now: datetime) -> str:
    tz = texts.zone(tz_name)
    today = now.astimezone(tz).date()
    rows = conn.execute(
        """
        select id, user_id, payload, deadline_at, priority
          from items
         where user_id = %s and deleted_at is null and status in ('planned', 'active')
           and deadline_at is not null and deadline_at > %s and deadline_at < %s
         order by deadline_at
         limit 300
        """,
        (user_id, now - timedelta(days=OVERDUE_DAYS), now + timedelta(days=UPCOMING_DAYS)),
    ).fetchall()
    keys = _Keys(conn)
    week_end = today + timedelta(days=7)
    tasks, overdue, payments, upcoming = [], [], [], []
    for row in rows:
        content = _content(keys, row)
        entry = {"title": content["title"], "deadline": row["deadline_at"], "priority": row["priority"],
                 "money": content.get("money")}
        day = row["deadline_at"].astimezone(tz).date()
        if entry["money"]:
            if day <= week_end:
                payments.append(entry)
            else:
                upcoming.append(entry)
        elif row["deadline_at"] < now:
            overdue.append(entry)
        elif day == today:
            tasks.append(entry)
        else:
            upcoming.append(entry)
    return texts.summary(today, tasks, overdue, payments, upcoming, tz)


def summaries_due(conn, now: datetime) -> list[Outgoing]:
    rows = conn.execute(
        """
        select l.user_id, l.chat_id, u.timezone, u.quiet_enabled, u.quiet_from, u.quiet_to,
               coalesce(s.summary_at, time '09:00') as summary_at
          from telegram_links l
          join users u on u.id = l.user_id and u.disabled_at is null
          left join telegram_settings s on s.user_id = l.user_id
         where coalesce(s.summary, true)
           and not exists (
                 select 1 from telegram_sent t
                  where t.user_id = l.user_id and t.kind = 'summary' and t.sent_at > %s)
        """,
        (now - timedelta(hours=20),),
    ).fetchall()
    out: list[Outgoing] = []
    for row in rows:
        tz = texts.zone(row["timezone"])
        local_now = now.astimezone(tz)
        start = datetime.combine(local_now.date(), row["summary_at"], tzinfo=tz)
        if not start <= local_now < start + SUMMARY_LATE:
            continue
        out.append(Outgoing(
            user_id=row["user_id"], chat_id=row["chat_id"], kind="summary",
            fire_at=_midnight(local_now.date(), tz), text=summary_text(conn, row["user_id"], row["timezone"], now),
            silent=_silent(row, now),
        ))
    return out


# --------------------------------------------------------------------- ответы ИИ

def ai_due(conn, now: datetime) -> list[Outgoing]:
    """Ответ ИИ готов (или не получился) — сообщение, если в Telegram это не выключено."""
    rows = conn.execute(
        """
        select j.item_id as id, j.user_id, j.request_id, j.status, j.finished_at, i.payload,
               l.chat_id, u.timezone, u.quiet_enabled, u.quiet_from, u.quiet_to
          from ai_jobs j
          join telegram_links l on l.user_id = j.user_id
          join users u on u.id = j.user_id and u.disabled_at is null
          left join telegram_settings s on s.user_id = j.user_id
          join items i on i.id = j.item_id and i.user_id = j.user_id and i.deleted_at is null
         where j.status in ('done', 'failed')
           and coalesce(s.ai, true)
           and j.finished_at <= %s and j.finished_at > %s
           and not exists (
                 select 1 from telegram_sent t
                  where t.user_id = j.user_id and t.item_id = j.item_id and t.kind = 'ai'
                    and t.fire_at = j.finished_at)
         order by j.finished_at
         limit 50
        """,
        (now, now - WINDOW),
    ).fetchall()
    keys = _Keys(conn)
    out: list[Outgoing] = []
    for row in rows:
        content = _content(keys, row)
        result = content.get("ai_result") or {}
        request_id = str(row["request_id"])
        if row["status"] == "done":
            answer = result.get("answer") or {}
            if answer.get("request_id") != request_id:
                continue  # ответ уже сменился новым
            text = texts.ai_ready(content["title"], answer)
        else:
            if result.get("request_id") != request_id or result.get("status") != "failed":
                continue
            text = texts.ai_failed(content["title"], result.get("error") or "")
        out.append(Outgoing(
            user_id=row["user_id"], chat_id=row["chat_id"], kind="ai", fire_at=row["finished_at"], text=text,
            item_id=row["id"], silent=_silent(row, now),
        ))
    return out


# --------------------------------------------------------------------- отправка

def keyboard(label: str, data: str) -> dict[str, Any]:
    return {"inline_keyboard": [[{"text": label, "callback_data": data}]]}


def deliver(api: BotApi, message: Outgoing) -> bool:
    """Застолбить, отправить, записать номер сообщения. False — не ушло."""
    with connection() as conn:
        sent_id = store.claim(conn, message.user_id, message.item_id, message.kind, message.fire_at,
                              message.chat_id, message.deadline_at, message.offset_min)
    if sent_id is None:
        return False
    try:
        result = api.call(
            "sendMessage", chat_id=message.chat_id, text=message.text, parse_mode="HTML",
            disable_notification=message.silent or None,
            link_preview_options={"is_disabled": True},
            reply_markup=keyboard(message.button, f"d:{sent_id}") if message.button else None,
        )
    except Forbidden:
        # Бота заблокировали или удалили чат: дальше писать туда бессмысленно.
        with connection() as conn:
            store.unlink_chat(conn, message.chat_id)
        log.warning("чат отвязан: Telegram больше не принимает сообщения для пользователя %s", message.user_id)
        return False
    except TelegramError as exc:
        if exc.code == 400:
            # Telegram отверг само сообщение: повтор не поможет, а крутиться каждые полминуты незачем.
            with connection() as conn:
                store.sent_ok(conn, sent_id, 0)
            log.warning("Telegram отверг сообщение (%s), больше не пробую: %s", message.kind, exc)
            return False
        with connection() as conn:
            store.unclaim(conn, sent_id)
        if exc.retry_after:
            clock.sleep(min(int(exc.retry_after), 30))
        log.warning("сообщение не отправлено, повторю: %s", exc)
        return False
    with connection() as conn:
        store.sent_ok(conn, sent_id, int(result["message_id"]))
    return True


def tick(api: BotApi, now: Optional[datetime] = None) -> int:
    """Один круг: всё, что пора прислать. Возвращает, сколько ушло."""
    now = now or datetime.now(timezone.utc)
    with connection() as conn:
        queue = reminders_due(conn, now) + overdue_due(conn, now) + summaries_due(conn, now) + ai_due(conn, now)
    sent = sum(1 for message in queue if deliver(api, message))
    if sent:
        log.info("отправлено в Telegram: %s", sent)
    return sent
