"""Лента календаря .ics (этап 5).

Календари (Google, Samsung, Outlook) подписываются на ленту по ссылке и ходят
за ней сами, без входа. Поэтому вся защита — в неугадываемости ссылки, и
решения отсюда (спецификация, раздел 9):

* лента выключена, пока её не включили в приложении;
* в ссылке — свой длинный токен (256 бит), в базе — только его хеш; потеряли
  ссылку или она утекла — «новая ссылка», и старая перестаёт работать;
* наружу — только заголовок и время: ни текста, ни категорий, ни вложений;
* окно — месяц назад и три вперёд; выполненные и отменённые не показываются;
* обращения пишутся в журнал (без токена) и видны в настройках: когда и с
  какого адреса ленту забирали последний раз.

Подписка в Google Календаре означает, что заголовки задач забирают серверы
Google. Календарь на самом телефоне ходит напрямую.
"""

from __future__ import annotations

import ipaddress
import logging
import re
from datetime import datetime, timedelta, timezone
from typing import Any, Optional
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, Response
from pydantic import BaseModel

from ..config import settings
from ..db import connection
from ..keys import data_key
from ..recurrence import Rule, occurrences
from ..security import hash_token, new_feed_token
from .deps import Caller, current_caller
from .items import _content

log = logging.getLogger("fmn.calendar")

router = APIRouter(tags=["Лента календаря"])
public = APIRouter()

FEED_PREFIX = "/ics/"
# Токен — secrets.token_urlsafe(32): 43 знака из букв, цифр, «-» и «_».
TOKEN_RE = re.compile(r"[A-Za-z0-9_-]{40,64}")
WINDOW_BACK = timedelta(days=31)
WINDOW_AHEAD = timedelta(days=92)
EVENT_LENGTH = "PT15M"
MAX_EVENTS = 3000


class FeedState(BaseModel):
    enabled: bool
    created_at: Optional[datetime] = None
    last_fetched_at: Optional[datetime] = None
    last_fetched_from: Optional[str] = None
    fetch_count: int = 0


class FeedCreated(BaseModel):
    # Путь — к адресу сервера, который знает устройство; url — тот же адрес
    # целиком, от PUBLIC_URL из настроек сервера.
    path: str
    url: str
    created_at: datetime


# ------------------------------------------------------------- управление

@router.get("/calendar-feed", response_model=FeedState)
def feed_state(caller: Caller = Depends(current_caller)) -> FeedState:
    with connection() as conn:
        row = conn.execute(
            """
            select enabled, created_at, last_fetched_at, host(last_fetched_from) as last_fetched_from,
                   fetch_count
              from calendar_feeds where user_id = %s
            """,
            (caller.user_id,),
        ).fetchone()
    if row is None or not row["enabled"]:
        return FeedState(enabled=False)
    return FeedState(**row)


@router.post("/calendar-feed", response_model=FeedCreated)
def feed_create(caller: Caller = Depends(current_caller)) -> FeedCreated:
    """Включить ленту или выдать новую ссылку взамен старой.

    Токен виден только в этом ответе: в базе остаётся хеш, и показать ссылку
    второй раз сервер не сможет — её можно только заменить новой.
    """
    token, digest = new_feed_token()
    with connection() as conn:
        row = conn.execute(
            """
            insert into calendar_feeds (user_id, token_hash, enabled)
                 values (%s, %s, true)
            on conflict (user_id) do update
                  set token_hash = excluded.token_hash, enabled = true, created_at = now(),
                      last_fetched_at = null, last_fetched_from = null, fetch_count = 0
            returning created_at
            """,
            (caller.user_id, digest),
        ).fetchone()
    log.info("лента календаря: новая ссылка (пользователь %s)", caller.user_id)
    path = f"{FEED_PREFIX}{token}.ics"
    return FeedCreated(path=path, url=settings().public_url + path, created_at=row["created_at"])


@router.delete("/calendar-feed", status_code=204)
def feed_delete(caller: Caller = Depends(current_caller)) -> Response:
    with connection() as conn:
        conn.execute("delete from calendar_feeds where user_id = %s", (caller.user_id,))
    log.info("лента календаря выключена (пользователь %s)", caller.user_id)
    return Response(status_code=204)


# ------------------------------------------------------------------ лента

NOT_FOUND = HTTPException(status_code=404, detail="Не найдено")


@public.get(FEED_PREFIX + "{name}", include_in_schema=False)
def feed(name: str, request: Request) -> Response:
    token = name[:-4] if name.endswith(".ics") else name
    if not TOKEN_RE.fullmatch(token):
        raise NOT_FOUND
    address = _address(request)
    now = datetime.now(timezone.utc)

    with connection() as conn:
        owner = conn.execute(
            """
            select f.user_id
              from calendar_feeds f
              join users u on u.id = f.user_id
             where f.token_hash = %s and f.enabled and u.disabled_at is null
            """,
            (hash_token(token),),
        ).fetchone()
        if owner is None:
            raise NOT_FOUND
        user_id: UUID = owner["user_id"]
        dk = data_key(conn, user_id)
        rows = conn.execute(
            """
            select id, payload, deadline_at
              from items
             where user_id = %s and deleted_at is null and status in ('planned', 'active')
               and deadline_at is not null and deadline_at <= %s
             order by deadline_at, id
            """,
            (user_id, now + WINDOW_AHEAD),
        ).fetchall()
        events = _events(dk, rows, now)
        conn.execute(
            """
            update calendar_feeds
               set last_fetched_at = now(), last_fetched_from = %s::inet, fetch_count = fetch_count + 1
             where user_id = %s
            """,
            (address, user_id),
        )

    log.info("лента календаря отдана: пользователь %s, адрес %s, событий %d", user_id, address, len(events))
    body = render(events, now)
    return Response(
        content=body.encode("utf-8"),
        media_type="text/calendar; charset=utf-8",
        headers={
            "Cache-Control": "no-store",
            "X-Robots-Tag": "noindex, nofollow",
            "Content-Disposition": 'inline; filename="forgetmenot.ics"',
        },
    )


def _address(request: Request) -> Optional[str]:
    """Адрес того, кто забирает ленту (за Caddy — настоящий, см. X-Forwarded-For)."""
    host = request.client.host if request.client else None
    try:
        return str(ipaddress.ip_address(host)) if host else None
    except ValueError:
        return None


def _events(dk, rows: list[dict[str, Any]], now: datetime) -> list[tuple[str, datetime, str]]:
    """События ленты: (UID, начало, заголовок). Повторяющаяся задача даёт свой
    ближайший раз и все следующие до конца окна."""
    start, end = now - WINDOW_BACK, now + WINDOW_AHEAD
    events: list[tuple[str, datetime, str]] = []
    for row in rows:
        content = _content(dk, row)
        title = content["title"]
        deadline: datetime = row["deadline_at"]
        if deadline >= start:
            events.append((f"{row['id']}@forgetmenot", deadline, title))
        repeat = content.get("repeat")
        if repeat:
            try:
                rule = Rule.parse(repeat)
            except (KeyError, ValueError):
                continue
            for moment in occurrences(rule, deadline, end):
                if moment >= start:
                    events.append((f"{row['id']}-{_stamp(moment)}@forgetmenot", moment, title))
        if len(events) >= MAX_EVENTS:
            break
    return events[:MAX_EVENTS]


# -------------------------------------------------------------- формат .ics

def _stamp(moment: datetime) -> str:
    return moment.astimezone(timezone.utc).strftime("%Y%m%dT%H%M%SZ")


def escape(text: str) -> str:
    """Текст по RFC 5545: обратная косая, «;», «,» и переводы строк — экранируются."""
    text = text.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
    text = text.replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\\n")
    return "".join(ch for ch in text if ch == "\t" or ch >= " ")


def fold(line: str) -> str:
    """Строки длиннее 75 байт переносятся (CRLF и пробел), не разрывая символ UTF-8."""
    out: list[str] = []
    current, size = "", 0
    limit = 75
    for ch in line:
        width = len(ch.encode("utf-8"))
        if size + width > limit:
            out.append(current)
            current, size = " ", 1
            limit = 75
        current += ch
        size += width
    out.append(current)
    return "\r\n".join(out)


def render(events: list[tuple[str, datetime, str]], now: datetime) -> str:
    lines = [
        "BEGIN:VCALENDAR",
        "VERSION:2.0",
        "PRODID:-//forgetmenot//forgetmenot//RU",
        "CALSCALE:GREGORIAN",
        "METHOD:PUBLISH",
        "X-WR-CALNAME:forgetmenot",
        "X-WR-TIMEZONE:Europe/Moscow",
        "REFRESH-INTERVAL;VALUE=DURATION:PT1H",
        "X-PUBLISHED-TTL:PT1H",
    ]
    stamp = _stamp(now)
    for uid, start, title in events:
        lines += [
            "BEGIN:VEVENT",
            f"UID:{uid}",
            f"DTSTAMP:{stamp}",
            f"DTSTART:{_stamp(start)}",
            f"DURATION:{EVENT_LENGTH}",
            f"SUMMARY:{escape(title)}",
            # Задача не занимает время: календарь не должен считать его занятым.
            "TRANSP:TRANSPARENT",
            "END:VEVENT",
        ]
    lines.append("END:VCALENDAR")
    return "".join(fold(line) + "\r\n" for line in lines)


def redact(text: str) -> str:
    """Убрать токены лент из строки журнала: ссылка с токеном — тот же пароль."""
    return _FEED_PATH.sub(FEED_PREFIX + "…", text)


_FEED_PATH = re.compile(re.escape(FEED_PREFIX) + r"[^\s\"?/]+")
