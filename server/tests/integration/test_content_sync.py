"""Этап 4 на живом PostgreSQL: категории, теги, чек-листы и вложения между
двумя устройствами одного пользователя — и посторонний, которому ничего не видно."""

from __future__ import annotations

import dataclasses
import hashlib
import os
import shutil
import subprocess
import time
import uuid

import pytest

from .test_sync import as_input, change, device, new_item, pull_all, sync

MARK_CATEGORY = "Маркер_категории_7c1e"
MARK_TAG = "маркер_тега_91aa"
MARK_CHECK = "Маркер_пункта_чеклиста_3f20"
MARK_FILE = "маркер_имени_файла_55d1.pdf"
MARK_CONTENT = b"MARKER-CONTENT-0f9d2c-" * 50


@pytest.fixture
def pair(client, make_user):
    user = make_user(f"content_{uuid.uuid4().hex[:8]}")
    return device(client, user, "Samsung S23+"), device(client, user, "Рабочий ПК"), user


def full_input(server_item: dict) -> dict:
    """Версия с сервера целиком — как её пришлёт устройство этапа 4."""
    item = as_input(server_item)
    item["category_ids"] = server_item["category_ids"]
    item["tags"] = server_item["tags"]
    item["checklist"] = server_item["checklist"]
    item["attachments"] = [
        {k: a[k] for k in ("id", "name", "mime", "size", "sha256", "created_at")}
        for a in server_item["attachments"]
    ]
    return item


def category(name: str, color: str = "#D9A422", position: int = 0) -> dict:
    return {"id": str(uuid.uuid4()), "name": name, "color": color, "position": position}


def entry(text: str, done: bool = False, position: int = 0) -> dict:
    return {"id": str(uuid.uuid4()), "text": text, "done": done, "position": position}


def attachment_meta(content: bytes, name: str = "схема.pdf") -> dict:
    return {
        "id": str(uuid.uuid4()),
        "name": name,
        "mime": "application/pdf",
        "size": len(content),
        "sha256": hashlib.sha256(content).hexdigest(),
        "created_at": new_item()["created_at"],
    }


def upload(client, headers, attachment_id: str, content: bytes):
    return client.put(
        f"/api/v1/attachments/{attachment_id}",
        headers={**headers, "Content-Type": "application/octet-stream"},
        content=content,
    )


# ---------------------------------------------------------------- категории

def test_category_and_item_created_offline_arrive_together(client, pair):
    phone, pc, _ = pair
    shop = category("Магазин")
    item = new_item(category_ids=[shop["id"]], tags=["ПК", "клиент"])

    reply = sync(client, phone, category_changes=[shop], changes=[change(item)])
    assert reply["category_results"] == [{"id": shop["id"], "result": "ok", "category": None, "detail": None}]
    assert reply["results"][0]["result"] == "ok"
    tag = reply["categories_tag"]
    assert [c["name"] for c in reply["categories"]] == ["Магазин"]

    # ПК: забирает список категорий и запись с этой категорией.
    first = sync(client, pc)
    assert [(c["id"], c["name"], c["color"]) for c in first["categories"]] == [(shop["id"], "Магазин", "#D9A422")]
    got = {i["id"]: i for i in first["items"]}[item["id"]]
    assert got["category_ids"] == [shop["id"]]
    assert sorted(got["tags"]) == ["ПК", "клиент"]

    # Пока список не менялся, сервер его не присылает.
    again = sync(client, phone, categories_tag=tag)
    assert again["categories"] is None and again["categories_tag"] == tag


def test_same_category_made_on_two_devices_becomes_one(client, pair):
    phone, pc, _ = pair
    on_phone = category("Основная работа", "#2F5FC4")
    sync(client, phone, category_changes=[on_phone])

    on_pc = category("основная  работа", "#8FB4E8")
    reply = sync(client, pc, category_changes=[on_pc])
    result = reply["category_results"][0]
    assert result["result"] == "duplicate"
    assert result["category"]["id"] == on_phone["id"]
    assert [c["id"] for c in reply["categories"]] == [on_phone["id"]]


def test_item_with_duplicate_category_gets_the_existing_one(client, pair):
    """ПК без связи завёл «Магазин» и записал в него задачу, а на телефоне
    «Магазин» уже был: задача приезжает в существующую категорию, а не без неё."""
    phone, pc, _ = pair
    existing = category("Магазин")
    sync(client, phone, category_changes=[existing])

    local = category("магазин")
    item = new_item(category_ids=[local["id"]])
    reply = sync(client, pc, category_changes=[local], changes=[change(item)])
    assert reply["category_results"][0]["result"] == "duplicate"
    result = reply["results"][0]
    assert result["result"] == "merged"
    assert result["item"]["category_ids"] == [existing["id"]]


def test_category_rename_and_delete_reach_items(client, pair):
    phone, pc, _ = pair
    vpn = category("ВПН", "#2A8A5F")
    item = new_item(category_ids=[vpn["id"]])
    sync(client, phone, category_changes=[vpn], changes=[change(item)])
    _, cursor = pull_all(client, pc)

    renamed = {**vpn, "name": "ВПН и ноды", "color": "#E3B848", "position": 3}
    reply = sync(client, pc, category_changes=[renamed])
    assert reply["category_results"][0]["result"] == "ok"
    assert reply["categories"] == [{"id": vpn["id"], "name": "ВПН и ноды", "color": "#E3B848", "position": 3}]

    # Удаление на телефоне: категория пропадает из списка, а запись приходит на ПК уже без неё.
    gone = sync(client, phone, category_deletions=[vpn["id"]])
    assert gone["category_results"][0]["result"] == "gone"
    seen, _ = pull_all(client, pc, cursor=cursor)
    assert seen[item["id"]]["category_ids"] == []
    assert sync(client, pc)["categories"] == []


def test_item_pointing_at_unknown_category_is_corrected(client, pair):
    phone, _, _ = pair
    item = new_item(category_ids=[str(uuid.uuid4())])
    reply = sync(client, phone, changes=[change(item)])
    result = reply["results"][0]
    assert result["result"] == "merged"
    assert result["item"]["category_ids"] == []


def test_foreign_category_id_is_refused(client, pair, make_user):
    phone, _, _ = pair
    shop = category("Магазин")
    sync(client, phone, category_changes=[shop])

    stranger = device(client, make_user(f"stranger_{uuid.uuid4().hex[:6]}"), "чужой")
    reply = sync(client, stranger, category_changes=[{**shop, "name": "Подмена"}])
    assert reply["category_results"][0]["result"] == "rejected"
    assert all(c["name"] != "Подмена" for c in sync(client, phone)["categories"])


# --------------------------------------------------------- чек-лист и теги

def test_checklist_marked_on_phone_and_edited_on_pc_combine(client, pair):
    phone, pc, _ = pair
    memory, psu = entry("Память", position=0), entry("Блок питания", position=1)
    item = new_item(checklist=[memory, psu])
    sync(client, phone, changes=[change(item)])
    seen, _ = pull_all(client, pc)
    server = seen[item["id"]]
    base = full_input(server)

    # Телефон отмечает «Память», ПК переписывает «Блок питания» — без связи друг с другом.
    phone_version = {**base, "checklist": [{**memory, "done": True}, psu]}
    pc_version = {**base, "checklist": [memory, {**psu, "text": "Блок питания 750 Вт"}]}
    first = sync(client, pc, changes=[change(pc_version, base, server["rev"])])
    assert first["results"][0]["result"] == "ok"
    second = sync(client, phone, changes=[change(phone_version, base, server["rev"])])
    result = second["results"][0]
    assert result["result"] == "merged"
    assert [(e["text"], e["done"]) for e in result["item"]["checklist"]] == [
        ("Память", True), ("Блок питания 750 Вт", False),
    ]


def test_old_app_without_new_fields_keeps_them(client, pair):
    """Телефон, ещё не обновлённый до этапа 4, правит заголовок — чек-лист и
    категории, заведённые на ПК, остаются на месте."""
    phone, pc, _ = pair
    shop = category("Магазин")
    item = new_item(category_ids=[shop["id"]], checklist=[entry("Проверить БП")], tags=["ПК"])
    sync(client, pc, category_changes=[shop], changes=[change(item)])
    seen, _ = pull_all(client, phone)
    server = seen[item["id"]]

    old_style = {**as_input(server), "title": "Собрать ПК Петрову"}
    reply = sync(client, phone, changes=[change(old_style, as_input(server), server["rev"])])
    assert reply["results"][0]["result"] == "ok"
    seen, _ = pull_all(client, pc)
    after = seen[item["id"]]
    assert after["title"] == "Собрать ПК Петрову"
    assert after["category_ids"] == [shop["id"]]
    assert [e["text"] for e in after["checklist"]] == ["Проверить БП"]
    assert after["tags"] == ["ПК"]


def test_new_content_is_encrypted_at_rest(client, pair, database, attachments_dir):
    phone, _, _ = pair
    marked = category(MARK_CATEGORY)
    meta = attachment_meta(MARK_CONTENT, MARK_FILE)
    item = new_item(category_ids=[marked["id"]], tags=[MARK_TAG], checklist=[entry(MARK_CHECK)],
                    attachments=[meta])
    sync(client, phone, category_changes=[marked], changes=[change(item)])
    assert upload(client, phone, meta["id"], MARK_CONTENT).status_code == 204

    pg_dump = shutil.which("pg_dump") or "/usr/lib/postgresql/16/bin/pg_dump"
    dump = subprocess.run([pg_dump, "--data-only", database], capture_output=True, check=True).stdout
    for marker in (MARK_CATEGORY, MARK_TAG, MARK_CHECK, MARK_FILE):
        assert marker.encode() not in dump, f"в дампе базы открытый текст: {marker}"
    # Открытый отпечаток выдал бы, что у пользователя есть конкретный известный файл.
    assert meta["sha256"].encode() not in dump, "в дампе базы открытый отпечаток файла"

    # Файл на диске — тоже шифротекст, и назван по id, а не по имени.
    files = [p for p in attachments_dir.rglob("*") if p.is_file()]
    assert files and all(MARK_FILE not in p.name for p in files)
    for path in files:
        assert b"MARKER-CONTENT" not in path.read_bytes()


# ----------------------------------------------------------------- вложения

def test_attachment_travels_between_devices(client, pair):
    phone, pc, _ = pair
    content = os.urandom(120_000)
    meta = attachment_meta(content, "фото доски.jpg")
    item = new_item(attachments=[meta])

    # Сначала описание — вместе с записью; файл ещё не загружен.
    reply = sync(client, phone, changes=[change(item)])
    assert reply["results"][0]["result"] == "ok"
    seen, cursor = pull_all(client, pc)
    pending = seen[item["id"]]["attachments"][0]
    assert pending["name"] == "фото доски.jpg" and pending["uploaded"] is False
    assert client.get(f"/api/v1/attachments/{meta['id']}", headers=pc).status_code == 409

    # Потом содержимое. Повторная загрузка того же файла ничего не ломает.
    assert upload(client, phone, meta["id"], content).status_code == 204
    assert upload(client, phone, meta["id"], content).status_code == 204

    seen, _ = pull_all(client, pc, cursor=cursor)
    assert seen[item["id"]]["attachments"][0]["uploaded"] is True
    got = client.get(f"/api/v1/attachments/{meta['id']}", headers=pc)
    assert got.status_code == 200
    assert got.content == content
    assert got.headers["cache-control"] == "no-store"


def test_attachment_upload_is_checked_against_its_description(client, pair):
    phone, _, _ = pair
    content = b"x" * 1000
    meta = attachment_meta(content)
    sync(client, phone, changes=[change(new_item(attachments=[meta]))])

    assert upload(client, phone, str(uuid.uuid4()), content).status_code == 404
    assert upload(client, phone, meta["id"], b"y" * 1000).status_code == 409
    assert upload(client, phone, meta["id"], b"x" * 999).status_code == 409
    assert upload(client, phone, meta["id"], b"").status_code == 422
    too_big = upload(client, phone, meta["id"], b"z" * (300 * 1024 + 1))
    assert too_big.status_code == 413


def test_stranger_cannot_touch_attachments(client, pair, make_user):
    phone, _, _ = pair
    content = b"secret scan"
    meta = attachment_meta(content)
    sync(client, phone, changes=[change(new_item(attachments=[meta]))])
    assert upload(client, phone, meta["id"], content).status_code == 204

    stranger = device(client, make_user(f"stranger_{uuid.uuid4().hex[:6]}"), "чужой")
    assert client.get(f"/api/v1/attachments/{meta['id']}", headers=stranger).status_code == 404
    assert upload(client, stranger, meta["id"], content).status_code == 404
    assert client.get(f"/api/v1/attachments/{meta['id']}").status_code == 401


def test_removed_attachment_and_deleted_item_leave_no_files(client, pair, attachments_dir):
    phone, _, _ = pair
    first_content, second_content = b"first" * 100, b"second" * 100
    first, second = attachment_meta(first_content), attachment_meta(second_content)
    item = new_item(attachments=[first, second])
    sync(client, phone, changes=[change(item)])
    assert upload(client, phone, first["id"], first_content).status_code == 204
    assert upload(client, phone, second["id"], second_content).status_code == 204
    seen, _ = pull_all(client, phone)
    server = seen[item["id"]]

    def stored(meta) -> bool:
        return any(p.name == meta["id"] for p in attachments_dir.rglob("*"))

    assert stored(first) and stored(second)
    without_first = {**full_input(server), "attachments": [a for a in full_input(server)["attachments"]
                                                             if a["id"] == second["id"]]}
    reply = sync(client, phone, changes=[change(without_first, full_input(server), server["rev"])])
    assert reply["results"][0]["result"] == "ok"
    assert not stored(first) and stored(second)
    assert client.get(f"/api/v1/attachments/{first['id']}", headers=phone).status_code == 404

    # Удаление навсегда уносит и последний файл.
    seen, _ = pull_all(client, phone)
    trashed = {**full_input(seen[item["id"]]), "deleted_at": new_item()["created_at"]}
    sync(client, phone, changes=[change(trashed, full_input(seen[item["id"]]), seen[item["id"]]["rev"])])
    seen, _ = pull_all(client, phone)
    reply = sync(client, phone, deletions=[{"id": item["id"], "base_rev": seen[item["id"]]["rev"]}])
    assert reply["deletion_results"][0]["result"] == "gone"
    assert not stored(second)


def test_quota_is_enforced(client, pair):
    from fmn import config

    phone, _, _ = pair
    content = b"q" * 5000
    meta = attachment_meta(content)
    sync(client, phone, changes=[change(new_item(attachments=[meta]))])

    original = config.settings()
    config._settings = dataclasses.replace(original, attachments_quota_bytes=4000)
    try:
        refused = upload(client, phone, meta["id"], content)
    finally:
        config._settings = original
    assert refused.status_code == 507 and refused.json()["detail"] == "quota"
    assert upload(client, phone, meta["id"], content).status_code == 204


def test_housekeeping_sweeps_orphan_files(client, pair, attachments_dir):
    from fmn import cli, db

    orphan_dir = attachments_dir / str(uuid.uuid4())
    orphan_dir.mkdir()
    old_orphan = orphan_dir / str(uuid.uuid4())
    fresh_orphan = orphan_dir / str(uuid.uuid4())
    leftover = orphan_dir / f"{uuid.uuid4()}.part"
    for path in (old_orphan, fresh_orphan, leftover):
        path.write_bytes(b"encrypted junk")
    past = time.time() - 2 * cli.SWEEP_GRACE_SECONDS
    os.utime(old_orphan, (past, past))
    os.utime(leftover, (past, past))

    # Загруженный файл живой записи не трогается, даже старый.
    phone, _, _ = pair
    content = b"keep me" * 10
    meta = attachment_meta(content)
    sync(client, phone, changes=[change(new_item(attachments=[meta]))])
    assert upload(client, phone, meta["id"], content).status_code == 204
    kept = next(p for p in attachments_dir.rglob(meta["id"]))
    os.utime(kept, (past, past))

    with db.connection() as conn:
        removed = cli.sweep_attachments(conn, attachments_dir)
    assert removed == 2
    assert not old_orphan.exists() and not leftover.exists()
    assert fresh_orphan.exists() and kept.exists()
    assert client.get(f"/api/v1/attachments/{meta['id']}", headers=phone).content == content
