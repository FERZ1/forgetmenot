"""Действия с записью на самом сервере (этап 6): «Готово» и «Оплачено» из Telegram.

Обычно записи меняют устройства, а сервер только сливает правки. Кнопка в
Telegram — исключение: нажатие приходит на сервер, и он делает ровно то же,
что сделало бы устройство (Windows — core/src/repo.rs, mark_done; Android —
ItemsRepository.markDone):

* разовая запись закрывается;
* у повторяющейся срок переезжает на следующий раз, в историю ложится
  «сделано», чек-лист начинается заново;
* у повторяющегося платежа ещё и записывается трата — отдельная выполненная
  запись с той же суммой и ссылкой на платёж. Разовый платёж, закрываясь,
  сам становится тратой.

Правка проходит тем же путём, что правка устройства: ревизия растёт, и
устройства забирают её при следующем обмене. Прежнее состояние возвращается
undo() — если с тех пор запись никто не трогал.
"""

from __future__ import annotations

import uuid
from dataclasses import dataclass
from datetime import datetime
from typing import Any, Optional
from uuid import UUID

from . import recurrence
from .api.deps import Caller
from .api.sync import EMPTY_CHILDREN, _from_row, _insert, _load_children, _update, _write_children
from .crypto import DataKey
from .sync import fill_missing, normalize


def _caller(user_id: UUID) -> Caller:
    # Правка без устройства: в журнале изменений и у «кто менял последним» — пусто.
    return Caller(user_id=user_id, device_id=None, login="", timezone="", quiet_enabled=False, row={})


def _local_date(moment: datetime):
    return moment.astimezone(recurrence.ZONE).date()


@dataclass
class Done:
    item_id: UUID
    rev: int
    paid: bool
    next_deadline: Optional[datetime]
    expense_id: Optional[UUID]
    before: dict[str, Any]


def _load(conn, dk: DataKey, user_id: UUID, item_id: UUID):
    row = conn.execute(
        "select * from items where id = %s and user_id = %s for update", (item_id, user_id)
    ).fetchone()
    if row is None:
        return None, None
    children = _load_children(conn, dk, [item_id])[item_id]
    return row, normalize(fill_missing(_from_row(dk, row, children), None))


def _snapshot(item: dict[str, Any]) -> dict[str, Any]:
    """То, что меняет «Готово», — чтобы «Отменить» вернуло как было."""
    return {
        "deadline_at": item["deadline_at"].isoformat() if item["deadline_at"] else None,
        "status": item["status"],
        "completed_at": item["completed_at"].isoformat() if item["completed_at"] else None,
        "history": [{"at": h["at"].isoformat(), "done": h["done"], "when": h["when"].isoformat()}
                    for h in item["history"]],
        "checklist": {e["id"]: e["done"] for e in item["checklist"]},
    }


def complete(conn, dk: DataKey, user_id: UUID, item_id: UUID, now: datetime,
             expect_deadline: Optional[datetime] = None) -> Optional[Done]:
    """«Готово» («Оплачено» у записи с суммой). None — запись уже закрыта,
    удалена или её срок с тех пор сдвинули (expect_deadline не совпал)."""
    row, item = _load(conn, dk, user_id, item_id)
    if row is None or item["deleted_at"] is not None or item["status"] not in ("planned", "active"):
        return None
    if expect_deadline is not None and (item["deadline_at"] is None
                                        or abs((item["deadline_at"] - expect_deadline).total_seconds()) >= 1):
        return None

    before = _snapshot(item)
    new = dict(item)
    rule = item["repeat"] if item["deadline_at"] is not None else {}
    next_deadline = None
    if rule:
        deadline = item["deadline_at"]
        next_deadline = recurrence.after_done(recurrence.Rule.parse(rule), deadline, now)
        new["history"] = item["history"] + [{"at": deadline, "done": True, "when": now}]
        new["deadline_at"] = next_deadline
        new["status"] = "active" if _local_date(next_deadline) <= _local_date(now) else "planned"
        new["completed_at"] = None
        new["checklist"] = [dict(e, done=False) for e in item["checklist"]]
    else:
        new["status"], new["completed_at"] = "done", now
    new = normalize(new)

    caller = _caller(user_id)
    doomed: list[str] = []
    updated = _update(conn, dk, caller, row, new)
    _write_children(conn, dk, caller, item_id, new, item, doomed)

    expense_id = None
    if item["money"] and rule:
        expense_id = uuid.uuid4()
        expense = normalize({
            "title": item["title"], "body": "", "deadline_at": None, "status": "done", "priority": "normal",
            "reminders": [], "created_at": now, "completed_at": now, "deleted_at": None,
            "repeat": {}, "history": [], "alert": "ring",
            "money": {**item["money"], "of": str(item_id)},
            "categories": list(item["categories"]), "tags": list(item["tags"]), "checklist": [], "attachments": [],
        })
        _insert(conn, dk, caller, expense_id, expense)
        _write_children(conn, dk, caller, expense_id, expense, EMPTY_CHILDREN, doomed)

    return Done(item_id=item_id, rev=updated["rev"], paid=bool(item["money"]), next_deadline=next_deadline,
                expense_id=expense_id, before=before)


def undo(conn, dk: DataKey, user_id: UUID, item_id: UUID, before: dict[str, Any], rev_after: int,
         expense_id: Optional[UUID]) -> bool:
    """Вернуть запись как было до «Готово». False — с тех пор её уже меняли."""
    row, item = _load(conn, dk, user_id, item_id)
    if row is None or row["rev"] != rev_after:
        return False
    restored = dict(item)
    restored["deadline_at"] = datetime.fromisoformat(before["deadline_at"]) if before["deadline_at"] else None
    restored["status"] = before["status"]
    restored["completed_at"] = datetime.fromisoformat(before["completed_at"]) if before["completed_at"] else None
    restored["history"] = [{"at": datetime.fromisoformat(h["at"]), "done": h["done"],
                            "when": datetime.fromisoformat(h["when"])} for h in before["history"]]
    restored["checklist"] = [dict(e, done=before["checklist"].get(e["id"], e["done"])) for e in item["checklist"]]
    restored = normalize(restored)
    caller = _caller(user_id)
    _update(conn, dk, caller, row, restored)
    _write_children(conn, dk, caller, item_id, restored, item, [])
    if expense_id is not None:
        conn.execute("delete from items where id = %s and user_id = %s", (expense_id, user_id))
    return True
