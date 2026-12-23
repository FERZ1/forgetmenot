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


# ------------------------------------------------------------------ этап 5

D1 = datetime(2026, 12, 21, 6, 0, tzinfo=UTC)  # понедельник, 09:00 по Москве
D2 = D1 + timedelta(days=7)
MONDAYS = {"freq": "week", "every": 1, "days": [1], "anchor": D1}


def done(at: datetime, when: datetime | None = None) -> dict:
    return {"at": at, "done": True, "when": when or at}


def missed(at: datetime, when: datetime | None = None) -> dict:
    return {"at": at, "done": False, "when": when or at + timedelta(days=6)}


class RepeatMergeTests(unittest.TestCase):
    """Повтор сливается по общему правилу, история — сама."""

    def test_old_app_without_repeat_keeps_rule_and_history(self):
        theirs = item(deadline_at=D1, repeat=MONDAYS, history=[done(D1 - timedelta(days=7))])
        result = merge(item(deadline_at=D1), item(deadline_at=D1, title="Проверить бэкапы"), theirs)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["repeat"]["freq"], "week")
        self.assertEqual(len(result.merged["history"]), 1)

    def test_rule_set_on_one_device_is_taken(self):
        base = item(deadline_at=D1, repeat={}, history=[])
        result = merge(base, item(deadline_at=D1, repeat=MONDAYS, history=[]), base)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["repeat"]["days"], [1])

    def test_rule_changed_differently_is_a_conflict(self):
        base = item(deadline_at=D1, repeat=MONDAYS, history=[])
        daily = {"freq": "day", "every": 1, "days": [], "anchor": D1}
        twice = {**MONDAYS, "every": 2}
        result = merge(base, item(deadline_at=D1, repeat=daily, history=[]),
                       item(deadline_at=D1, repeat=twice, history=[]))
        self.assertIn("repeat", result.conflicts)

    def test_week_without_days_is_the_same_as_anchor_day(self):
        self.assertTrue(same(
            item(deadline_at=D1, repeat={**MONDAYS, "days": []}),
            item(deadline_at=D1, repeat=MONDAYS),
        ))

    def test_note_does_not_repeat(self):
        self.assertEqual(normalize(item(deadline_at=None, repeat=MONDAYS))["repeat"], {})

    def test_same_occurrence_advanced_on_two_devices_merges(self):
        # Телефон без связи посчитал понедельник пропущенным, а на ПК его
        # успели закрыть. Оба сдвинули срок одинаково — спорить не о чем,
        # а в истории остаётся «сделано».
        base = item(deadline_at=D1, repeat=MONDAYS, history=[], checklist=[entry("a", "Бэкап базы", done=True)])
        phone = item(deadline_at=D2, repeat=MONDAYS, history=[missed(D1)], checklist=[entry("a", "Бэкап базы")])
        pc = item(deadline_at=D2, repeat=MONDAYS, history=[done(D1)], checklist=[entry("a", "Бэкап базы")])
        result = merge(base, phone, pc)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["deadline_at"], D2)
        self.assertEqual([(h["at"], h["done"]) for h in result.merged["history"]], [(D1, True)])
        self.assertFalse(result.merged["checklist"][0]["done"])

    def test_undo_removes_the_entry_if_server_did_not_touch_it(self):
        base = item(deadline_at=D2, repeat=MONDAYS, history=[done(D1)])
        mine = item(deadline_at=D1, repeat=MONDAYS, history=[])
        result = merge(base, mine, base)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["history"], [])
        self.assertEqual(result.merged["deadline_at"], D1)

    def test_history_keeps_only_latest_entries(self):
        many = [done(D1 + timedelta(days=7 * i)) for i in range(40)]
        cut = normalize(item(deadline_at=D1, history=many))["history"]
        self.assertEqual(len(cut), 30)
        self.assertEqual(cut[0]["at"], D1 + timedelta(days=7 * 10))
        self.assertEqual(cut[-1]["at"], D1 + timedelta(days=7 * 39))

    def test_history_takes_part_in_same(self):
        self.assertFalse(same(item(history=[done(D1)]), item(history=[])))
        self.assertTrue(same(item(), item(history=[], repeat={})))


VPS = {"amount": 59000, "currency": "RUB", "category": "server", "of": None}


class MoneyMergeTests(unittest.TestCase):
    """Сумма и способ напоминания (этап 6) сливаются по общему правилу."""

    def test_old_app_without_money_keeps_it(self):
        theirs = item(money=VPS, alert="quiet")
        result = merge(item(), item(title="VPS Timeweb"), theirs)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["money"]["amount"], 59000)
        self.assertEqual(result.merged["alert"], "quiet")

    def test_amount_set_on_one_device_is_taken(self):
        base = item(money={}, alert="ring")
        result = merge(base, item(money=VPS, alert="quiet"), base)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["money"]["category"], "server")
        self.assertEqual(result.merged["alert"], "quiet")

    def test_amount_changed_differently_is_a_conflict(self):
        base = item(money=VPS)
        result = merge(base, item(money={**VPS, "amount": 64000}), item(money={**VPS, "amount": 61000}))
        self.assertIn("money", result.conflicts)

    def test_amount_removed_on_one_device_is_removed(self):
        base = item(money=VPS)
        result = merge(base, item(money={}), base)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["money"], {})

    def test_money_and_alert_take_part_in_same(self):
        self.assertFalse(same(item(money=VPS), item(money={})))
        self.assertFalse(same(item(alert="quiet"), item(alert="ring")))
        # Без поля — «звонком» и «без суммы», как было до этапа 6.
        self.assertTrue(same(item(), item(money={}, alert="ring")))

    def test_expense_link_is_kept(self):
        paid = {**VPS, "of": "1b1e1c6a-2f33-4a0c-9d5f-9f43d1a0a111"}
        self.assertEqual(normalize(item(money=paid))["money"]["of"], paid["of"])


class PinnedMergeTests(unittest.TestCase):
    """Закрепление (0.10.0): поле записи, общее для всех устройств, без конфликтов."""

    def test_pinned_on_one_device_stays_pinned(self):
        base = item(pinned=False)
        result = merge(base, item(pinned=True), item(pinned=False, title="Новое название"))
        self.assertTrue(result.ok)
        self.assertTrue(result.merged["pinned"])
        self.assertEqual(result.merged["title"], "Новое название")

    def test_unpinned_on_one_device_while_other_edits(self):
        base = item(pinned=True)
        result = merge(base, item(pinned=False), item(pinned=True, priority="high"))
        self.assertTrue(result.ok)
        self.assertFalse(result.merged["pinned"])

    def test_device_did_not_touch_pin_keeps_server_value(self):
        base = item(pinned=False)
        result = merge(base, item(pinned=False, body="правка"), item(pinned=True))
        self.assertTrue(result.ok)
        self.assertTrue(result.merged["pinned"])

    def test_without_base_pinned_wins_and_is_no_conflict(self):
        result = merge(None, item(pinned=False), item(pinned=True))
        self.assertNotIn("pinned", result.conflicts)
        self.assertTrue(result.merged["pinned"])

    def test_old_app_without_field_keeps_server_value(self):
        # Приложение до 0.10.0 поля не присылает — закрепление остаётся каким было.
        base = item()
        result = merge(base, item(title="Правка со старого телефона"), item(pinned=True))
        self.assertTrue(result.ok)
        self.assertTrue(result.merged["pinned"])

    def test_pinned_takes_part_in_same(self):
        self.assertFalse(same(item(pinned=True), item(pinned=False)))
        # Без поля — не закреплена, как было до 0.10.0.
        self.assertTrue(same(item(), item(pinned=False)))
        self.assertTrue(normalize(item(pinned=1))["pinned"] is True)


if __name__ == "__main__":
    unittest.main()
