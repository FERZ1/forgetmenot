"""Синхронизация устройств (этап 2).

Один запрос делает обмен целиком: устройство отдаёт свои правки, удаления и
реакции на звонки и забирает всё, что изменилось на сервере с прошлого раза.
Устройство работает офлайн и само звонит по срокам, поэтому сервер здесь —
место встречи копий, а не источник напоминаний.

Как сливаются правки одной записи с разных устройств — в fmn/sync.py.

Курсор приёма — момент изменения записи и её id, с перекрытием в пару минут
на последней странице. Перекрытие нужно из-за транзакций: запись, изменённая
чуть раньше чтения, но подтверждённая чуть позже, иначе проскочила бы мимо.
Повторно присланное устройство узнаёт по ревизии и пропускает.
"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from typing import Any, Optional
from uuid import UUID

import psycopg
from fastapi import APIRouter, Depends, HTTPException, Query, status

from ..crypto import DataKey
from ..db import connection
from ..keys import data_key
from ..schemas import (
    AckBatch,
    AckIn,
    AckOut,
    AckState,
    SyncChange,
    SyncDeletion,
    SyncItemIn,
    SyncItemOut,
    SyncRequest,
    SyncResponse,
    SyncResult,
    SyncSettings,
)
from ..sync import merge, normalize, same
from .deps import Caller, current_caller
from .items import _content, _seal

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


def _from_in(item: SyncItemIn) -> dict[str, Any]:
    return {
        "title": item.title,
        "body": item.body,
        "deadline_at": item.deadline_at,
        "status": item.status,
        "priority": item.priority,
        "reminders": item.reminders,
        "created_at": item.created_at,
        "completed_at": item.completed_at,
        "deleted_at": item.deleted_at,
    }


def _from_row(dk: DataKey, row: dict[str, Any]) -> dict[str, Any]:
    content = _content(dk, row)
    return {
        "title": content["title"],
        "body": content.get("body", ""),
        "deadline_at": row["deadline_at"],
        "status": row["status"],
        "priority": row["priority"],
        "reminders": row["reminders"],
        "created_at": row["created_at"],
        "completed_at": row["completed_at"],
        "deleted_at": row["deleted_at"],
    }


def _device_name(conn, device_id: Optional[UUID]) -> Optional[str]:
    if device_id is None:
        return None
    row = conn.execute("select name from devices where id = %s", (device_id,)).fetchone()
    return row["name"] if row else None


def _out(dk: DataKey, row: dict[str, Any], device: Optional[str]) -> SyncItemOut:
    content = _content(dk, row)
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
    payload = _seal(dk, item_id, {"title": data["title"], "body": data["body"], "recurrence": None})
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


def apply_change(conn, dk: DataKey, caller: Caller, change: SyncChange) -> SyncResult:
    item_id = change.item.id
    mine = normalize(_from_in(change.item))

    row = conn.execute("select * from items where id = %s for update", (item_id,)).fetchone()

    if row is None:
        # Устройство уже синхронизировало эту запись, а на сервере её нет —
        # значит, её удалили навсегда на другом устройстве. Молча воскрешать
        # нельзя, молча терять правку — тоже: решает человек.
        if change.base_rev > 0 and not change.force and _deleted_forever(conn, caller.user_id, item_id):
            return SyncResult(id=item_id, result="conflict", detail="удалена навсегда на другом устройстве")
        row = _insert(conn, dk, caller, item_id, mine)
        return SyncResult(id=item_id, result="ok", rev=row["rev"])

    if row["user_id"] != caller.user_id:
        # Совпадение id с чужой записью: ни подтверждать, ни раскрывать её нельзя.
        return SyncResult(id=item_id, result="rejected", detail="id занят")

    theirs = _from_row(dk, row)

    if change.force or change.base_rev == row["rev"]:
        # Человек выбрал эту версию — или с момента базы запись никто не трогал.
        merged, conflicts = mine, []
    else:
        base = _from_in(change.base) if change.base is not None else None
        outcome = merge(base, mine, theirs)
        merged, conflicts = outcome.merged, outcome.conflicts

    if conflicts:
        return SyncResult(
            id=item_id,
            result="conflict",
            rev=row["rev"],
            item=_out(dk, row, _device_name(conn, row["updated_by_device"])),
            detail=", ".join(conflicts),
        )

    if not same(merged, theirs):
        row = _update(conn, dk, caller, row, merged)

    if same(merged, mine):
        return SyncResult(id=item_id, result="ok", rev=row["rev"])
    return SyncResult(
        id=item_id,
        result="merged",
        rev=row["rev"],
        item=_out(dk, row, _device_name(conn, row["updated_by_device"])),
    )


def apply_deletion(conn, dk: DataKey, caller: Caller, deletion: SyncDeletion) -> SyncResult:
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
            item=_out(dk, row, _device_name(conn, row["updated_by_device"])),
            detail="изменена на другом устройстве",
        )

    # Удаление записывается в журнал с этим устройством: по журналу остальные
    # устройства узнают, что запись ушла навсегда.
    conn.execute("update items set updated_by_device = %s where id = %s", (caller.device_id, deletion.id))
    conn.execute("delete from items where id = %s and user_id = %s", (deletion.id, caller.user_id))
    return SyncResult(id=deletion.id, result="gone")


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


def _guarded(conn, action, fallback_id: UUID) -> SyncResult:
    """Каждая правка — в своей точке сохранения: одна некорректная не ломает остальные."""
    try:
        with conn.transaction():
            return action()
    except psycopg.errors.IntegrityError as exc:
        return SyncResult(id=fallback_id, result="rejected", detail=exc.diag.constraint_name or "ограничение базы")


# -------------------------------------------------------------- обработчики

@router.post("/sync", response_model=SyncResponse, summary="Обмен изменениями с устройством")
def sync(body: SyncRequest, caller: Caller = Depends(current_caller)) -> SyncResponse:
    with connection() as conn:
        instance_id = _instance_id(conn)
        reset = body.instance_id is not None and body.instance_id != instance_id
        dk = data_key(conn, caller.user_id)

        results: list[SyncResult] = []
        deletion_results: list[SyncResult] = []
        if not reset:
            for change in body.changes:
                results.append(_guarded(conn, lambda c=change: apply_change(conn, dk, caller, c), change.item.id))
            for deletion in body.deletions:
                deletion_results.append(
                    _guarded(conn, lambda d=deletion: apply_deletion(conn, dk, caller, d), deletion.id)
                )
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

        items = [_out(dk, row, row["device_name"]) for row in rows]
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
        settings = SyncSettings(**user)

    return SyncResponse(
        instance_id=instance_id,
        reset=reset,
        results=results,
        deletion_results=deletion_results,
        items=items,
        deleted=deleted,
        cursor=cursor,
        more=more,
        settings=settings,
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
