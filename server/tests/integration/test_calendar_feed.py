"""Лента календаря .ics (этап 5) на живом PostgreSQL."""

from __future__ import annotations

import logging
import uuid
from datetime import datetime, timedelta, timezone

import pytest

from .test_sync import change, device, new_item, sync

UTC = timezone.utc
NOW = datetime.now(UTC).replace(second=0, microsecond=0)


def iso(moment: datetime) -> str:
    return moment.isoformat()


def stamp(moment: datetime) -> str:
    return moment.astimezone(UTC).strftime("%Y%m%dT%H%M%SZ")


def unfold(body: str) -> list[str]:
    """Строки ленты без переносов RFC 5545."""
    return body.replace("\r\n ", "").split("\r\n")


@pytest.fixture
def phone(client, make_user):
    user = make_user(f"feed_{uuid.uuid4().hex[:8]}")
    return device(client, user, "Samsung S23+")


def enable(client, headers) -> str:
    response = client.post("/api/v1/calendar-feed", headers=headers)
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["url"].endswith(body["path"])
    return body["path"]


def test_feed_is_off_until_enabled(client, phone):
    assert client.get("/api/v1/calendar-feed", headers=phone).json() == {
        "enabled": False, "created_at": None, "last_fetched_at": None, "last_fetched_from": None, "fetch_count": 0,
    }
    assert client.get("/ics/" + "A" * 43 + ".ics").status_code == 404
    assert client.get("/ics/коротко.ics").status_code == 404


def test_feed_shows_titles_and_times_only(client, phone):
    soon = NOW + timedelta(days=2)
    shown = new_item(title="Собрать ПК; Иванову, срочно", body="СЕКРЕТНЫЙ_ТЕКСТ", deadline_at=iso(soon))
    note = new_item(title="Заметка без срока", deadline_at=None, reminders=[])
    closed = new_item(title="Уже сделано", status="done", completed_at=iso(NOW))
    far = new_item(title="Через полгода", deadline_at=iso(NOW + timedelta(days=200)))
    old = new_item(title="Давно просрочено", deadline_at=iso(NOW - timedelta(days=60)))
    trashed = new_item(title="В корзине", deleted_at=iso(NOW))
    sync(client, phone, changes=[change(i) for i in (shown, note, closed, far, old, trashed)])

    path = enable(client, phone)
    response = client.get(path)
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/calendar")
    assert response.headers["cache-control"] == "no-store"
    lines = unfold(response.text)
    assert lines[0] == "BEGIN:VCALENDAR" and lines[-2] == "END:VCALENDAR"
    summaries = [line for line in lines if line.startswith("SUMMARY:")]
    assert summaries == ["SUMMARY:Собрать ПК\\; Иванову\\, срочно"]
    assert f"DTSTART:{stamp(soon)}" in lines
    assert f"UID:{shown['id']}@forgetmenot" in lines
    assert "СЕКРЕТНЫЙ_ТЕКСТ" not in response.text
    assert all(len(line.encode("utf-8")) <= 75 for line in response.text.split("\r\n"))


def test_recurring_task_shows_future_occurrences(client, phone):
    first = NOW + timedelta(days=1)
    rule = {"freq": "week", "every": 1, "days": [], "anchor": iso(first)}
    item = new_item(title="Проверить бэкапы", deadline_at=iso(first), repeat=rule, history=[])
    sync(client, phone, changes=[change(item)])
    lines = unfold(client.get(enable(client, phone)).text)
    starts = [line for line in lines if line.startswith("DTSTART:")]
    # Ближайший раз и все следующие в окне на три месяца вперёд (92 дня): 13–14 недель.
    assert starts[0] == f"DTSTART:{stamp(first)}"
    assert 13 <= len(starts) <= 14
    assert f"DTSTART:{stamp(first + timedelta(days=7))}" in lines
    assert len({line for line in lines if line.startswith("UID:")}) == len(starts)


def test_new_link_replaces_old_and_off_switch_works(client, phone):
    first = enable(client, phone)
    assert client.get(first).status_code == 200
    second = enable(client, phone)
    assert second != first
    assert client.get(first).status_code == 404
    assert client.get(second).status_code == 200

    assert client.delete("/api/v1/calendar-feed", headers=phone).status_code == 204
    assert client.get(second).status_code == 404
    assert client.get("/api/v1/calendar-feed", headers=phone).json()["enabled"] is False


def test_fetches_are_counted_and_shown_in_settings(client_from, client, phone):
    path = enable(client, phone)
    assert client_from("203.0.113.7").get(path).status_code == 200
    state = client.get("/api/v1/calendar-feed", headers=phone).json()
    assert state["enabled"] is True and state["fetch_count"] == 1
    assert state["last_fetched_from"] == "203.0.113.7"
    assert state["last_fetched_at"] is not None


def test_token_is_stored_only_as_hash(client, phone, sql):
    path = enable(client, phone)
    token = path.removeprefix("/ics/").removesuffix(".ics")
    rows = sql.execute("select token_hash from calendar_feeds").fetchall()
    assert all(token not in row["token_hash"] for row in rows)


def test_password_change_switches_the_feed_off(client, make_user):
    from fmn import cli

    user = make_user(f"feedpw_{uuid.uuid4().hex[:8]}")
    headers = device(client, user, "Samsung S23+")
    path = enable(client, headers)
    cli.main(["passwd", user, "--password", "новый-длинный-пароль-3"])
    assert client.get(path).status_code == 404


def test_access_log_never_carries_the_token():
    from fmn.main import RedactFeedTokens

    record = logging.LogRecord(
        "uvicorn.access", logging.INFO, __file__, 1, '%s - "%s %s HTTP/%s" %d',
        ("203.0.113.7:5000", "GET", "/ics/" + "x" * 43 + ".ics", "1.1", 200), None,
    )
    RedactFeedTokens().filter(record)
    assert "x" * 43 not in record.getMessage()
    assert "/ics/…" in record.getMessage()
