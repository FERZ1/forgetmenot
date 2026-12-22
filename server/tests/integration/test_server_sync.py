"""Записи-серверы (этап 8) в синхронизации на живом PostgreSQL."""

from __future__ import annotations

import uuid
from datetime import datetime, timedelta, timezone

import pytest

from .test_sync import NOW, as_input, change, device, iso, new_item, pull_all, sync

NODE = {
    "group": "ВПН", "hosting": "Hostoff", "location": "Нидерланды", "ip": "203.0.113.10",
    "specs": "2 CPU / 4 RAM / 60 SSD", "panel": "https://my.hostoff.example/servers/42",
}
MONTHLY = {"freq": "month", "every": 1, "days": [], "anchor": iso(NOW + timedelta(hours=5))}
PRICE = {"amount": 90000, "currency": "RUB", "category": "server"}


@pytest.fixture
def pair(client, make_user):
    user = make_user(f"srv_{uuid.uuid4().hex[:8]}")
    return device(client, user, "Samsung S23+"), device(client, user, "Рабочий ПК"), user


def test_server_reaches_the_other_device(client, pair):
    phone, pc, _ = pair
    item = new_item(title="NL-1 Remnawave", server=NODE, money=PRICE, repeat=MONTHLY, alert="quiet")
    reply = sync(client, phone, changes=[change(item)])
    assert reply["results"][0]["result"] == "ok", reply["results"]

    got = pull_all(client, pc)[0][item["id"]]
    assert got["server"] == NODE
    assert got["money"]["amount"] == 90000 and got["repeat"]["freq"] == "month"


def test_server_with_empty_fields_is_still_a_server(client, pair):
    phone, pc, _ = pair
    item = new_item(title="Новый сервер", deadline_at=None, reminders=[], server={})
    sync(client, phone, changes=[change(item)])
    got = pull_all(client, pc)[0][item["id"]]
    assert got["server"] == {key: "" for key in NODE}


def test_plain_item_is_not_a_server(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    assert pull_all(client, pc)[0][item["id"]]["server"] is None


def test_lines_are_cleaned(client, pair):
    phone, pc, _ = pair
    item = new_item(server={**NODE, "ip": "  203.0.113.10 \n 2001:db8::1 ", "group": "ВПН\t"})
    sync(client, phone, changes=[change(item)])
    got = pull_all(client, pc)[0][item["id"]]["server"]
    assert got["ip"] == "203.0.113.10 2001:db8::1" and got["group"] == "ВПН"


def test_old_app_does_not_wipe_the_server(client, pair):
    phone, pc, _ = pair
    item = new_item(title="NL-1", server=NODE)
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]

    # Приложение до этапа 8: поля server в правке нет.
    old = as_input(server)
    reply = sync(client, pc, changes=[change(dict(old, title="NL-1 Remnawave"), base=old, base_rev=server["rev"])])
    assert reply["results"][0]["result"] in ("ok", "merged"), reply["results"]
    after = pull_all(client, phone)[0][item["id"]]
    assert after["title"] == "NL-1 Remnawave" and after["server"] == NODE


def test_payment_becomes_a_server_and_back(client, pair):
    phone, pc, _ = pair
    payment = new_item(title="VPS Timeweb", money=PRICE, repeat=MONTHLY)
    sync(client, phone, changes=[change(payment)])
    server = pull_all(client, pc)[0][payment["id"]]
    base = dict(as_input(server), money=server["money"], repeat=server["repeat"], server=None)

    # «Сделать сервером» на компьютере — та же запись, без дублей.
    reply = sync(client, pc, changes=[change(dict(base, server=NODE), base=base, base_rev=server["rev"])])
    assert reply["results"][0]["result"] == "ok", reply["results"]
    after = pull_all(client, phone)[0][payment["id"]]
    assert after["server"] == NODE and after["money"]["amount"] == 90000

    # Убрать «сервер» — остаётся обычный платёж.
    base = dict(base, server=NODE)
    reply = sync(client, pc, changes=[change(dict(base, server=None), base=base, base_rev=after["rev"])])
    assert reply["results"][0]["result"] == "ok", reply["results"]
    assert pull_all(client, phone)[0][payment["id"]]["server"] is None


def test_different_edits_on_two_devices_conflict(client, pair):
    phone, pc, _ = pair
    item = new_item(title="NL-1", server=NODE)
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]
    base = dict(as_input(server), server=NODE)
    sync(client, phone, changes=[change(dict(base, server={**NODE, "ip": "10.0.0.1"}), base=base,
                                        base_rev=server["rev"])])
    reply = sync(client, pc, changes=[change(dict(base, server={**NODE, "ip": "10.0.0.2"}), base=base,
                                             base_rev=server["rev"])])
    assert reply["results"][0]["result"] == "conflict" and reply["results"][0]["detail"] == "server"


@pytest.mark.parametrize("bad", [
    {"panel": "javascript:alert(1)"},
    {"panel": "ftp://hoster.example"},
    {"panel": "https://hoster.example/a b"},
    {"group": "x" * 61},
    {"ip": "1" * 301},
])
def test_wrong_server_is_refused(client, pair, bad):
    phone, _, _ = pair
    response = client.post("/api/v1/sync", headers=phone,
                           json={"changes": [change(new_item(server={**NODE, **bad}))]})
    assert response.status_code == 422


def test_server_is_stored_encrypted(client, pair, sql):
    phone, _, _ = pair
    item = new_item(title="Сервер", server=NODE)
    sync(client, phone, changes=[change(item)])
    payload = bytes(sql.execute("select payload from items where id = %s", (item["id"],)).fetchone()["payload"])
    for plain in (b"203.0.113.10", b"Hostoff", b"hostoff", "Нидерланды".encode(), b"panel", b"specs"):
        assert plain not in payload


def test_paid_server_stays_a_server_and_the_expense_is_not_one(client, pair, sql):
    """«Оплачено» на сервере (кнопкой в Telegram): срок переезжает, трата — обычная трата."""
    from fmn import item_actions
    from fmn.db import connection
    from fmn.keys import data_key

    phone, pc, login = pair
    due = datetime.now(timezone.utc).replace(microsecond=0) + timedelta(hours=1)
    item = new_item(title="NL-1", deadline_at=iso(due), server=NODE, money=PRICE,
                    repeat={**MONTHLY, "anchor": iso(due)})
    sync(client, phone, changes=[change(item)])
    user_id = sql.execute("select id from users where login = %s", (login,)).fetchone()["id"]
    with connection() as conn:
        done = item_actions.complete(conn, data_key(conn, user_id), user_id, uuid.UUID(item["id"]),
                                     datetime.now(timezone.utc))
    assert done is not None and done.expense_id is not None

    items = pull_all(client, pc)[0]
    assert items[item["id"]]["server"] == NODE and items[item["id"]]["status"] in ("planned", "active")
    expense = items[str(done.expense_id)]
    assert expense["server"] is None and expense["money"]["of"] == item["id"]
