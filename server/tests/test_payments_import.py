"""Разбор выгрузки платёжного бота — без базы и сети.

Файлы собираются так же, как их пишет сам бот (bot.py, export_files): «;»,
UTF-8 с BOM, суммы с запятой, апостроф перед = + - @.

Запуск из каталога server:  python3 -m unittest tests.test_payments_import -v
"""

from __future__ import annotations

import csv
import io
import unittest
import uuid
from datetime import datetime
from zoneinfo import ZoneInfo

from fmn import payments_import as pi

MSK = ZoneInfo("Europe/Moscow")


def bot_csv(header: list[str], rows: list[list]) -> str:
    def cell(v):
        v = "" if v is None else str(v)
        return "'" + v if v[:1] in ("=", "+", "-", "@", "\t", "\r") else v

    buf = io.StringIO()
    w = csv.writer(buf, delimiter=";")
    w.writerow(header)
    w.writerows([[cell(v) for v in r] for r in rows])
    return "\ufeff" + buf.getvalue()


PAYMENTS = bot_csv(pi.PAYMENTS_HEADER, [
    [1, "VPS Timeweb", "Серверы и хостинг", "590,00", "RUB", "2026-12-24", "каждый месяц", "3,1,0", "", "активен"],
    [2, "=HYPERLINK(1)", "Подписки", "5,99", "USD", "2027-01-05", "каждый год", "7,1", "чек; в почте", "активен"],
    [3, "Старый хостинг", "Серверы и хостинг", "300,00", "RUB", "2026-10-01", "разово", "0", "", "закрыт/удалён"],
    [4, "Сломанная", "Другое", "много", "RUB", "2026-12-30", "разово", "0", "", "активен"],
])
EXPENSES = bot_csv(pi.EXPENSES_HEADER, [
    [10, "2026-12-01", "VPS Timeweb", "Серверы и хостинг", "590,00", "RUB", "платёж"],
    [11, "2026-12-03", "Такси", "Другое", "450,50", "RUB", "трата"],
])


class ParseTests(unittest.TestCase):
    def test_payments_and_expenses(self):
        parsed = pi.parse(PAYMENTS, EXPENSES)
        self.assertEqual([p.title for p in parsed.payments], ["VPS Timeweb", "=HYPERLINK(1)"])
        vps, sub = parsed.payments
        self.assertEqual((vps.amount, vps.currency, vps.category, vps.freq, vps.remind_days),
                         (59000, "RUB", "server", "month", [3, 1, 0]))
        self.assertEqual(vps.deadline, datetime(2026, 12, 24, 10, 0, tzinfo=MSK))
        self.assertEqual((sub.amount, sub.currency, sub.category, sub.freq, sub.note),
                         (599, "USD", "sub", "year", "чек; в почте"))
        self.assertEqual(parsed.skipped, 1)
        self.assertEqual(len(parsed.problems), 1)
        self.assertIn("строка 5", parsed.problems[0])
        self.assertEqual([(e.title, e.amount) for e in parsed.expenses], [("VPS Timeweb", 59000), ("Такси", 45050)])

    def test_wrong_file_is_refused(self):
        with self.assertRaises(pi.ImportError_):
            pi.parse(EXPENSES, EXPENSES)
        with self.assertRaises(pi.ImportError_):
            pi.parse("", EXPENSES)

    def test_ids_are_stable_per_user(self):
        user = uuid.uuid4()
        self.assertEqual(pi.item_id(user, "payment", "1"), pi.item_id(user, "payment", "1"))
        self.assertNotEqual(pi.item_id(user, "payment", "1"), pi.item_id(user, "expense", "1"))
        self.assertNotEqual(pi.item_id(user, "payment", "1"), pi.item_id(uuid.uuid4(), "payment", "1"))


if __name__ == "__main__":
    unittest.main()
