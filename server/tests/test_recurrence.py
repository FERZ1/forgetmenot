"""Повторы по расписанию: общие примеры и сверка с перебором.

Запуск из каталога server:  python3 -m unittest tests.test_recurrence -v

Примеры (tools/recurrence/vectors.json) общие с приложениями: по ним же
проверяются реализации Windows и Android, поэтому все три считают одинаково.
"""

from __future__ import annotations

import calendar
import importlib.util
import json
import random
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path

from fmn.recurrence import MAX_EVERY, Rule, after_done, catch_up, next_after, occurrences

ROOT = Path(__file__).resolve().parents[2]
VECTORS = json.loads((ROOT / "tools" / "recurrence" / "vectors.json").read_text(encoding="utf-8"))
UTC = timezone.utc


def _brute():
    spec = importlib.util.spec_from_file_location("make_vectors", ROOT / "tools" / "recurrence" / "make_vectors.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def parse(value):
    return None if value is None else datetime.fromisoformat(value.replace("Z", "+00:00"))


class VectorTests(unittest.TestCase):
    def test_next(self):
        for case in VECTORS["next"]:
            with self.subTest(case["name"]):
                got = next_after(Rule.parse(case["rule"]), parse(case["after"]))
                self.assertEqual(got, parse(case["expected"]))

    def test_catch_up(self):
        for case in VECTORS["catch_up"]:
            with self.subTest(case["name"]):
                got = catch_up(Rule.parse(case["rule"]), parse(case["deadline"]), case["reminders"],
                               parse(case["now"]))
                self.assertEqual(got, parse(case["expected"]))

    def test_after_done(self):
        for case in VECTORS["after_done"]:
            with self.subTest(case["name"]):
                got = after_done(Rule.parse(case["rule"]), parse(case["deadline"]), parse(case["now"]))
                self.assertEqual(got, parse(case["expected"]))


class BruteForceTests(unittest.TestCase):
    """Тысяча случайных правил и моментов: быстрый расчёт против перебора по дням."""

    def test_random_rules_agree_with_day_by_day_search(self):
        brute = _brute()
        rnd = random.Random(20261219)
        start = datetime(2026, 1, 1, tzinfo=UTC)
        for _ in range(1000):
            freq = rnd.choice(["day", "week", "month", "year"])
            every = rnd.choice([1, 1, 1, 2, 3, 5, MAX_EVERY]) if freq != "year" else rnd.choice([1, 2, 4])
            days = sorted(rnd.sample(range(1, 8), rnd.randint(0, 4))) if freq == "week" else []
            anchor = start + timedelta(days=rnd.randint(0, 900), minutes=rnd.randint(0, 24 * 60 - 1))
            if freq in ("month", "year") and rnd.random() < 0.3:
                # Конец месяца — там, где короткие месяцы срезают число.
                last = calendar.monthrange(anchor.year, anchor.month)[1]
                anchor = anchor.replace(day=rnd.choice(range(last - 2, last + 1)))
            raw = {"freq": freq, "every": every, "days": days,
                   "anchor": anchor.strftime("%Y-%m-%dT%H:%M:%SZ")}
            after = anchor + timedelta(minutes=rnd.randint(-3 * 24 * 60, 800 * 24 * 60))
            with self.subTest(rule=raw, after=after):
                self.assertEqual(next_after(Rule.parse(raw), after), brute.brute_next(raw, after))

    def test_occurrences_follow_one_another(self):
        rule = Rule.parse({"freq": "week", "every": 1, "days": [1, 3], "anchor": "2026-12-21T06:00:00Z"})
        got = occurrences(rule, datetime(2026, 12, 21, 6, tzinfo=UTC), datetime(2027, 1, 4, 6, tzinfo=UTC))
        self.assertEqual(
            [m.strftime("%d.%m") for m in got], ["23.12", "28.12", "30.12", "04.01"]
        )


class RuleTests(unittest.TestCase):
    def test_week_without_days_takes_anchor_weekday(self):
        rule = Rule.parse({"freq": "week", "every": 1, "days": [], "anchor": "2026-12-24T15:30:00Z"})
        self.assertEqual(rule.days, (4,))

    def test_days_are_ignored_outside_week(self):
        rule = Rule.parse({"freq": "day", "every": 2, "days": [1, 2], "anchor": "2026-12-24T15:30:00Z"})
        self.assertEqual(rule.days, ())

    def test_nonsense_is_rejected(self):
        for raw in (
            {"freq": "hour", "every": 1, "days": [], "anchor": "2026-12-24T15:30:00Z"},
            {"freq": "day", "every": 0, "days": [], "anchor": "2026-12-24T15:30:00Z"},
            {"freq": "week", "every": 1, "days": [8], "anchor": "2026-12-24T15:30:00Z"},
        ):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                Rule.parse(raw)


if __name__ == "__main__":
    unittest.main()
