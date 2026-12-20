"""Перенос из платёжного бота (этап 6): разбор двух CSV из его /export.

Бот выгружает платежи (payments-ДАТА.csv) и траты (expenses-ДАТА.csv): UTF-8 с
BOM, разделитель «;», суммы с запятой («590,00»), статьи и повторы — словами.
Ячейки, начинавшиеся с = + - @, бот выгружает с апострофом впереди — здесь он
снимается.

Что получается в forgetmenot:

* действующий платёж — открытая запись с суммой; срок — дата платежа в 10:00
  по Москве (во столько бот присылал напоминания), напоминания — за те же
  дни, повтор — тот же, напоминать тихо (на устройствах уведомлением, в
  Telegram — сообщением). Закрытые и удалённые платежи не переносятся: их
  оплаты есть среди трат;
* трата — выполненная запись с суммой на её день.

Модуль держится на одной стандартной библиотеке — разбор проверяется обычными
юнит-тестами. id записей выводятся из id в боте: повторный импорт тех же
файлов ничего не задваивает.
"""

from __future__ import annotations

import csv
import io
import uuid
from dataclasses import dataclass, field
from datetime import date, datetime, time
from decimal import Decimal, InvalidOperation
from typing import Optional
from zoneinfo import ZoneInfo

ZONE = ZoneInfo("Europe/Moscow")
REMIND_AT = time(10, 0)
SPENT_AT = time(12, 0)
MAX_ROWS = 5000
NAMESPACE = uuid.UUID("0c9a8f43-5d2e-4b8a-9b51-6f0f4f3e2a77")

PAYMENTS_HEADER = ["id", "название", "категория", "сумма", "валюта", "дата платежа", "повтор",
                   "напоминать за дней", "заметка", "статус"]
EXPENSES_HEADER = ["id", "дата", "название", "категория", "сумма", "валюта", "тип"]

CATEGORY_CODES = {
    "Подписки": "sub",
    "Серверы и хостинг": "server",
    "Домены и сайты": "domain",
    "Связь и интернет": "telecom",
    "Услуги": "service",
    "Жильё и ЖКХ": "home",
    "Другое": "other",
}
REPEATS = {"разово": None, "каждую неделю": "week", "каждый месяц": "month", "каждый год": "year"}
CURRENCIES = {"RUB", "USD", "EUR"}
MAX_AMOUNT = 100_000_000_00


class ImportError_(ValueError):
    """Файл — не выгрузка платёжного бота."""


@dataclass
class Payment:
    source_id: str
    title: str
    note: str
    amount: int
    currency: str
    category: str
    deadline: datetime
    freq: Optional[str]
    remind_days: list[int]


@dataclass
class Expense:
    source_id: str
    title: str
    amount: int
    currency: str
    category: str
    spent_at: datetime


@dataclass
class Parsed:
    payments: list[Payment] = field(default_factory=list)
    expenses: list[Expense] = field(default_factory=list)
    skipped: int = 0
    problems: list[str] = field(default_factory=list)


def _cell(value: str) -> str:
    # Бот ставил апостроф перед = + - @, чтобы Excel не принял ячейку за формулу.
    if len(value) > 1 and value[0] == "'" and value[1] in "=+-@\t\r":
        return value[1:]
    return value


def _rows(text: str, header: list[str], name: str) -> list[list[str]]:
    reader = csv.reader(io.StringIO(text.lstrip("\ufeff")), delimiter=";")
    try:
        first = next(reader)
    except StopIteration:
        raise ImportError_(f"{name}: файл пустой") from None
    if [c.strip() for c in first] != header:
        raise ImportError_(f"{name}: это не выгрузка платёжного бота (другие столбцы)")
    rows = [[_cell(c) for c in row] for row in reader if any(c.strip() for c in row)]
    if len(rows) > MAX_ROWS:
        raise ImportError_(f"{name}: больше {MAX_ROWS} строк")
    return rows


def _amount(text: str) -> int:
    try:
        value = Decimal(text.replace("\u00a0", "").replace(" ", "").replace(",", "."))
    except InvalidOperation:
        raise ValueError(f"сумма «{text}»") from None
    cents = int((value * 100).to_integral_value())
    if not 0 < cents <= MAX_AMOUNT:
        raise ValueError(f"сумма «{text}»")
    return cents


def _currency(text: str) -> str:
    value = text.strip().upper()
    if value not in CURRENCIES:
        raise ValueError(f"валюта «{text}»")
    return value


def _title(text: str) -> str:
    value = " ".join(text.split())[:500]
    if not value:
        raise ValueError("пустое название")
    return value


def parse(payments_csv: str, expenses_csv: str) -> Parsed:
    out = Parsed()
    for number, row in enumerate(_rows(payments_csv, PAYMENTS_HEADER, "Платежи"), start=2):
        try:
            source, name, category, amount, currency, due, repeat, remind, note, state = (row + [""] * 10)[:10]
            if state.strip() != "активен":
                out.skipped += 1
                continue
            if repeat.strip() not in REPEATS:
                raise ValueError(f"повтор «{repeat}»")
            days = sorted({int(d) for d in remind.replace(" ", "").split(",") if d.isdigit() and int(d) <= 90},
                          reverse=True)
            out.payments.append(Payment(
                source_id=source.strip(), title=_title(name), note=note.strip()[:100_000],
                amount=_amount(amount), currency=_currency(currency),
                category=CATEGORY_CODES.get(category.strip(), "other"),
                deadline=datetime.combine(date.fromisoformat(due.strip()), REMIND_AT, tzinfo=ZONE),
                freq=REPEATS[repeat.strip()], remind_days=days,
            ))
        except ValueError as exc:
            out.problems.append(f"Платежи, строка {number}: {exc}")
    for number, row in enumerate(_rows(expenses_csv, EXPENSES_HEADER, "Траты"), start=2):
        try:
            source, spent, name, category, amount, currency, _kind = (row + [""] * 7)[:7]
            out.expenses.append(Expense(
                source_id=source.strip(), title=_title(name), amount=_amount(amount), currency=_currency(currency),
                category=CATEGORY_CODES.get(category.strip(), "other"),
                spent_at=datetime.combine(date.fromisoformat(spent.strip()), SPENT_AT, tzinfo=ZONE),
            ))
        except ValueError as exc:
            out.problems.append(f"Траты, строка {number}: {exc}")
    return out


def item_id(user_id: uuid.UUID, kind: str, source_id: str) -> uuid.UUID:
    """Один и тот же платёж бота у одного пользователя — всегда один и тот же id записи."""
    return uuid.uuid5(NAMESPACE, f"{user_id}:{kind}:{source_id}")
