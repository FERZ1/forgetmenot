"""Закрепление записи (0.10.0) в синхронизации на живом PostgreSQL."""

from __future__ import annotations

import uuid

import pytest

from .test_sync import as_input, change, device, new_item, pull_all, sync


@pytest.fixture
def pair(client, make_user):
    user = make_user(f"pin_{uuid.uuid4().hex[:8]}")
    return device(client, user, "Samsung S23+"), device(client, user, "Рабочий ПК")


def test_pinned_reaches_the_other_device(client, pair):
    phone, pc = pair
    item = new_item(title="Сдать отчёт", pinned=True)
    reply = sync(client, phone, changes=[change(item)])
    assert reply["results"][0]["result"] == "ok", reply["results"]
    assert pull_all(client, pc)[0][item["id"]]["pinned"] is True


def test_new_item_is_not_pinned_by_default(client, pair):
    phone, pc = pair
    item = new_item()
    sync(client, phone, changes=[change(item)])
    assert pull_all(client, pc)[0][item["id"]]["pinned"] is False


def test_unpinned_on_other_device(client, pair):
    phone, pc = pair
    item = new_item(pinned=True)
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]
    base = dict(as_input(server), pinned=True)
    reply = sync(client, pc, changes=[change(dict(base, pinned=False), base=base, base_rev=server["rev"])])
    assert reply["results"][0]["result"] in ("ok", "merged"), reply["results"]
    assert pull_all(client, phone)[0][item["id"]]["pinned"] is False


def test_old_app_does_not_unpin(client, pair):
    phone, pc = pair
    item = new_item(title="Отчёт", pinned=True)
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]

    # Приложение до 0.10.0: поля pinned в правке нет.
    old = as_input(server)
    reply = sync(client, pc, changes=[change(dict(old, title="Квартальный отчёт"), base=old, base_rev=server["rev"])])
    assert reply["results"][0]["result"] in ("ok", "merged"), reply["results"]
    after = pull_all(client, phone)[0][item["id"]]
    assert after["title"] == "Квартальный отчёт" and after["pinned"] is True


def test_pin_and_edit_on_two_devices_merge_without_conflict(client, pair):
    phone, pc = pair
    item = new_item(title="Купить SSD", pinned=False)
    sync(client, phone, changes=[change(item)])
    server = pull_all(client, pc)[0][item["id"]]
    base = dict(as_input(server), pinned=False)

    # Телефон закрепил, ПК переименовал — от одной и той же базы.
    first = sync(client, phone, changes=[change(dict(base, pinned=True), base=base, base_rev=server["rev"])])
    assert first["results"][0]["result"] == "ok", first["results"]
    second = sync(client, pc, changes=[change(dict(base, title="Купить SSD 2 ТБ"), base=base, base_rev=server["rev"])])
    assert second["results"][0]["result"] == "merged", second["results"]
    after = pull_all(client, phone)[0][item["id"]]
    assert after["title"] == "Купить SSD 2 ТБ" and after["pinned"] is True
