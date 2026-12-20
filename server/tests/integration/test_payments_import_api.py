"""Перенос из платёжного бота через API — на живом PostgreSQL."""

from __future__ import annotations

import uuid

from ..test_payments_import import EXPENSES, PAYMENTS
from .test_sync import device, pull_all


def test_import_creates_records_once(client, make_user):
    login = make_user(f"import_{uuid.uuid4().hex[:8]}")
    pc = device(client, login, "Рабочий ПК")
    body = {"payments_csv": PAYMENTS, "expenses_csv": EXPENSES}

    reply = client.post("/api/v1/import/payments-bot", headers=pc, json=body)
    assert reply.status_code == 200, reply.text
    result = reply.json()
    assert (result["payments"], result["expenses"], result["skipped"]) == (2, 2, 1)
    assert len(result["problems"]) == 1

    again = client.post("/api/v1/import/payments-bot", headers=pc, json=body).json()
    assert (again["payments"], again["expenses"], again["skipped"]) == (0, 0, 5)

    phone = device(client, login, "Samsung S23+")
    items = pull_all(client, phone)[0].values()
    vps = next(i for i in items if i["title"] == "VPS Timeweb" and i["status"] != "done")
    assert vps["money"] == {"amount": 59000, "currency": "RUB", "category": "server", "of": None}
    assert vps["repeat"]["freq"] == "month" and vps["reminders"] == [4320, 1440, 0] and vps["alert"] == "quiet"
    taxi = next(i for i in items if i["title"] == "Такси")
    assert taxi["status"] == "done" and taxi["deadline_at"] is None and taxi["money"]["amount"] == 45050


def test_not_a_bot_export_is_refused(client, make_user):
    login = make_user(f"import_{uuid.uuid4().hex[:8]}")
    pc = device(client, login, "Рабочий ПК")
    reply = client.post("/api/v1/import/payments-bot", headers=pc,
                        json={"payments_csv": "a;b\n1;2\n", "expenses_csv": EXPENSES})
    assert reply.status_code == 422 and "не выгрузка" in reply.json()["detail"]
