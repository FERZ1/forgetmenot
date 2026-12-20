"""Суммы и способ напоминания (этап 6) в синхронизации на живом PostgreSQL."""

from __future__ import annotations

import uuid

import pytest

from .test_sync import as_input, change, device, new_item, pull_all, sync

VPS = {"amount": 59000, "currency": "RUB", "category": "server"}


@pytest.fixture
def pair(client, make_user):
    user = make_user(f"money_{uuid.uuid4().hex[:8]}")
    return device(client, user, "Samsung S23+"), device(client, user, "Рабочий ПК"), user


def test_amount_and_alert_reach_the_other_device(client, pair):
    phone, pc, _ = pair
    item = new_item(title="VPS Timeweb", money=VPS, alert="quiet")
    reply = sync(client, phone, changes=[change(item)])
    assert reply["results"][0]["result"] == "ok", reply["results"]

    got = pull_all(client, pc)[0][item["id"]]
    assert got["money"] == {**VPS, "of": None}
    assert got["alert"] == "quiet"


def test_item_without_amount_comes_back_plain(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    got = pull_all(client, pc)[0][item["id"]]
    assert got["money"] is None and got["alert"] == "ring"


def test_old_app_does_not_wipe_the_amount(client, pair):
    phone, pc, _ = pair
    item = new_item(title="VPS Timeweb", money=VPS, alert="quiet")
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]

    # Приложение до этапа 6: ни суммы, ни способа напоминания в правке нет.
    old = as_input(server)
    reply = sync(client, pc, changes=[change(dict(old, title="VPS Timeweb, Москва"), base=old,
                                             base_rev=server["rev"])])
    assert reply["results"][0]["result"] in ("ok", "merged"), reply["results"]

    after = pull_all(client, phone)[0][item["id"]]
    assert after["title"] == "VPS Timeweb, Москва"
    assert after["money"]["amount"] == 59000 and after["alert"] == "quiet"


def test_removing_the_amount_reaches_the_other_device(client, pair):
    phone, pc, _ = pair
    item = new_item(money=VPS)
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]
    base = dict(as_input(server), money=server["money"], alert=server["alert"])
    reply = sync(client, pc, changes=[change(dict(base, money=None), base=base, base_rev=server["rev"])])
    assert reply["results"][0]["result"] == "ok", reply["results"]
    assert pull_all(client, phone)[0][item["id"]]["money"] is None


def test_expense_keeps_the_link_to_its_payment(client, pair):
    phone, pc, _ = pair
    payment = new_item(title="Домен", money=VPS)
    paid = new_item(title="Домен", deadline_at=None, reminders=[], status="done",
                    completed_at=payment["created_at"], money={**VPS, "of": payment["id"]})
    sync(client, phone, changes=[change(payment), change(paid)])
    got = pull_all(client, pc)[0][paid["id"]]
    assert got["money"]["of"] == payment["id"] and got["status"] == "done"


@pytest.mark.parametrize("money", [
    {"amount": 0, "currency": "RUB", "category": "other"},
    {"amount": 100, "currency": "GBP", "category": "other"},
    {"amount": 100, "currency": "RUB", "category": "casino"},
    {"amount": 100_000_000_01, "currency": "RUB", "category": "other"},
])
def test_wrong_amount_is_refused(client, pair, money):
    phone, _, _ = pair
    response = client.post("/api/v1/sync", headers=phone, json={"changes": [change(new_item(money=money))]})
    assert response.status_code == 422


def test_amount_is_stored_encrypted(client, pair, sql):
    phone, _, _ = pair
    item = new_item(title="Подписка", money={"amount": 123456, "currency": "EUR", "category": "sub"})
    sync(client, phone, changes=[change(item)])
    payload = bytes(sql.execute("select payload from items where id = %s", (item["id"],)).fetchone()["payload"])
    for plain in (b"123456", b"EUR", b"currency", b"sub"):
        assert plain not in payload
