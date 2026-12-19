"""Повторы (этап 5) в синхронизации на живом PostgreSQL."""

from __future__ import annotations

import uuid
from datetime import datetime, timedelta, timezone

import pytest

from .test_sync import as_input, change, device, new_item, pull_all, sync

UTC = timezone.utc
D1 = datetime(2026, 12, 21, 6, 0, tzinfo=UTC)  # понедельник, 09:00 по Москве
D2 = D1 + timedelta(days=7)
MONDAYS = {"freq": "week", "every": 1, "days": [1], "anchor": D1.isoformat()}


def iso(moment: datetime) -> str:
    return moment.isoformat()


def recurring(**changes) -> dict:
    item = new_item(deadline_at=iso(D1), title="Проверить бэкапы", repeat=MONDAYS, history=[])
    item.update(changes)
    return item


def with_repeat(server_item: dict) -> dict:
    """Версия с сервера так, как её пришлёт устройство этапа 5."""
    item = as_input(server_item)
    item["repeat"] = server_item["repeat"]
    item["history"] = server_item["history"]
    return item


@pytest.fixture
def pair(client, make_user):
    user = make_user(f"repeat_{uuid.uuid4().hex[:8]}")
    return device(client, user, "Samsung S23+"), device(client, user, "Рабочий ПК"), user


def test_rule_and_history_reach_the_other_device(client, pair):
    phone, pc, _ = pair
    item = recurring(history=[{"at": iso(D1 - timedelta(days=7)), "done": True, "when": iso(D1 - timedelta(days=7))}])
    reply = sync(client, phone, changes=[change(item)])
    assert reply["results"][0]["result"] == "ok", reply["results"]

    seen, _ = pull_all(client, pc)
    got = seen[item["id"]]
    assert got["repeat"]["freq"] == "week" and got["repeat"]["days"] == [1]
    assert datetime.fromisoformat(got["repeat"]["anchor"]) == D1
    assert [h["done"] for h in got["history"]] == [True]


def test_item_without_repeat_comes_back_with_null(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    got = pull_all(client, pc)[0][item["id"]]
    assert got["repeat"] is None and got["history"] == []


def test_old_app_does_not_wipe_the_rule(client, pair):
    phone, pc, _ = pair
    item = recurring()
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]

    # Приложение до этапа 5: ни повтора, ни истории в правке нет вовсе.
    old = as_input(server)
    edited = dict(old, title="Проверить бэкапы и логи")
    reply = sync(client, pc, changes=[change(edited, base=old, base_rev=server["rev"])])
    assert reply["results"][0]["result"] in ("ok", "merged"), reply["results"]

    after = pull_all(client, phone)[0][item["id"]]
    assert after["title"] == "Проверить бэкапы и логи"
    assert after["repeat"]["freq"] == "week"


def test_switching_repeat_off_reaches_the_other_device(client, pair):
    phone, pc, _ = pair
    item = recurring()
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]
    base = with_repeat(server)
    reply = sync(client, pc, changes=[change(dict(base, repeat=None), base=base, base_rev=server["rev"])])
    assert reply["results"][0]["result"] == "ok", reply["results"]
    assert pull_all(client, phone)[0][item["id"]]["repeat"] is None


def test_occurrence_closed_on_both_devices_merges_to_done(client, pair):
    phone, pc, _ = pair
    item = recurring()
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]
    base = with_repeat(server)

    # Телефон без связи посчитал понедельник пропущенным и сдвинул срок...
    phone_version = dict(base, deadline_at=iso(D2),
                         history=[{"at": iso(D1), "done": False, "when": iso(D2 - timedelta(hours=1))}])
    reply = sync(client, phone, changes=[change(phone_version, base=base, base_rev=server["rev"])])
    assert reply["results"][0]["result"] == "ok"

    # ...а на ПК, со старой базой, этот же понедельник закрыли.
    pc_version = dict(base, deadline_at=iso(D2),
                      history=[{"at": iso(D1), "done": True, "when": iso(D1)}])
    reply = sync(client, pc, changes=[change(pc_version, base=base, base_rev=server["rev"])])
    result = reply["results"][0]
    assert result["result"] in ("ok", "merged"), result
    final = pull_all(client, phone)[0][item["id"]]
    assert datetime.fromisoformat(final["deadline_at"]) == D2
    assert [(datetime.fromisoformat(h["at"]), h["done"]) for h in final["history"]] == [(D1, True)]


def test_nonsense_rule_is_refused(client, pair):
    phone, _, _ = pair
    bad = recurring(repeat={"freq": "week", "every": 1, "days": [9], "anchor": iso(D1)})
    response = client.post("/api/v1/sync", headers=phone, json={"changes": [change(bad)]})
    assert response.status_code == 422
