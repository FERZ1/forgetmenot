"""Проверки чистой логики: срочность, напоминания, пароли и токены.

Только стандартная библиотека — эти тесты должны запускаться где угодно,
включая машину, где ещё ничего не установлено.

Запуск из каталога server:  python3 -m unittest discover -s tests -v
"""

from __future__ import annotations

import unittest
from datetime import datetime, time, timedelta, timezone

from fmn import reminders, security, urgency
from fmn.urgency import BURNING, CALM, NONE, OVERDUE, PRESSING, SOON

UTC = timezone.utc
NOW = datetime(2026, 9, 8, 12, 0, tzinfo=UTC)


def minutes(n: int) -> timedelta:
    return timedelta(minutes=n)


def hours(n: float) -> timedelta:
    return timedelta(hours=n)


def days(n: float) -> timedelta:
    return timedelta(days=n)


class UrgencyTests(unittest.TestCase):
    def test_note_without_deadline_has_no_urgency(self):
        self.assertEqual(urgency.urgency(NOW - days(1), None, NOW), NONE)

    def test_past_deadline_is_overdue(self):
        self.assertEqual(
            urgency.urgency(NOW - days(3), NOW - minutes(1), NOW), OVERDUE
        )

    def test_exactly_at_deadline_is_overdue(self):
        self.assertEqual(urgency.urgency(NOW - days(3), NOW, NOW), OVERDUE)

    def test_long_task_starts_calm(self):
        created = NOW
        deadline = NOW + days(21)
        self.assertEqual(urgency.urgency(created, deadline, NOW + days(1)), CALM)

    def test_long_task_warms_up_across_the_scale(self):
        created = NOW
        deadline = NOW + days(20)
        at = lambda frac: created + days(20 * frac)  # noqa: E731
        self.assertEqual(urgency.urgency(created, deadline, at(0.30)), CALM)
        self.assertEqual(urgency.urgency(created, deadline, at(0.60)), SOON)
        self.assertEqual(urgency.urgency(created, deadline, at(0.80)), PRESSING)
        self.assertEqual(urgency.urgency(created, deadline, at(0.95)), BURNING)

    def test_percent_boundary_is_inclusive_upwards(self):
        created = NOW
        deadline = NOW + hours(100)
        # Ровно 50 % — уже не «спокойно», а следующая ступень.
        self.assertEqual(urgency.urgency(created, deadline, created + hours(50)), SOON)

    def test_freshly_created_short_task_is_not_calm(self):
        """Главная дыра чистого процента: 0 % пройдено, а до срока 20 минут."""
        created = NOW
        deadline = NOW + minutes(20)
        self.assertEqual(urgency.by_percent(created, deadline, NOW), CALM)
        self.assertEqual(urgency.urgency(created, deadline, NOW), BURNING)

    def test_absolute_scale_rescues_long_task_created_late(self):
        created = NOW
        deadline = NOW + hours(3)
        self.assertEqual(urgency.urgency(created, deadline, NOW), PRESSING)

    def test_absolute_scale_gives_soon_within_a_day(self):
        created = NOW
        deadline = NOW + hours(20)
        self.assertEqual(urgency.urgency(created, deadline, NOW), SOON)

    def test_percent_wins_when_it_is_more_urgent(self):
        created = NOW - days(29)
        deadline = NOW + hours(20)  # осталось 20 ч из 30 дней
        self.assertEqual(urgency.by_remaining(deadline, NOW), SOON)
        self.assertEqual(urgency.urgency(created, deadline, NOW), BURNING)

    def test_deadline_before_creation_is_burning(self):
        self.assertEqual(
            urgency.urgency(NOW, NOW - hours(1), NOW - hours(2)), BURNING
        )

    def test_zero_length_span_does_not_divide_by_zero(self):
        self.assertEqual(urgency.by_percent(NOW, NOW, NOW - minutes(1)), BURNING)


class ReminderScheduleTests(unittest.TestCase):
    def test_note_without_deadline_has_no_reminders(self):
        self.assertEqual(reminders.schedule(None, now=NOW), [])

    def test_default_escalation_has_three_points(self):
        deadline = NOW + hours(5)
        fires = reminders.schedule(deadline, now=NOW)
        self.assertEqual([f.offset_min for f in fires], [60, 15, 0])
        self.assertEqual(fires[0].at, deadline - minutes(60))
        self.assertEqual(fires[-1].at, deadline)

    def test_fires_are_sorted_by_time(self):
        deadline = NOW + hours(30)
        fires = reminders.schedule(deadline, [0, 1440, 15, 60], now=NOW)
        self.assertEqual([f.at for f in fires], sorted(f.at for f in fires))

    def test_past_offsets_are_dropped(self):
        """Открыл приложение за 10 минут до срока — не должно отзвонить за час."""
        deadline = NOW + minutes(10)
        fires = reminders.schedule(deadline, now=NOW)
        self.assertEqual([f.offset_min for f in fires], [0])

    def test_all_offsets_past_means_silence(self):
        deadline = NOW - minutes(1)
        self.assertEqual(reminders.schedule(deadline, now=NOW), [])

    def test_duplicate_and_negative_offsets_are_cleaned(self):
        deadline = NOW + hours(4)
        fires = reminders.schedule(deadline, [60, 60, 15, -5], now=NOW)
        self.assertEqual([f.offset_min for f in fires], [60, 15])

    def test_quiet_hours_mute_a_normal_task(self):
        # Срок в 03:00 UTC = 06:00 по Москве, внутри окна 23:00–08:00.
        deadline = datetime(2026, 9, 9, 3, 0, tzinfo=UTC)
        fires = reminders.schedule(deadline, [0], now=NOW)
        self.assertTrue(fires[0].silent)

    def test_critical_priority_rings_through_quiet_hours(self):
        deadline = datetime(2026, 9, 9, 3, 0, tzinfo=UTC)
        fires = reminders.schedule(deadline, [0], now=NOW, priority="critical")
        self.assertFalse(fires[0].silent)

    def test_daytime_reminder_is_not_muted(self):
        # 12:00 UTC = 15:00 по Москве.
        deadline = datetime(2026, 9, 9, 12, 0, tzinfo=UTC)
        fires = reminders.schedule(deadline, [0], now=NOW)
        self.assertFalse(fires[0].silent)

    def test_disabled_quiet_hours_never_mute(self):
        deadline = datetime(2026, 9, 9, 3, 0, tzinfo=UTC)
        fires = reminders.schedule(deadline, [0], now=NOW, quiet_enabled=False)
        self.assertFalse(fires[0].silent)

    def test_escalation_can_straddle_the_quiet_boundary(self):
        """Срок в 08:30 по Москве: за час — ещё тихо, в срок — уже нет."""
        deadline = datetime(2026, 9, 9, 5, 30, tzinfo=UTC)  # 08:30 МСК
        fires = reminders.schedule(deadline, [60, 0], now=NOW)
        by_offset = {f.offset_min: f.silent for f in fires}
        self.assertTrue(by_offset[60])
        self.assertFalse(by_offset[0])


class QuietHoursTests(unittest.TestCase):
    NIGHT = (time(23, 0), time(8, 0))

    def test_window_across_midnight(self):
        for moment in (time(23, 0), time(23, 30), time(0, 0), time(7, 59)):
            self.assertTrue(reminders.in_quiet_hours(moment, *self.NIGHT), moment)
        for moment in (time(8, 0), time(12, 0), time(22, 59)):
            self.assertFalse(reminders.in_quiet_hours(moment, *self.NIGHT), moment)

    def test_ordinary_daytime_window(self):
        window = (time(13, 0), time(14, 0))
        self.assertTrue(reminders.in_quiet_hours(time(13, 30), *window))
        self.assertFalse(reminders.in_quiet_hours(time(14, 0), *window))
        self.assertFalse(reminders.in_quiet_hours(time(12, 59), *window))

    def test_empty_window_is_never_quiet(self):
        self.assertFalse(reminders.in_quiet_hours(time(3, 0), time(9, 0), time(9, 0)))


class SnoozeTests(unittest.TestCase):
    def test_known_intervals(self):
        for m in reminders.SNOOZE_CHOICES:
            self.assertEqual(reminders.snooze_until(NOW, m), NOW + minutes(m))

    def test_unknown_interval_is_rejected(self):
        with self.assertRaises(ValueError):
            reminders.snooze_until(NOW, 7)


class PasswordTests(unittest.TestCase):
    def test_hash_and_verify(self):
        stored = security.hash_password("правильный-пароль")
        self.assertTrue(security.verify_password("правильный-пароль", stored))

    def test_wrong_password_fails(self):
        stored = security.hash_password("правильный-пароль")
        self.assertFalse(security.verify_password("Правильный-пароль", stored))
        self.assertFalse(security.verify_password("", stored))

    def test_short_password_rejected(self):
        with self.assertRaises(security.WeakPassword):
            security.hash_password("1234567")

    def test_same_password_gives_different_hashes(self):
        a = security.hash_password("одинаковый-пароль")
        b = security.hash_password("одинаковый-пароль")
        self.assertNotEqual(a, b)
        self.assertTrue(security.verify_password("одинаковый-пароль", a))
        self.assertTrue(security.verify_password("одинаковый-пароль", b))

    def test_stored_format_is_self_describing(self):
        stored = security.hash_password("пароль-подлиннее")
        self.assertTrue(stored.startswith("scrypt$16384$8$1$"))
        self.assertEqual(len(stored.split("$")), 6)

    def test_broken_stored_value_never_raises(self):
        for junk in ("", "$$$$$", "bcrypt$1$2$3$4$5", "scrypt$x$8$1$aa$bb", "scrypt$16384$8$1$!!$??"):
            self.assertFalse(security.verify_password("что угодно", junk), junk)

    def test_unicode_password_survives_roundtrip(self):
        secret = "пароль с пробелами и эмодзи 🌸"
        self.assertTrue(
            security.verify_password(secret, security.hash_password(secret))
        )


class TokenTests(unittest.TestCase):
    def test_token_and_hash_agree(self):
        token, digest = security.new_device_token()
        self.assertEqual(security.hash_token(token), digest)

    def test_tokens_are_unique(self):
        seen = {security.new_device_token()[0] for _ in range(200)}
        self.assertEqual(len(seen), 200)

    def test_hash_hides_the_token(self):
        token, digest = security.new_device_token()
        self.assertNotIn(token, digest)
        self.assertEqual(len(digest), 64)

    def test_feed_token_is_long_enough(self):
        self.assertGreaterEqual(len(security.new_feed_token()), 40)


if __name__ == "__main__":
    unittest.main(verbosity=2)
