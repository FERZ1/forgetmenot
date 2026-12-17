"""Синхронизация на живом PostgreSQL: два-три устройства одного пользователя
и посторонний, который не должен ничего ни увидеть, ни испортить."""

from __future__ import annotations

import uuid
from datetime import datetime, timedelta, timezone

import pytest

from .helpers import login

UTC = timezone.utc
NOW = datetime.now(UTC).replace(microsecond=0)


def device(client, user: str, name: str) -> dict[str, str]:
    response = login(client, user, device=name)
    assert response.status_code == 200, response.text
    return {"Authorization": f"Bearer {response.json()['token']}"}


def iso(moment: datetime | None) -> str | None:
    return None if moment is None else moment.astimezone(UTC).isoformat()


def new_item(**changes) -> dict:
    item = {
        "id": str(uuid.uuid4()),
        "title": "Собрать ПК Иванову",
        "body": "проверить БП",
        "deadline_at": iso(NOW + timedelta(hours=5)),
        "status": "planned",
        "priority": "normal",
        "reminders": [60, 15, 0],
        "created_at": iso(NOW - timedelta(hours=1)),
        "completed_at": None,
        "deleted_at": None,
    }
    item.update(changes)
    return item


def as_input(server_item: dict) -> dict:
    """Версия записи с сервера в том виде, в каком устройство пришлёт её как базу."""
    keys = ("id", "title", "body", "deadline_at", "status", "priority", "reminders",
            "created_at", "completed_at", "deleted_at")
    return {k: server_item[k] for k in keys}


def sync(client, headers, **body) -> dict:
    response = client.post("/api/v1/sync", headers=headers, json=body)
    assert response.status_code == 200, response.text
    return response.json()


def change(item: dict, base: dict | None = None, base_rev: int = 0, force: bool = False) -> dict:
    return {"item": item, "base": base, "base_rev": base_rev, "force": force}


def pull_all(client, headers, cursor=None, instance_id=None, limit=200) -> tuple[dict, str]:
    """Принять всё до конца, по страницам. Возвращает {id: запись} и курсор."""
    seen: dict = {}
    while True:
        reply = sync(client, headers, cursor=cursor, instance_id=instance_id, limit=limit)
        for it in reply["items"]:
            seen[it["id"]] = it
        cursor = reply["cursor"]
        if not reply["more"]:
            return seen, cursor


@pytest.fixture
def pair(client, make_user):
    """Пользователь с двумя устройствами — телефон и ПК."""
    user = make_user(f"sync_{uuid.uuid4().hex[:8]}")
    return device(client, user, "Samsung S23+"), device(client, user, "Рабочий ПК"), user


def test_first_sync_uploads_items_and_hides_text(client, pair, sql):
    phone, _, _ = pair
    item = new_item(title="Маркер_синхронизации_51")
    reply = sync(client, phone, changes=[change(item)])

    assert reply["results"] == [{"id": item["id"], "result": "ok", "rev": 1, "item": None, "detail": None}]
    assert reply["instance_id"] and reply["cursor"] and reply["reset"] is False
    assert reply["settings"]["timezone"] == "Europe/Moscow"
    assert any(i["id"] == item["id"] and i["title"] == item["title"] for i in reply["items"])

    row = sql.execute("select payload, created_at from items where id = %s", (item["id"],)).fetchone()
    assert "Маркер_синхронизации_51".encode() not in bytes(row["payload"])
    # Время создания — с устройства: от него считается цвет срочности.
    assert row["created_at"] == datetime.fromisoformat(item["created_at"])


def test_lost_reply_retry_changes_nothing(client, pair):
    phone, _, _ = pair
    item = new_item()
    first = sync(client, phone, changes=[change(item)])
    again = sync(client, phone, changes=[change(item)])
    assert first["results"][0]["rev"] == again["results"][0]["rev"] == 1
    assert again["results"][0]["result"] == "ok"


def test_other_device_receives_and_edits_merge(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])

    received, _ = pull_all(client, pc)
    base = as_input(received[item["id"]])
    assert base["title"] == item["title"]

    # Телефон переносит срок, ПК в это же время правит текст.
    moved = dict(base, deadline_at=iso(NOW + timedelta(days=1)))
    assert sync(client, phone, changes=[change(moved, base, 1)])["results"][0]["result"] == "ok"

    edited = dict(base, body="проверить БП и память")
    result = sync(client, pc, changes=[change(edited, base, 1)])["results"][0]
    assert result["result"] == "merged"
    assert result["item"]["body"] == "проверить БП и память"
    assert result["item"]["deadline_at"].startswith((NOW + timedelta(days=1)).date().isoformat())
    assert result["rev"] == 3


def test_same_field_conflict_and_force(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    base = as_input(pull_all(client, pc)[0][item["id"]])

    sync(client, phone, changes=[change(dict(base, title="Вариант телефона"), base, 1)])
    result = sync(client, pc, changes=[change(dict(base, title="Вариант ПК"), base, 1)])["results"][0]

    assert result["result"] == "conflict"
    assert result["detail"] == "title"
    assert result["item"]["title"] == "Вариант телефона"
    assert result["item"]["updated_by"] == "Samsung S23+"

    # Человек выбрал версию ПК.
    chosen = sync(client, pc, changes=[change(dict(base, title="Вариант ПК"), base, 1, force=True)])
    assert chosen["results"][0]["result"] == "ok" and chosen["results"][0]["rev"] == 3


def test_done_wins(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    base = as_input(pull_all(client, pc)[0][item["id"]])

    done = dict(base, status="done", completed_at=iso(NOW))
    sync(client, phone, changes=[change(done, base, 1)])
    result = sync(client, pc, changes=[change(dict(base, status="cancelled"), base, 1)])["results"][0]
    assert result["result"] == "merged"
    assert result["item"]["status"] == "done"


def test_delete_forever_reaches_other_device(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    _, pc_cursor = pull_all(client, pc)

    trashed = dict(item, deleted_at=iso(NOW))
    rev = sync(client, phone, changes=[change(trashed, item, 1)])["results"][0]["rev"]
    reply = sync(client, phone, deletions=[{"id": item["id"], "base_rev": rev}])
    assert reply["deletion_results"][0]["result"] == "gone"

    seen = sync(client, pc, cursor=pc_cursor)
    assert item["id"] in seen["deleted"]

    # Правка уже удалённой записи — конфликт без серверной версии: решает человек.
    late = sync(client, pc, changes=[change(dict(item, title="поздняя правка"), item, 1)])["results"][0]
    assert late["result"] == "conflict" and late["item"] is None


def test_delete_forever_does_not_eat_fresh_edit(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    base = as_input(pull_all(client, pc)[0][item["id"]])
    sync(client, pc, changes=[change(dict(base, title="свежая правка"), base, 1)])

    reply = sync(client, phone, deletions=[{"id": item["id"], "base_rev": 1}])
    assert reply["deletion_results"][0]["result"] == "conflict"
    assert reply["deletion_results"][0]["item"]["title"] == "свежая правка"


def test_pages_cover_everything(client, make_user):
    user = make_user(f"sync_{uuid.uuid4().hex[:8]}")
    phone = device(client, user, "телефон")
    items = [new_item(title=f"задача {n}") for n in range(7)]
    sync(client, phone, changes=[change(i) for i in items])

    tablet = device(client, user, "планшет")
    pages = 0
    cursor = None
    seen: set[str] = set()
    while True:
        reply = sync(client, tablet, cursor=cursor, limit=3)
        pages += 1
        seen.update(i["id"] for i in reply["items"])
        cursor = reply["cursor"]
        if not reply["more"]:
            break
    assert pages == 3
    assert seen == {i["id"] for i in items}

    # Следующий обмен присылает недавнее ещё раз (перекрытие) — устройство отсеет по ревизии.
    again = sync(client, tablet, cursor=cursor)
    assert {i["rev"] for i in again["items"]} <= {1}


def test_other_instance_requests_reset(client, pair):
    phone, _, _ = pair
    item = new_item()
    reply = sync(client, phone, instance_id="другой-экземпляр", changes=[change(item)])
    assert reply["reset"] is True
    assert reply["results"] == []

    # Устройство выгружает свою копию заново, уже с правильным отпечатком.
    fixed = sync(client, phone, instance_id=reply["instance_id"], changes=[change(item, force=True)])
    assert fixed["reset"] is False and fixed["results"][0]["result"] == "ok"


def test_acks_reach_other_devices_only(client, pair):
    phone, pc, _ = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    fire_at = iso(NOW + timedelta(hours=4))

    ack = {"item_id": item["id"], "fire_at": fire_at, "offset_min": 60, "action": "done", "acted_at": iso(NOW)}
    assert client.post("/api/v1/acks", headers=phone, json={"acks": [ack]}).status_code == 204

    seen_by_pc = client.get("/api/v1/acks", headers=pc, params={"item_id": item["id"], "fire_at": fire_at}).json()
    assert [(a["action"], a["device"]) for a in seen_by_pc["acks"]] == [("done", "Samsung S23+")]
    assert seen_by_pc["status"] == "planned" and seen_by_pc["gone"] is False

    seen_by_phone = client.get("/api/v1/acks", headers=phone, params={"item_id": item["id"], "fire_at": fire_at}).json()
    assert seen_by_phone["acks"] == []

    # Через общий обмен — то же самое.
    sync(client, pc, acks=[dict(ack, action="snooze", snooze_until=iso(NOW + timedelta(minutes=10)))])
    seen_by_phone = client.get("/api/v1/acks", headers=phone, params={"item_id": item["id"], "fire_at": fire_at}).json()
    assert [a["action"] for a in seen_by_phone["acks"]] == ["snooze"]


def test_stranger_can_neither_see_nor_touch(client, pair, make_user):
    phone, _, _ = pair
    item = new_item(title="чужая тайна")
    sync(client, phone, changes=[change(item)])

    stranger = device(client, make_user(f"sync_{uuid.uuid4().hex[:8]}"), "чужой")
    reply = sync(client, stranger, changes=[change(dict(item, title="подмена"))])
    assert reply["results"][0]["result"] == "rejected"
    assert all(i["id"] != item["id"] for i in reply["items"])

    gone = sync(client, stranger, deletions=[{"id": item["id"], "base_rev": 1, "force": True}])
    assert gone["deletion_results"][0]["result"] == "gone"
    state = client.get("/api/v1/acks", headers=stranger,
                       params={"item_id": item["id"], "fire_at": iso(NOW)}).json()
    assert state == {"gone": True, "status": None, "deleted": False, "rev": None, "acks": []}

    # Запись хозяина цела.
    mine, _ = pull_all(client, phone)
    assert mine[item["id"]]["title"] == "чужая тайна"


def test_validation(client, pair):
    phone, _, _ = pair
    naive = new_item(created_at=NOW.replace(tzinfo=None).isoformat())
    assert client.post("/api/v1/sync", headers=phone, json={"changes": [change(naive)]}).status_code == 422

    too_many = [change(new_item()) for _ in range(201)]
    assert client.post("/api/v1/sync", headers=phone, json={"changes": too_many}).status_code in (413, 422)

    assert client.post("/api/v1/sync", json={}).status_code == 401


def test_quiet_hours_are_shared_between_devices(client, pair):
    phone, pc, _ = pair
    reply = sync(client, phone, settings={"quiet_enabled": True, "quiet_from": "22:30:00", "quiet_to": "07:15:00"})
    assert reply["settings"]["quiet_from"] == "22:30:00"
    seen = sync(client, pc)["settings"]
    assert (seen["quiet_enabled"], seen["quiet_from"], seen["quiet_to"]) == (True, "22:30:00", "07:15:00")
