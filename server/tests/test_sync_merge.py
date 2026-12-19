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


# ------------------------------------------------------------------ этап 4

CAT_SHOP = "11111111-1111-1111-1111-111111111111"
CAT_WORK = "22222222-2222-2222-2222-222222222222"
CAT_VPN = "33333333-3333-3333-3333-333333333333"


def entry(entry_id: str, text: str, done: bool = False, position: int = 0) -> dict:
    return {"id": entry_id, "text": text, "done": done, "position": position}


def attachment(attachment_id: str, name: str = "схема.pdf") -> dict:
    return {"id": attachment_id, "name": name, "mime": "application/pdf", "size": 1000,
            "sha256": "a" * 64, "created_at": T0}


def texts(merged: dict) -> list[str]:
    return [e["text"] for e in merged["checklist"]]


class ContentMergeTests(unittest.TestCase):
    """Категории, теги, чек-лист и вложения сливаются сами и в конфликт не попадают."""

    def test_categories_added_on_both_devices_are_all_kept(self):
        base = item(categories=[CAT_SHOP])
        result = merge(base, item(categories=[CAT_SHOP, CAT_WORK]), item(categories=[CAT_SHOP, CAT_VPN]))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["categories"], sorted([CAT_SHOP, CAT_WORK, CAT_VPN]))

    def test_category_removed_on_device_goes_away(self):
        base = item(categories=[CAT_SHOP, CAT_WORK])
        result = merge(base, item(categories=[CAT_WORK]), item(categories=[CAT_SHOP, CAT_WORK, CAT_VPN]))
        self.assertEqual(result.merged["categories"], sorted([CAT_WORK, CAT_VPN]))

    def test_tags_are_one_regardless_of_case(self):
        base = item(tags=["ПК"])
        result = merge(base, item(tags=["пк", "клиент"]), item(tags=["ПК"]))
        self.assertEqual(sorted(t.casefold() for t in result.merged["tags"]), ["клиент", "пк"])

    def test_old_app_without_new_fields_changes_nothing_in_them(self):
        # Старое приложение не присылает полей этапа 4 вовсе (None) — правит
        # заголовок, а чек-лист и категории с другого устройства остаются.
        theirs = item(categories=[CAT_SHOP], checklist=[entry("a", "Проверить БП")], tags=["ПК"])
        result = merge(item(), item(title="Собрать ПК Петрову"), theirs)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["title"], "Собрать ПК Петрову")
        self.assertEqual(result.merged["categories"], [CAT_SHOP])
        self.assertEqual(texts(result.merged), ["Проверить БП"])
        self.assertEqual(result.merged["tags"], ["ПК"])

    def test_base_from_before_stage_4_counts_as_empty(self):
        # База сохранена старой версией приложения (полей нет), а после
        # обновления здесь добавили пункт — он не теряется.
        result = merge(item(), item(checklist=[entry("x", "Купить термопасту")]), item(checklist=[entry("a", "Проверить БП")]))
        self.assertEqual(sorted(texts(result.merged)), ["Купить термопасту", "Проверить БП"])

    def test_checklist_marks_and_texts_from_two_devices_combine(self):
        base = item(checklist=[entry("a", "Память", position=0), entry("b", "Блок питания", position=1)])
        mine = item(checklist=[entry("a", "Память", done=True, position=0), entry("b", "Блок питания", position=1)])
        theirs = item(checklist=[entry("a", "Память", position=0), entry("b", "Блок питания 750 Вт", position=1)])
        result = merge(base, mine, theirs)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["checklist"], [
            entry("a", "Память", done=True, position=0),
            entry("b", "Блок питания 750 Вт", position=1),
        ])

    def test_same_entry_rewritten_differently_keeps_both_texts(self):
        base = item(checklist=[entry("a", "Купить хлеб"), entry("b", "Позвонить", position=1)])
        mine = item(checklist=[entry("a", "Купить батон"), entry("b", "Позвонить", position=1)])
        theirs = item(checklist=[entry("a", "Купить хлеб и молоко"), entry("b", "Позвонить", position=1)])
        result = merge(base, mine, theirs)
        self.assertTrue(result.ok)
        self.assertEqual(texts(result.merged), ["Купить хлеб и молоко", "Купить батон", "Позвонить"])
        # Повторно присланная та же правка не плодит копий: id копии выводится из текста.
        again = merge(base, mine, result.merged)
        self.assertEqual(texts(again.merged), ["Купить хлеб и молоко", "Купить батон", "Позвонить"])

    def test_entry_deleted_on_one_device_and_edited_on_other_stays(self):
        base = item(checklist=[entry("a", "Проверить БП")])
        result = merge(base, item(checklist=[]), item(checklist=[entry("a", "Проверить БП", done=True)]))
        self.assertEqual(result.merged["checklist"], [entry("a", "Проверить БП", done=True)])

    def test_entry_deleted_on_device_and_untouched_on_server_goes(self):
        base = item(checklist=[entry("a", "Проверить БП"), entry("b", "Упаковать", position=1)])
        theirs = item(checklist=[entry("a", "Проверить БП"), entry("b", "Упаковать", position=1)])
        result = merge(base, item(checklist=[entry("b", "Упаковать")]), theirs)
        self.assertEqual(texts(result.merged), ["Упаковать"])

    def test_insertion_above_does_not_resurrect_a_deleted_entry(self):
        # На сервере пункт «b» удалили; здесь вставили новый пункт наверх, и место
        # «b» сдвинулось само — это не правка, «b» не возвращается.
        base = item(checklist=[entry("a", "Раз", position=0), entry("b", "Два", position=1)])
        mine = item(checklist=[entry("n", "Новый", position=0), entry("a", "Раз", position=1), entry("b", "Два", position=2)])
        theirs = item(checklist=[entry("a", "Раз", position=0)])
        result = merge(base, mine, theirs)
        self.assertEqual(texts(result.merged), ["Новый", "Раз"])

    def test_order_changed_on_device_is_kept(self):
        base = item(checklist=[entry("a", "Раз", position=0), entry("b", "Два", position=1), entry("c", "Три", position=2)])
        mine = item(checklist=[entry("c", "Три", position=0), entry("a", "Раз", position=1), entry("b", "Два", position=2)])
        result = merge(base, mine, base)
        self.assertEqual(texts(result.merged), ["Три", "Раз", "Два"])

    def test_attachments_merge_as_a_set(self):
        base = item(attachments=[attachment("f1")])
        mine = item(attachments=[attachment("f1"), attachment("f2", "фото.jpg")])
        theirs = item(attachments=[])
        result = merge(base, mine, theirs)
        # f1 удалили на другом устройстве, f2 добавили здесь.
        self.assertEqual([a["id"] for a in result.merged["attachments"]], ["f2"])

    def test_new_fields_take_part_in_same(self):
        self.assertFalse(same(item(checklist=[entry("a", "Раз")]), item(checklist=[])))
        self.assertTrue(same(item(checklist=[entry("a", "Раз", position=5)]), item(checklist=[entry("a", "Раз", position=0)])))
        self.assertTrue(same(item(), item(categories=[], tags=[], checklist=[], attachments=[])))

    def test_without_base_new_fields_are_united(self):
        result = merge(None, item(tags=["ПК"]), item(tags=["клиент"]))
        self.assertTrue(result.ok)
        self.assertEqual(sorted(result.merged["tags"]), ["ПК", "клиент"])
