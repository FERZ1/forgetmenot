"""Слияние правок с разных устройств — без базы и сети.

Запуск из каталога server:  python3 -m unittest tests.test_sync_merge -v
"""

from __future__ import annotations

import unittest
from datetime import datetime, timedelta, timezone

from fmn.sync import merge, normalize, same

UTC = timezone.utc
T0 = datetime(2026, 12, 18, 9, 0, tzinfo=UTC)


def item(**changes):
    base = {
        "title": "Собрать ПК Иванову",
        "body": "",
        "deadline_at": T0 + timedelta(hours=5),
        "status": "planned",
        "priority": "normal",
        "reminders": [60, 15, 0],
        "created_at": T0,
        "completed_at": None,
        "deleted_at": None,
    }
    base.update(changes)
    return base


class MergeTests(unittest.TestCase):
    def test_nobody_changed_anything(self):
        base = item()
        result = merge(base, item(), item())
        self.assertTrue(result.ok)
        self.assertTrue(same(result.merged, base))

    def test_only_device_changed_takes_device_value(self):
        result = merge(item(), item(title="Собрать ПК Петрову"), item())
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["title"], "Собрать ПК Петрову")

    def test_only_server_changed_keeps_server_value(self):
        result = merge(item(), item(), item(priority="high"))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["priority"], "high")

    def test_different_fields_merge_without_conflict(self):
        """На телефоне поменяли срок, на ПК — текст: сливается само."""
        new_deadline = T0 + timedelta(days=1)
        result = merge(item(), item(deadline_at=new_deadline), item(body="проверить БП"))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["deadline_at"], new_deadline)
        self.assertEqual(result.merged["body"], "проверить БП")

    def test_same_change_on_both_sides_is_not_a_conflict(self):
        result = merge(item(), item(title="Новое"), item(title="Новое"))
        self.assertTrue(result.ok)

    def test_same_field_changed_differently_is_a_conflict(self):
        result = merge(item(), item(title="Вариант телефона"), item(title="Вариант ПК"))
        self.assertEqual(result.conflicts, ["title"])

    def test_done_wins_over_anything(self):
        done_at = T0 + timedelta(hours=1)
        result = merge(item(), item(status="done", completed_at=done_at), item(status="cancelled"))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["status"], "done")
        self.assertEqual(result.merged["completed_at"], done_at)

        result = merge(item(), item(status="active"), item(status="done", completed_at=done_at))
        self.assertEqual(result.merged["status"], "done")

    def test_cancel_beats_automatic_activation(self):
        """Ночью сервер перевёл задачу «в работу», а на телефоне без связи её отменили."""
        result = merge(item(), item(status="cancelled"), item(status="active"))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["status"], "cancelled")

    def test_done_on_one_side_and_text_on_the_other_both_survive(self):
        result = merge(item(), item(status="done", completed_at=T0), item(title="Уточнили"))
        self.assertTrue(result.ok)
        self.assertEqual((result.merged["status"], result.merged["title"]), ("done", "Уточнили"))

    def test_removing_deadline_drops_reminders_without_argument(self):
        """Срок сняли на телефоне, напоминания поменяли на ПК — спорить не о чем."""
        result = merge(item(), item(deadline_at=None, reminders=[]), item(reminders=[30]))
        self.assertTrue(result.ok)
        self.assertIsNone(result.merged["deadline_at"])
        self.assertEqual(result.merged["reminders"], [])

    def test_trash_and_edit_merge(self):
        result = merge(item(), item(deleted_at=T0), item(title="Уточнили"))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["deleted_at"], T0)

    def test_without_base_any_difference_is_a_conflict(self):
        self.assertEqual(merge(None, item(title="а"), item(title="б")).conflicts, ["title"])
        self.assertTrue(merge(None, item(), item()).ok)

    def test_millisecond_rounding_is_not_a_change(self):
        """Телефон хранит миллисекунды, база — микросекунды: это одно и то же время."""
        precise = T0 + timedelta(microseconds=123456)
        rounded = T0 + timedelta(microseconds=123000)
        result = merge(item(deleted_at=precise), item(deleted_at=rounded), item(deleted_at=precise, title="x"))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["title"], "x")

    def test_reminders_compare_as_sets(self):
        self.assertTrue(same(item(reminders=[0, 15, 60]), item(reminders=[60, 15, 0, 15])))

    def test_note_has_no_reminders_and_open_task_no_completion(self):
        n = normalize(item(deadline_at=None, reminders=[60], completed_at=T0))
        self.assertEqual(n["reminders"], [])
        self.assertIsNone(n["completed_at"])


if __name__ == "__main__":
    unittest.main()
