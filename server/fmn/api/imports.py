"""Перенос из платёжного бота (этап 6): программа на ПК присылает оба CSV из
/export бота, сервер заводит из них записи. Разбор — fmn/payments_import.py.

Записи создаются так же, как их создало бы устройство, и приезжают на все
устройства при следующем обмене. Повторный импорт тех же файлов ничего не
задваивает: id записей выводятся из id в боте.
"""

from __future__ import annotations

from datetime import datetime, timezone

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field

from .. import payments_import as pi
from ..db import connection
from ..keys import data_key
from ..sync import normalize
from .deps import Caller, current_caller
from .sync import EMPTY_CHILDREN, _insert, _write_children

router = APIRouter(tags=["Импорт"])

MAX_CSV = 900_000  # оба файла вместе укладываются в потолок запроса 2 МБ


class PaymentsBotImport(BaseModel):
    payments_csv: str = Field(max_length=MAX_CSV)
    expenses_csv: str = Field(max_length=MAX_CSV)


class ImportResult(BaseModel):
    payments: int
    expenses: int
    # Уже были (повторный импорт) или закрыты в боте.
    skipped: int
    problems: list[str] = Field(default_factory=list)


def _local_day(moment: datetime):
    return moment.astimezone(pi.ZONE).date()


@router.post("/import/payments-bot", response_model=ImportResult, summary="Перенести платежи и траты из бота")
def import_payments_bot(body: PaymentsBotImport, caller: Caller = Depends(current_caller)) -> ImportResult:
    try:
        parsed = pi.parse(body.payments_csv, body.expenses_csv)
    except pi.ImportError_ as exc:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, str(exc)) from None

    now = datetime.now(timezone.utc)
    created_payments = created_expenses = 0
    skipped = parsed.skipped
    with connection() as conn:
        dk = data_key(conn, caller.user_id)
        records = []
        for p in parsed.payments:
            deadline = p.deadline.astimezone(timezone.utc)
            records.append(("payment", p.source_id, {
                "title": p.title, "body": p.note, "deadline_at": deadline,
                "status": "active" if _local_day(deadline) <= _local_day(now) else "planned",
                "priority": "normal", "reminders": [d * 1440 for d in p.remind_days],
                "created_at": now, "completed_at": None, "deleted_at": None,
                "repeat": {"freq": p.freq, "every": 1, "days": [], "anchor": deadline} if p.freq else {},
                "history": [], "alert": "quiet",
                "money": {"amount": p.amount, "currency": p.currency, "category": p.category, "of": None},
            }))
        for e in parsed.expenses:
            spent = e.spent_at.astimezone(timezone.utc)
            records.append(("expense", e.source_id, {
                "title": e.title, "body": "", "deadline_at": None, "status": "done", "priority": "normal",
                "reminders": [], "created_at": spent, "completed_at": spent, "deleted_at": None,
                "repeat": {}, "history": [], "alert": "ring",
                "money": {"amount": e.amount, "currency": e.currency, "category": e.category, "of": None},
            }))
        for kind, source_id, data in records:
            item_id = pi.item_id(caller.user_id, kind, source_id)
            exists = conn.execute("select 1 from items where id = %s", (item_id,)).fetchone()
            if exists:
                skipped += 1
                continue
            data = normalize({**data, "categories": [], "tags": [], "checklist": [], "attachments": []})
            _insert(conn, dk, caller, item_id, data)
            _write_children(conn, dk, caller, item_id, data, EMPTY_CHILDREN, [])
            if kind == "payment":
                created_payments += 1
            else:
                created_expenses += 1

    return ImportResult(payments=created_payments, expenses=created_expenses, skipped=skipped,
                        problems=parsed.problems[:50])
