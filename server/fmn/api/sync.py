"""Синхронизация устройств (этап 2).

Один запрос делает обмен целиком: устройство отдаёт свои правки, удаления и
реакции на звонки и забирает всё, что изменилось на сервере с прошлого раза.
Устройство работает офлайн и само звонит по срокам, поэтому сервер здесь —
место встречи копий, а не источник напоминаний.

Как сливаются правки одной записи с разных устройств — в fmn/sync.py.

Категории, теги, чек-лист и описания вложений (этап 4) едут вместе с записью и
сливаются сами. Список категорий — отдельно: он у пользователя один на все
устройства и приходит целиком, когда поменялся (см. categories_tag). Правки
категорий применяются раньше правок записей: новая запись может ссылаться на
только что заведённую категорию. Содержимое вложений передаётся отдельными
запросами — fmn/api/attachments.py.

Запрос к ИИ (этап 7) едет в записи как обычное поле. Новый id запроса — сигнал
поставить его в очередь (fmn/ai/store.py, plan_change); ответ и состояние
запроса (ai_result) пишет только сервер, устройство их не присылает.

Курсор приёма — момент изменения записи и её id, с перекрытием в пару минут
на последней странице. Перекрытие нужно из-за транзакций: запись, изменённая
чуть раньше чтения, но подтверждённая чуть позже, иначе проскочила бы мимо.
Повторно присланное устройство узнаёт по ревизии и пропускает.
"""

from __future__ import annotations

import logging
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Optional
from uuid import UUID

import psycopg
from fastapi import APIRouter, Depends, HTTPException, Query, status

from ..ai import store as ai_store
from ..config import settings
from ..crypto import DataKey
from ..db import connection
from ..keys import data_key
from ..schemas import (
    AckBatch,
    AiRequest,
    AiResult,
    AckIn,
    AckOut,
    AckState,
    AttachmentOut,
    CategoryResult,
    ChecklistEntry,
    SERVER_FIELDS,
    Money,
    ServerInfo,
    SyncCategoryIn,
    SyncCategoryOut,
    SyncChange,
    SyncDeletion,
    SyncItemIn,
    SyncItemOut,
    SyncRequest,
    SyncResponse,
    SyncResult,
    SyncSettings,
)
from ..sync import fill_missing, merge, normalize, same
from .deps import Caller, current_caller
from .items import ATTACHMENT_NAME, ATTACHMENT_SHA256, CATEGORY_NAME, CHECKLIST_TEXT, TAG, _content, _seal, bump_categories

log = logging.getLogger("fmn.sync")

router = APIRouter(tags=["Синхронизация"])

OVERLAP = timedelta(minutes=2)
EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
ZERO_ID = UUID(int=0)


# ------------------------------------------------------------------ курсор

def encode_cursor(moment: datetime, item_id: UUID) -> str:
    return f"{moment.astimezone(timezone.utc).isoformat()}|{item_id}"


def decode_cursor(cursor: Optional[str]) -> tuple[datetime, UUID]:
    """Разобрать курсор устройства. Непонятный курсор — начать с начала:
    лишний раз прислать всё дешевле, чем что-то потерять."""
    if not cursor:
        return EPOCH, ZERO_ID
    try:
        moment, _, item_id = cursor.partition("|")
        parsed = datetime.fromisoformat(moment)
        if parsed.tzinfo is None:
            return EPOCH, ZERO_ID
        return parsed, UUID(item_id)
    except ValueError:
        return EPOCH, ZERO_ID


# --------------------------------------------------------------- помощники

def _instance_id(conn) -> str:
    return conn.execute("select value from server_meta where key = 'instance_id'").fetchone()["value"]


EMPTY_CHILDREN: dict[str, list] = {"categories": [], "tags": [], "checklist": [], "attachments": []}


def _when(value: str) -> datetime:
    return datetime.fromisoformat(value)


def _repeat_to_payload(rule: dict[str, Any]) -> Optional[dict[str, Any]]:
    """Правило повтора для зашифрованного содержимого записи: время — строкой."""
    if not rule:
        return None
    return {"freq": rule["freq"], "every": rule["every"], "days": list(rule["days"]),
            "anchor": rule["anchor"].isoformat()}


def _repeat_from_payload(value: Optional[dict[str, Any]]) -> dict[str, Any]:
    if not value:
        return {}
    return {"freq": value["freq"], "every": value["every"], "days": list(value.get("days") or []),
            "anchor": _when(value["anchor"])}


def _history_to_payload(entries: list[dict[str, Any]]) -> list[dict[str, Any]]:
    return [{"at": e["at"].isoformat(), "done": e["done"], "when": e["when"].isoformat()} for e in entries]


def _history_from_payload(value: Optional[list]) -> list[dict[str, Any]]:
    return [{"at": _when(e["at"]), "done": bool(e["done"]), "when": _when(e["when"])} for e in value or []]


def _money_to_payload(money: Optional[dict[str, Any]]) -> Optional[dict[str, Any]]:
    """Сумма для зашифрованного содержимого записи; без суммы — null."""
    if not money:
        return None
    return {"amount": money["amount"], "currency": money["currency"], "category": money["category"],
            "of": money.get("of")}


def _server_to_payload(server: Optional[dict[str, Any]]) -> Optional[dict[str, Any]]:
    """Сервер для зашифрованного содержимого записи; не сервер — null."""
    if not server:
        return None
    return {key: str(server.get(key) or "") for key in SERVER_FIELDS}


def _server_out(value: Optional[dict[str, Any]]) -> Optional[ServerInfo]:
    if not value:
        return None
    try:
        return ServerInfo(**{key: value.get(key) or "" for key in SERVER_FIELDS})
    except ValueError:
        # Сохранённое когда-то по другим правилам: отдаём как есть, но без ссылки — её открывают.
        log.warning("сервер в записи не разобран — отдаю без ссылки на панель")
        return ServerInfo.model_construct(**{key: str(value.get(key) or "") for key in SERVER_FIELDS if key != "panel"})


def _ai_to_payload(ai: dict[str, Any]) -> Optional[dict[str, Any]]:
    """Запрос к ИИ для зашифрованного содержимого записи; без запроса — null."""
    if not ai:
        return None
    return {"prompt": ai["prompt"], "provider": ai.get("provider"), "id": str(ai["id"]),
            "at": ai["at"].isoformat(), "mode": "deep" if ai.get("mode") == "deep" else "standard"}


def _ai_from_payload(value: Optional[dict[str, Any]]) -> dict[str, Any]:
    if not value:
        return {}
    return {"prompt": value["prompt"], "provider": value.get("provider"), "id": str(value["id"]),
            "at": _when(value["at"]), "mode": "deep" if value.get("mode") == "deep" else "standard"}


def _ai_result_out(value: Optional[dict[str, Any]]) -> Optional[AiResult]:
    if not value:
        return None
    try:
        return AiResult(**value)
    except ValueError:
        log.warning("состояние запроса к ИИ в записи не разобрано — не показываю")
        return None


def _from_in(item: SyncItemIn) -> dict[str, Any]:
    if "repeat" in item.model_fields_set:
        repeat: Optional[dict[str, Any]] = {} if item.repeat is None else {
            "freq": item.repeat.freq, "every": item.repeat.every, "days": item.repeat.days,
            "anchor": item.repeat.anchor,
        }
    else:
        repeat = None  # устройство о повторах не знает (приложение до этапа 5)
    if "money" in item.model_fields_set:
        money: Optional[dict[str, Any]] = {} if item.money is None else {
            "amount": item.money.amount, "currency": item.money.currency,
            "category": item.money.category, "of": str(item.money.of) if item.money.of else None,
        }
    else:
        money = None  # устройство о суммах не знает (приложение до этапа 6)
    if "ai" in item.model_fields_set:
        ai: Optional[dict[str, Any]] = {} if item.ai is None else {
            "prompt": item.ai.prompt, "provider": item.ai.provider, "id": str(item.ai.id), "at": item.ai.at,
            # Нет поля — приложение до 0.8.1: режим возьмётся у того же запроса на сервере.
            "mode": item.ai.mode if "mode" in item.ai.model_fields_set else None,
        }
    else:
        ai = None  # устройство о запросах к ИИ не знает (приложение до этапа 7)
    if "server" in item.model_fields_set:
        server: Optional[dict[str, Any]] = {} if item.server is None else item.server.model_dump()
    else:
        server = None  # устройство о серверах не знает (приложение до этапа 8)
    return {
        "repeat": repeat,
        "money": money,
        "ai": ai,
        "server": server,
        # None — устройство о закреплении не знает (приложение до 0.10.0), см. fill_missing.
        "pinned": bool(item.pinned) if "pinned" in item.model_fields_set else None,
        "alert": item.alert,
        "history": None if item.history is None else [
            {"at": h.at, "done": h.done, "when": h.when} for h in item.history
        ],
        "title": item.title,
        "body": item.body,
        "deadline_at": item.deadline_at,
        "status": item.status,
        "priority": item.priority,
        "reminders": item.reminders,
        "created_at": item.created_at,
        "completed_at": item.completed_at,
        "deleted_at": item.deleted_at,
        # None — устройство о поле не знает (старое приложение), см. fill_missing.
        "categories": None if item.category_ids is None else [str(c) for c in item.category_ids],
        "tags": item.tags,
        "checklist": None if item.checklist is None else [
            {"id": str(e.id), "text": e.text, "done": e.done, "position": e.position} for e in item.checklist
        ],
        "attachments": None if item.attachments is None else [
            {"id": str(a.id), "name": a.name, "mime": a.mime, "size": a.size, "sha256": a.sha256,
             "created_at": a.created_at}
            for a in item.attachments
        ],
    }


def _from_row(dk: DataKey, row: dict[str, Any], children: dict[str, list]) -> dict[str, Any]:
    content = _content(dk, row)
    return {
        "repeat": _repeat_from_payload(content.get("repeat")),
        "history": _history_from_payload(content.get("history")),
        "money": dict(content.get("money") or {}),
        "alert": content.get("alert") or "ring",
        "ai": _ai_from_payload(content.get("ai")),
        "server": dict(content.get("server") or {}),
        "pinned": bool(content.get("pinned")),
        "title": content["title"],
        "body": content.get("body", ""),
        "deadline_at": row["deadline_at"],
        "status": row["status"],
        "priority": row["priority"],
        "reminders": row["reminders"],
        "created_at": row["created_at"],
        "completed_at": row["completed_at"],
        "deleted_at": row["deleted_at"],
        **{key: list(children[key]) for key in EMPTY_CHILDREN},
    }


def _load_children(conn, dk: DataKey, item_ids: list[UUID]) -> dict[UUID, dict[str, list]]:
    """Категории, теги, чек-листы и вложения набора записей — четырьмя запросами
    на всю страницу, а не по запросу на запись. Вызывается только с id, уже
    отобранными по владельцу."""
    children: dict[UUID, dict[str, list]] = {
        item_id: {key: [] for key in EMPTY_CHILDREN} for item_id in item_ids
    }
    if not item_ids:
        return children
    for row in conn.execute(
        "select item_id, category_id from item_categories where item_id = any(%s)", (item_ids,)
    ).fetchall():
        children[row["item_id"]]["categories"].append(str(row["category_id"]))
    for row in conn.execute(
        "select item_id, tag_bidx, tag_enc from item_tags where item_id = any(%s)", (item_ids,)
    ).fetchall():
        children[row["item_id"]]["tags"].append(dk.decrypt_text(row["tag_enc"], TAG, row["tag_bidx"]))
    for row in conn.execute(
        "select id, item_id, text_enc, done, position from checklist_items where item_id = any(%s)",
        (item_ids,),
    ).fetchall():
        children[row["item_id"]]["checklist"].append({
            "id": str(row["id"]),
            "text": dk.decrypt_text(row["text_enc"], CHECKLIST_TEXT, row["id"]),
            "done": row["done"],
            "position": row["position"],
        })
    for row in conn.execute(
        """
        select id, item_id, filename_enc, mime, size_bytes, sha256_enc, created_at, uploaded_at
          from attachments where item_id = any(%s)
        """,
        (item_ids,),
    ).fetchall():
        children[row["item_id"]]["attachments"].append({
            "id": str(row["id"]),
            "name": dk.decrypt_text(row["filename_enc"], ATTACHMENT_NAME, row["id"]),
            "mime": row["mime"],
            "size": row["size_bytes"],
            "sha256": dk.decrypt_text(row["sha256_enc"], ATTACHMENT_SHA256, row["id"]) if row["sha256_enc"] else "",
            "created_at": row["created_at"],
            "uploaded": row["uploaded_at"] is not None,
        })
    return children


def _existing_categories(conn, user_id: UUID, ids: list[str]) -> list[str]:
    """Только категории этого пользователя, которые есть сейчас: ссылка на
    удалённую или чужую категорию молча отбрасывается."""
    if not ids:
        return []
    rows = conn.execute(
        "select id from categories where user_id = %s and id = any(%s)",
        (user_id, [UUID(i) for i in ids]),
    ).fetchall()
    found = {str(r["id"]) for r in rows}
    return sorted(i for i in ids if i in found)


def _write_children(conn, dk: DataKey, caller: Caller, item_id: UUID, new: dict[str, Any],
                    old: dict[str, Any], doomed: list[str]) -> None:
    """Записать категории, теги, чек-лист и вложения, если они поменялись.
    Ключи хранения удалённых вложений складываются в doomed: файлы стираются
    после фиксации транзакции, иначе откат оставил бы запись без файла."""
    if new["categories"] != old["categories"]:
        conn.execute("delete from item_categories where item_id = %s", (item_id,))
        if new["categories"]:
            conn.execute(
                """
                insert into item_categories (item_id, category_id)
                select %s, id from categories where id = any(%s) and user_id = %s
                """,
                (item_id, [UUID(c) for c in new["categories"]], caller.user_id),
            )

    if [t.casefold() for t in new["tags"]] != [t.casefold() for t in old["tags"]] or new["tags"] != old["tags"]:
        conn.execute("delete from item_tags where item_id = %s", (item_id,))
        for tag in new["tags"]:
            bidx = dk.blind_index(TAG, tag)
            conn.execute(
                "insert into item_tags (item_id, tag_bidx, tag_enc) values (%s, %s, %s) on conflict do nothing",
                (item_id, bidx, dk.encrypt_text(tag, TAG, bidx)),
            )

    if new["checklist"] != old["checklist"]:
        conn.execute("delete from checklist_items where item_id = %s", (item_id,))
        for entry in new["checklist"]:
            entry_id = UUID(entry["id"])
            conn.execute(
                """
                insert into checklist_items (id, item_id, text_enc, done, position)
                     values (%s, %s, %s, %s, %s)
                """,
                (entry_id, item_id, dk.encrypt_text(entry["text"], CHECKLIST_TEXT, entry_id),
                 entry["done"], entry["position"]),
            )

    old_ids = {a["id"] for a in old["attachments"]}
    new_ids = {a["id"] for a in new["attachments"]}
    removed = old_ids - new_ids
    if removed:
        for row in conn.execute(
            "delete from attachments where item_id = %s and id = any(%s) returning storage_key",
            (item_id, [UUID(a) for a in removed]),
        ).fetchall():
            doomed.append(row["storage_key"])
    for meta in new["attachments"]:
        if meta["id"] in old_ids:
            continue
        attachment_id = UUID(meta["id"])
        conn.execute(
            """
            insert into attachments (id, item_id, filename_enc, mime, size_bytes, sha256_enc,
                                     storage_key, created_at)
                 values (%s, %s, %s, %s, %s, %s, %s, %s)
            """,
            (attachment_id, item_id, dk.encrypt_text(meta["name"], ATTACHMENT_NAME, attachment_id),
             meta["mime"], meta["size"], dk.encrypt_text(meta["sha256"], ATTACHMENT_SHA256, attachment_id),
             f"{caller.user_id}/{attachment_id}", meta["created_at"]),
        )


def remove_files(storage_keys: list[str]) -> None:
    """Стереть файлы вложений, чьи описания уже удалены из базы."""
    root = Path(settings().attachments_dir)
    for key in storage_keys:
        try:
            (root / key).unlink(missing_ok=True)
        except OSError as exc:
            # Не страшно: оставшийся файл подберёт обслуживание (housekeeping).
            log.warning("файл вложения не удалён (%s): %s", key, exc)


def _device_name(conn, device_id: Optional[UUID]) -> Optional[str]:
    if device_id is None:
        return None
    row = conn.execute("select name from devices where id = %s", (device_id,)).fetchone()
    return row["name"] if row else None


def _out(dk: DataKey, row: dict[str, Any], device: Optional[str], children: dict[str, list]) -> SyncItemOut:
    content = _content(dk, row)
    checklist = sorted(children["checklist"], key=lambda e: (e["position"], e["id"]))
    attachments = sorted(children["attachments"], key=lambda a: (a["created_at"], a["id"]))
    return SyncItemOut(
        id=row["id"],
        title=content["title"],
        body=content.get("body", ""),
        deadline_at=row["deadline_at"],
        status=row["status"],
        priority=row["priority"],
        reminders=row["reminders"],
        created_at=row["created_at"],
        updated_at=row["updated_at"],
        completed_at=row["completed_at"],
        deleted_at=row["deleted_at"],
        rev=row["rev"],
        updated_by=device,
        category_ids=sorted(children["categories"]),
        tags=sorted(children["tags"], key=lambda t: (t.casefold(), t)),
        checklist=[ChecklistEntry(**e) for e in checklist],
        attachments=[AttachmentOut(**a) for a in attachments],
        repeat=content.get("repeat") or None,
        history=content.get("history") or [],
        money=Money(**content["money"]) if content.get("money") else None,
        alert=content.get("alert") or "ring",
        ai=AiRequest(**content["ai"]) if content.get("ai") else None,
        ai_result=_ai_result_out(content.get("ai_result")),
        server=_server_out(content.get("server")),
        pinned=bool(content.get("pinned")),
    )


def _deleted_forever(conn, user_id: UUID, item_id: UUID) -> bool:
    row = conn.execute(
        "select 1 from change_log where user_id = %s and entity_id = %s and op = 'delete' limit 1",
        (user_id, item_id),
    ).fetchone()
    return row is not None


# ------------------------------------------------------------------ правки

def _insert(conn, dk: DataKey, caller: Caller, item_id: UUID, data: dict[str, Any]) -> dict[str, Any]:
    now = datetime.now(timezone.utc)
    completed = data["completed_at"] or (now if data["status"] == "done" else None)
    content = {
        "title": data["title"], "body": data["body"], "recurrence": None,
        "repeat": _repeat_to_payload(data["repeat"]), "history": _history_to_payload(data["history"]),
        "money": _money_to_payload(data["money"]), "alert": data["alert"], "ai": _ai_to_payload(data.get("ai") or {}),
        "server": _server_to_payload(data.get("server")),
        "pinned": bool(data.get("pinned")),
    }
    if data.get("ai_result") is not None:
        content["ai_result"] = data["ai_result"]
    payload = _seal(dk, item_id, content)
    return conn.execute(
        """
        insert into items (id, user_id, payload, deadline_at, status, priority, reminders,
                           created_at, completed_at, cancelled_at, deleted_at, updated_by_device)
             values (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
          returning *
        """,
        (item_id, caller.user_id, payload, data["deadline_at"], data["status"], data["priority"],
         data["reminders"], data["created_at"], completed,
         now if data["status"] == "cancelled" else None, data["deleted_at"], caller.device_id),
    ).fetchone()


def _update(conn, dk: DataKey, caller: Caller, row: dict[str, Any], data: dict[str, Any]) -> dict[str, Any]:
    content = _content(dk, row)
    content["title"], content["body"] = data["title"], data["body"]
    content["repeat"] = _repeat_to_payload(data["repeat"])
    content["history"] = _history_to_payload(data["history"])
    content["money"] = _money_to_payload(data["money"])
    content["alert"] = data["alert"]
    if "ai" in data:
        content["ai"] = _ai_to_payload(data["ai"])
    if "server" in data:
        content["server"] = _server_to_payload(data["server"])
    if data.get("pinned") is not None:
        content["pinned"] = bool(data["pinned"])
    if "ai_result" in data:
        # Состояние запроса к ИИ меняет только сервер; без ключа — остаётся как было.
        if data["ai_result"] is None:
            content.pop("ai_result", None)
        else:
            content["ai_result"] = data["ai_result"]
    completed = data["completed_at"] or (datetime.now(timezone.utc) if data["status"] == "done" else None)
    return conn.execute(
        """
        update items
           set payload = %s, deadline_at = %s, status = %s, priority = %s, reminders = %s,
               completed_at = %s,
               cancelled_at = case when %s = 'cancelled' then coalesce(cancelled_at, now()) end,
               deleted_at = %s, updated_by_device = %s
         where id = %s and user_id = %s
     returning *
        """,
        (_seal(dk, row["id"], content), data["deadline_at"], data["status"], data["priority"],
         data["reminders"], completed, data["status"], data["deleted_at"], caller.device_id,
         row["id"], caller.user_id),
    ).fetchone()


def _result_item(conn, dk: DataKey, row: dict[str, Any]) -> SyncItemOut:
    children = _load_children(conn, dk, [row["id"]])[row["id"]]
    return _out(dk, row, _device_name(conn, row["updated_by_device"]), children)


def apply_change(conn, dk: DataKey, caller: Caller, change: SyncChange, doomed: list[str],
                 aliases: Optional[dict[str, str]] = None) -> SyncResult:
    item_id = change.item.id
    sent = normalize(_from_in(change.item))
    mine = dict(sent)
    if aliases and mine["categories"] is not None:
        # Категория этого же обмена оказалась повтором уже существующей —
        # запись сразу получает существующую, а не теряет категорию.
        mine["categories"] = [aliases.get(c, c) for c in mine["categories"]]
    mine = normalize(mine)

    row = conn.execute("select * from items where id = %s for update", (item_id,)).fetchone()

    if row is None:
        # Устройство уже синхронизировало эту запись, а на сервере её нет —
        # значит, её удалили навсегда на другом устройстве. Молча воскрешать
        # нельзя, молча терять правку — тоже: решает человек.
        if change.base_rev > 0 and not change.force and _deleted_forever(conn, caller.user_id, item_id):
            return SyncResult(id=item_id, result="conflict", detail="удалена навсегда на другом устройстве")
        data = normalize(fill_missing(mine, None))
        data["categories"] = _existing_categories(conn, caller.user_id, data["categories"])
        plan = ai_store.plan_change(conn, dk, caller.user_id, {}, data["ai"], False, data["deleted_at"] is not None,
                                    None, datetime.now(timezone.utc))
        if plan.result is not ai_store.UNCHANGED:
            data["ai_result"] = plan.result
        row = _insert(conn, dk, caller, item_id, data)
        _write_children(conn, dk, caller, item_id, data, EMPTY_CHILDREN, doomed)
        ai_store.apply_plan(conn, caller.user_id, item_id, plan)
        # Запрос к ИИ поставлен в очередь — устройство получает запись назад вместе с его состоянием.
        if plan.result is ai_store.UNCHANGED and same(data, fill_missing(sent, None)):
            return SyncResult(id=item_id, result="ok", rev=row["rev"])
        return SyncResult(id=item_id, result="merged", rev=row["rev"], item=_result_item(conn, dk, row))

    if row["user_id"] != caller.user_id:
        # Совпадение id с чужой записью: ни подтверждать, ни раскрывать её нельзя.
        return SyncResult(id=item_id, result="rejected", detail="id занят")

    children = _load_children(conn, dk, [item_id])[item_id]
    theirs = normalize(_from_row(dk, row, children))
    mine = normalize(fill_missing(mine, theirs))
    sent = normalize(fill_missing(sent, theirs))

    if change.force or change.base_rev == row["rev"]:
        # Человек выбрал эту версию — или с момента базы запись никто не трогал.
        merged, conflicts = dict(mine), []
    else:
        base = _from_in(change.base) if change.base is not None else None
        outcome = merge(base, mine, theirs)
        merged, conflicts = outcome.merged, outcome.conflicts

    if conflicts:
        return SyncResult(
            id=item_id,
            result="conflict",
            rev=row["rev"],
            item=_out(dk, row, _device_name(conn, row["updated_by_device"]), children),
            detail=", ".join(conflicts),
        )

    merged["categories"] = _existing_categories(conn, caller.user_id, merged["categories"])
    ai_result = _content(dk, row).get("ai_result")
    plan = ai_store.plan_change(
        conn, dk, caller.user_id, theirs.get("ai") or {}, merged.get("ai") or {},
        theirs["deleted_at"] is not None, merged["deleted_at"] is not None, ai_result, datetime.now(timezone.utc),
    )
    if not same(merged, theirs) or plan.result is not ai_store.UNCHANGED:
        data = dict(merged)
        if plan.result is not ai_store.UNCHANGED:
            data["ai_result"] = plan.result
        row = _update(conn, dk, caller, row, data)
        _write_children(conn, dk, caller, item_id, merged, theirs, doomed)
    ai_store.apply_plan(conn, caller.user_id, item_id, plan)

    # «Принято как есть» — только если на сервере теперь ровно то, что устройство прислало.
    # Ответ ИИ устройство не присылает, а сервер мог записать его, пока правка была в
    # пути, — поэтому у записи с ответом устройство всегда получает её назад целиком.
    if plan.result is ai_store.UNCHANGED and not ai_result and same(merged, sent):
        return SyncResult(id=item_id, result="ok", rev=row["rev"])
    return SyncResult(id=item_id, result="merged", rev=row["rev"], item=_result_item(conn, dk, row))


def apply_deletion(conn, dk: DataKey, caller: Caller, deletion: SyncDeletion, doomed: list[str]) -> SyncResult:
    row = conn.execute(
        "select * from items where id = %s and user_id = %s for update",
        (deletion.id, caller.user_id),
    ).fetchone()
    if row is None:
        return SyncResult(id=deletion.id, result="gone")

    # Пока устройство держало запись в корзине, её поменяли на другом —
    # удалять навсегда чужую свежую правку нельзя, решает человек.
    if not deletion.force and row["rev"] != deletion.base_rev and row["deleted_at"] is None:
        return SyncResult(
            id=deletion.id,
            result="conflict",
            rev=row["rev"],
            item=_result_item(conn, dk, row),
            detail="изменена на другом устройстве",
        )

    doomed.extend(
        r["storage_key"]
        for r in conn.execute("select storage_key from attachments where item_id = %s", (deletion.id,)).fetchall()
    )
    # Удаление записывается в журнал с этим устройством: по журналу остальные
    # устройства узнают, что запись ушла навсегда.
    conn.execute("update items set updated_by_device = %s where id = %s", (caller.device_id, deletion.id))
    conn.execute("delete from items where id = %s and user_id = %s", (deletion.id, caller.user_id))
    return SyncResult(id=deletion.id, result="gone")


# --------------------------------------------------------------- категории

def categories_tag(conn, user_id: UUID) -> str:
    version = conn.execute(
        "select categories_version from users where id = %s", (user_id,)
    ).fetchone()["categories_version"]
    return f"v{version}"


def list_categories(conn, dk: DataKey, user_id: UUID) -> list[SyncCategoryOut]:
    rows = conn.execute(
        "select id, name_enc, color, position from categories where user_id = %s", (user_id,)
    ).fetchall()
    result = [
        SyncCategoryOut(
            id=row["id"],
            name=dk.decrypt_text(row["name_enc"], CATEGORY_NAME, row["id"]),
            color=row["color"],
            position=row["position"],
        )
        for row in rows
    ]
    # Порядок — здесь, после расшифровки: база имён не видит.
    result.sort(key=lambda c: (c.position, c.name.casefold(), str(c.id)))
    return result


def _category_out(dk: DataKey, row: dict[str, Any]) -> SyncCategoryOut:
    return SyncCategoryOut(
        id=row["id"],
        name=dk.decrypt_text(row["name_enc"], CATEGORY_NAME, row["id"]),
        color=row["color"],
        position=row["position"],
    )


def apply_category_change(conn, dk: DataKey, caller: Caller, category: SyncCategoryIn) -> CategoryResult:
    row = conn.execute("select * from categories where id = %s for update", (category.id,)).fetchone()
    if row is not None and row["user_id"] != caller.user_id:
        return CategoryResult(id=category.id, result="rejected", detail="id занят")

    bidx = dk.blind_index(CATEGORY_NAME, category.name)
    clash = conn.execute(
        "select * from categories where user_id = %s and name_bidx = %s and id <> %s",
        (caller.user_id, bidx, category.id),
    ).fetchone()
    if clash is not None:
        if row is None:
            # Такую же категорию завели на другом устройстве, пока не было связи:
            # устройство переводит свои записи на неё, а свою убирает.
            return CategoryResult(id=category.id, result="duplicate", category=_category_out(dk, clash))
        return CategoryResult(
            id=category.id, result="rejected", category=_category_out(dk, row),
            detail="категория с таким именем уже есть",
        )

    if row is None:
        conn.execute(
            """
            insert into categories (id, user_id, name_enc, name_bidx, color, position, updated_by_device)
                 values (%s, %s, %s, %s, %s, %s, %s)
            """,
            (category.id, caller.user_id, dk.encrypt_text(category.name, CATEGORY_NAME, category.id),
             bidx, category.color, category.position, caller.device_id),
        )
        bump_categories(conn, caller.user_id)
        return CategoryResult(id=category.id, result="ok")

    current = _category_out(dk, row)
    if (current.name, current.color.upper(), current.position) != (category.name, category.color, category.position):
        conn.execute(
            """
            update categories
               set name_enc = %s, name_bidx = %s, color = %s, position = %s, updated_by_device = %s
             where id = %s
            """,
            (dk.encrypt_text(category.name, CATEGORY_NAME, category.id), bidx, category.color,
             category.position, caller.device_id, category.id),
        )
        bump_categories(conn, caller.user_id)
    return CategoryResult(id=category.id, result="ok")


def apply_category_deletion(conn, caller: Caller, category_id: UUID) -> CategoryResult:
    row = conn.execute(
        "select id from categories where id = %s and user_id = %s for update", (category_id, caller.user_id)
    ).fetchone()
    if row is None:
        return CategoryResult(id=category_id, result="gone")
    # Записи с этой категорией уходят на устройства заново — уже без неё.
    conn.execute(
        """
        update items set updated_by_device = %s
         where id in (select item_id from item_categories where category_id = %s)
        """,
        (caller.device_id, category_id),
    )
    conn.execute("delete from categories where id = %s", (category_id,))
    bump_categories(conn, caller.user_id)
    return CategoryResult(id=category_id, result="gone")


def insert_acks(conn, caller: Caller, acks: list[AckIn]) -> None:
    for ack in acks:
        # Реакция на чужую запись молча отбрасывается.
        conn.execute(
            """
            insert into reminder_acks (item_id, device_id, offset_min, action, snooze_until, acted_at, fire_at)
            select %s, %s, %s, %s, %s, %s, %s
             where exists (select 1 from items where id = %s and user_id = %s)
            """,
            (ack.item_id, caller.device_id, ack.offset_min, ack.action, ack.snooze_until,
             ack.acted_at, ack.fire_at, ack.item_id, caller.user_id),
        )


def _guarded(conn, action, fallback_id: UUID, doomed: list[str], result_type=SyncResult):
    """Каждая правка — в своей точке сохранения: одна некорректная не ломает остальные.
    Файлы, которые правка собралась стереть, стираются, только если она прошла."""
    mine: list[str] = []
    try:
        with conn.transaction():
            result = action(mine)
    except psycopg.errors.IntegrityError as exc:
        return result_type(id=fallback_id, result="rejected", detail=exc.diag.constraint_name or "ограничение базы")
    doomed.extend(mine)
    return result


# -------------------------------------------------------------- обработчики

@router.post("/sync", response_model=SyncResponse, summary="Обмен изменениями с устройством")
def sync(body: SyncRequest, caller: Caller = Depends(current_caller)) -> SyncResponse:
    with connection() as conn:
        instance_id = _instance_id(conn)
        reset = body.instance_id is not None and body.instance_id != instance_id
        dk = data_key(conn, caller.user_id)

        results: list[SyncResult] = []
        deletion_results: list[SyncResult] = []
        category_results: list[CategoryResult] = []
        doomed: list[str] = []
        if not reset:
            for category in body.category_changes:
                category_results.append(_guarded(
                    conn, lambda _, c=category: apply_category_change(conn, dk, caller, c),
                    category.id, doomed, CategoryResult,
                ))
            for category_id in body.category_deletions:
                category_results.append(_guarded(
                    conn, lambda _, i=category_id: apply_category_deletion(conn, caller, i),
                    category_id, doomed, CategoryResult,
                ))
            aliases = {
                str(r.id): str(r.category.id)
                for r in category_results
                if r.result == "duplicate" and r.category is not None
            }
            for change in body.changes:
                results.append(_guarded(
                    conn, lambda d, c=change: apply_change(conn, dk, caller, c, d, aliases), change.item.id, doomed,
                ))
            for deletion in body.deletions:
                deletion_results.append(_guarded(
                    conn, lambda d, x=deletion: apply_deletion(conn, dk, caller, x, d), deletion.id, doomed,
                ))
            insert_acks(conn, caller, body.acks)

        since_at, since_id = (EPOCH, ZERO_ID) if reset else decode_cursor(body.cursor)
        started = conn.execute("select clock_timestamp() as t").fetchone()["t"]

        rows = conn.execute(
            """
            select i.*, d.name as device_name
              from items i
              left join devices d on d.id = i.updated_by_device
             where i.user_id = %s
               and (i.updated_at, i.id) > (%s, %s)
             order by i.updated_at, i.id
             limit %s
            """,
            (caller.user_id, since_at, since_id, body.limit + 1),
        ).fetchall()
        more = len(rows) > body.limit
        rows = rows[: body.limit]

        deleted = [
            row["entity_id"]
            for row in conn.execute(
                """
                select distinct c.entity_id
                  from change_log c
                 where c.user_id = %s
                   and c.op = 'delete'
                   and c.at > %s
                   and not exists (select 1 from items i where i.id = c.entity_id)
                """,
                (caller.user_id, since_at - OVERLAP),
            ).fetchall()
        ]

        page_children = _load_children(conn, dk, [row["id"] for row in rows])
        items = [_out(dk, row, row["device_name"], page_children[row["id"]]) for row in rows]
        cursor = (
            encode_cursor(rows[-1]["updated_at"], rows[-1]["id"])
            if more
            else encode_cursor(started - OVERLAP, ZERO_ID)
        )

        if body.settings is not None and not reset:
            conn.execute(
                "update users set quiet_enabled = %s, quiet_from = %s, quiet_to = %s where id = %s",
                (body.settings.quiet_enabled, body.settings.quiet_from, body.settings.quiet_to, caller.user_id),
            )
        user = conn.execute(
            "select timezone, quiet_enabled, quiet_from, quiet_to from users where id = %s",
            (caller.user_id,),
        ).fetchone()
        quiet = SyncSettings(**user)

        tag = categories_tag(conn, caller.user_id)
        categories = None if (tag == body.categories_tag and not reset) else list_categories(conn, dk, caller.user_id)

    # Транзакция зафиксирована — теперь можно стереть файлы удалённых вложений.
    remove_files(doomed)

    return SyncResponse(
        instance_id=instance_id,
        reset=reset,
        results=results,
        deletion_results=deletion_results,
        items=items,
        deleted=deleted,
        cursor=cursor,
        more=more,
        settings=quiet,
        category_results=category_results,
        categories=categories,
        categories_tag=tag,
    )


@router.post("/acks", status_code=status.HTTP_204_NO_CONTENT, summary="Реакции на звонок")
def post_acks(body: AckBatch, caller: Caller = Depends(current_caller)) -> None:
    with connection() as conn:
        insert_acks(conn, caller, body.acks)


@router.get("/acks", response_model=AckState, summary="Ответили ли на звонок на другом устройстве")
def get_acks(
    item_id: UUID,
    fire_at: datetime = Query(...),
    caller: Caller = Depends(current_caller),
) -> AckState:
    if fire_at.tzinfo is None:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, "fire_at нужен с часовым поясом")
    with connection() as conn:
        row = conn.execute(
            "select status, deleted_at, rev from items where id = %s and user_id = %s",
            (item_id, caller.user_id),
        ).fetchone()
        if row is None:
            return AckState(gone=True)
        acks = conn.execute(
            """
            select a.action, a.acted_at, a.snooze_until, d.name as device
              from reminder_acks a
              left join devices d on d.id = a.device_id
             where a.item_id = %s
               and a.fire_at = %s
               and a.device_id is distinct from %s
             order by a.acted_at
            """,
            (item_id, fire_at, caller.device_id),
        ).fetchall()
    return AckState(
        status=row["status"],
        deleted=row["deleted_at"] is not None,
        rev=row["rev"],
        acks=[AckOut(**a) for a in acks],
    )
