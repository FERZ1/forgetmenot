"""Тексты бота — без базы и сети.

Запуск из каталога server:  python3 -m unittest tests.test_telegram_texts -v
"""

from __future__ import annotations

import unittest
from datetime import date, datetime, timezone
from zoneinfo import ZoneInfo

from fmn.telegram import texts

MSK = ZoneInfo("Europe/Moscow")
NOW = datetime(2026, 12, 21, 7, 0, tzinfo=timezone.utc)  # понедельник, 10:00 по Москве


class TextsTests(unittest.TestCase):
    def test_money_like_in_the_payments_bot(self):
        self.assertEqual(texts.money(59000), "590\u00a0₽")
        self.assertEqual(texts.money(129050), "1\u00a0290,50\u00a0₽")
        self.assertEqual(texts.money(599, "USD"), "5,99\u00a0$")
        self.assertEqual(texts.totals({"RUB": 59000, "EUR": 1000}), "10\u00a0€ + 590\u00a0₽")

    def test_plural(self):
        self.assertEqual([texts.plural(n, texts.DAYS) for n in (1, 2, 5, 11, 21, 22, 25)],
                         ["день", "дня", "дней", "дней", "день", "дня", "дней"])

    def test_lead_labels(self):
        self.assertEqual(texts.lead_label(15), "через 15 минут")
        self.assertEqual(texts.lead_label(60), "через час")
        self.assertEqual(texts.lead_label(1440), "завтра")
        self.assertEqual(texts.lead_label(3 * 1440), "через 3 дня")

    def test_relative_days(self):
        today = date(2026, 12, 21)
        self.assertEqual(texts.relative_day(today, today), "сегодня")
        self.assertEqual(texts.relative_day(date(2026, 12, 24), today), "через 3 дня")
        self.assertEqual(texts.relative_day(date(2026, 12, 19), today), "просрочено на 2 дня")

    def test_repeat_labels(self):
        self.assertEqual(texts.repeat_label(None), "разово")
        self.assertEqual(texts.repeat_label({"freq": "month", "every": 1}), "каждый месяц")
        self.assertEqual(texts.repeat_label({"freq": "month", "every": 3}), "раз в 3 месяца")

    def test_user_text_is_escaped(self):
        text = texts.task_reminder("<a href='x'>жми</a>", NOW, 15, "normal", MSK, NOW)
        self.assertIn("&lt;a href='x'&gt;жми&lt;/a&gt;", text)
        self.assertNotIn("<a ", text)

    def test_stamp_is_added_and_removed(self):
        stamped = texts.stamped("Платёж\n💰 590 ₽", "Оплачено", NOW, MSK)
        self.assertEqual(stamped, "Платёж\n💰 590 ₽\n\n✅ Оплачено · 10:00")
        self.assertEqual(texts.unstamped(stamped), "Платёж\n💰 590 ₽")
        self.assertEqual(texts.stamped(stamped, "Оплачено", NOW, MSK), stamped)

    def test_empty_day_summary_uses_the_product_phrase(self):
        text = texts.summary(date(2026, 12, 21), [], [], [], [], MSK)
        self.assertIn("Сегодня задач нет, пора начать готовиться к будущим задачам.", text)
        self.assertIn("понедельник, 21 декабря", text)


if __name__ == "__main__":
    unittest.main()
