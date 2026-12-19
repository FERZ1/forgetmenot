"""Общие примеры для алгоритма повторов: vectors.json.

Ответы здесь считаются перебором — день за днём от якоря, — то есть
независимо от быстрых реализаций, которые по этим примерам проверяются
(сервер, Windows, Android). Запуск из корня репозитория:

    python3 tools/recurrence/make_vectors.py

Пересобирать файл нужно только при новых примерах; ответы при этом обязаны
совпасть с прежними.
"""

from __future__ import annotations

import calendar
import json
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

ZONE = ZoneInfo("Europe/Moscow")
UTC = timezone.utc
MARGIN = timedelta(minutes=5)
HERE = Path(__file__).resolve().parent


def parse(value: str) -> datetime:
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def iso(moment: datetime | None) -> str | None:
    return None if moment is None else moment.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def member(rule: dict, day: date) -> bool:
    anchor = parse(rule["anchor"]).astimezone(ZONE)
    a_day = anchor.date()
    if day < a_day:
        return False
    every = rule["every"]
    freq = rule["freq"]
    if freq == "day":
        return (day - a_day).days % every == 0
    if freq == "week":
        days = rule["days"] or [a_day.isoweekday()]
        monday = lambda d: d - timedelta(days=d.isoweekday() - 1)  # noqa: E731
        weeks = (monday(day) - monday(a_day)).days // 7
        return day.isoweekday() in days and weeks % every == 0
    if freq == "month":
        months = (day.year - a_day.year) * 12 + day.month - a_day.month
        last = calendar.monthrange(day.year, day.month)[1]
        return months % every == 0 and day.day == min(a_day.day, last)
    years = day.year - a_day.year
    last = calendar.monthrange(day.year, a_day.month)[1]
    return years % every == 0 and day.month == a_day.month and day.day == min(a_day.day, last)


def brute_next(rule: dict, after: datetime) -> datetime:
    anchor = parse(rule["anchor"]).astimezone(ZONE)
    clock = anchor.time()
    day = max(anchor.date(), after.astimezone(ZONE).date())
    for _ in range(366 * 120):
        if member(rule, day):
            moment = datetime.combine(day, clock, tzinfo=ZONE).astimezone(UTC)
            if moment > after:
                return moment
        day += timedelta(days=1)
    raise AssertionError("нет следующего раза")


def brute_advance_at(rule: dict, deadline: datetime, reminders: list[int]) -> datetime:
    lead = timedelta(minutes=max(reminders, default=0))
    return max(deadline, brute_next(rule, deadline) - lead - MARGIN)


def brute_catch_up(rule: dict, deadline: datetime, reminders: list[int], now: datetime) -> datetime | None:
    if now < brute_advance_at(rule, deadline, reminders):
        return None
    moment = brute_next(rule, deadline)
    while now >= brute_advance_at(rule, moment, reminders):
        moment = brute_next(rule, moment)
    return moment


def brute_after_done(rule: dict, deadline: datetime, now: datetime) -> datetime:
    return brute_next(rule, max(deadline, now))


def rule(freq: str, anchor: str, every: int = 1, days: list[int] | None = None) -> dict:
    return {"freq": freq, "every": every, "days": days or [], "anchor": anchor}


# 21 декабря 2026 — понедельник. 09:00 по Москве — 06:00Z.
DAILY = rule("day", "2026-12-21T06:00:00Z")
EVERY3 = rule("day", "2026-12-21T06:00:00Z", every=3)
MONDAYS = rule("week", "2026-12-21T06:00:00Z", days=[1])
WEEKDAYS = rule("week", "2026-12-21T06:00:00Z", days=[1, 2, 3, 4, 5])
MON_FRI_2W = rule("week", "2026-12-23T06:00:00Z", every=2, days=[1, 5])  # якорь — среда
WEEK_NO_DAYS = rule("week", "2026-12-24T15:30:00Z")  # четверг 18:30, дни — по якорю
MONTH_31 = rule("month", "2027-01-31T06:00:00Z")
MONTH_15_2M = rule("month", "2027-01-15T06:00:00Z", every=2)
YEAR_29FEB = rule("year", "2028-02-29T06:00:00Z")
LATE_EVENING = rule("day", "2026-12-21T20:30:00Z")  # 23:30 по Москве
AFTER_MIDNIGHT = rule("day", "2026-12-21T21:30:00Z")  # 00:30 по Москве 22 декабря

NEXT = [
    ("до якоря — сам якорь", DAILY, "2026-12-21T05:00:00Z"),
    ("ровно в якорь — следующий день", DAILY, "2026-12-21T06:00:00Z"),
    ("минуту спустя — следующий день", DAILY, "2026-12-21T06:01:00Z"),
    ("раз в три дня", EVERY3, "2026-12-25T07:00:00Z"),
    ("раз в три дня, ровно в раз", EVERY3, "2026-12-27T06:00:00Z"),
    ("через годы", DAILY, "2031-06-15T12:00:00Z"),
    ("понедельники, со среды", MONDAYS, "2026-12-23T06:00:00Z"),
    ("будни, с пятницы", WEEKDAYS, "2026-12-25T06:00:00Z"),
    ("будни, в субботу", WEEKDAYS, "2026-12-26T10:00:00Z"),
    ("пн и пт раз в две недели — первый раз", MON_FRI_2W, "2026-12-23T05:00:00Z"),
    ("пн и пт раз в две недели — после пятницы", MON_FRI_2W, "2026-12-25T06:00:00Z"),
    ("пн и пт раз в две недели — дальше", MON_FRI_2W, "2027-01-04T06:00:00Z"),
    ("неделя без дней — день якоря", WEEK_NO_DAYS, "2026-12-24T15:30:00Z"),
    ("31-е — в феврале последний день", MONTH_31, "2027-01-31T06:00:00Z"),
    ("31-е — после февраля снова 31-е", MONTH_31, "2027-02-28T06:00:00Z"),
    ("31-е — апрель 30-е", MONTH_31, "2027-03-31T06:00:00Z"),
    ("раз в два месяца", MONTH_15_2M, "2027-01-15T06:00:00Z"),
    ("раз в два месяца, далеко", MONTH_15_2M, "2027-08-20T00:00:00Z"),
    ("29 февраля — в обычный год 28-е", YEAR_29FEB, "2028-02-29T06:00:00Z"),
    ("29 февраля — снова високосный", YEAR_29FEB, "2031-03-01T00:00:00Z"),
    ("23:30 по Москве — тот же московский день", LATE_EVENING, "2026-12-22T19:00:00Z"),
    ("23:30 по Москве — уже полночь по Москве", LATE_EVENING, "2026-12-22T21:00:00Z"),
    ("00:30 по Москве — якорь накануне по UTC", AFTER_MIDNIGHT, "2026-12-21T21:00:00Z"),
    ("00:30 по Москве — следующий", AFTER_MIDNIGHT, "2026-12-21T21:30:00Z"),
]

DEFAULT_REMINDERS = [60, 15, 0]

CATCH_UP = [
    ("срок прошёл, следующий не скоро — ждать", DAILY, "2026-12-21T06:00:00Z", DEFAULT_REMINDERS,
     "2026-12-21T07:00:00Z"),
    ("минуту до окна следующего — ждать", DAILY, "2026-12-21T06:00:00Z", DEFAULT_REMINDERS,
     "2026-12-22T04:54:00Z"),
    ("окно следующего открылось — сдвиг", DAILY, "2026-12-21T06:00:00Z", DEFAULT_REMINDERS,
     "2026-12-22T04:55:00Z"),
    ("следующий уже наступил — на него же", DAILY, "2026-12-21T06:00:00Z", DEFAULT_REMINDERS,
     "2026-12-22T06:30:00Z"),
    ("молчал три дня — ближайший открытый", DAILY, "2026-12-21T06:00:00Z", DEFAULT_REMINDERS,
     "2026-12-24T09:00:00Z"),
    ("без напоминаний — за пять минут до следующего", DAILY, "2026-12-21T06:00:00Z", [],
     "2026-12-22T05:55:00Z"),
    ("напоминание за месяц — сдвиг сразу в срок", MONDAYS, "2026-12-21T06:00:00Z", [43200],
     "2026-12-21T06:00:00Z"),
    ("до срока — никогда", MONDAYS, "2026-12-21T06:00:00Z", [43200], "2026-12-21T05:59:00Z"),
    ("перенесённый раз — расписание по якорю", MONDAYS, "2026-12-23T06:00:00Z", DEFAULT_REMINDERS,
     "2026-12-28T05:00:00Z"),
    ("31-е — пропустили февраль", MONTH_31, "2027-02-28T06:00:00Z", DEFAULT_REMINDERS,
     "2027-03-31T05:00:00Z"),
]

AFTER_DONE = [
    ("заранее — следующий после срока", DAILY, "2026-12-21T06:00:00Z", "2026-12-21T05:00:00Z"),
    ("вечером — завтрашний", DAILY, "2026-12-21T06:00:00Z", "2026-12-21T20:00:00Z"),
    ("через два дня — ближайший впереди", DAILY, "2026-12-21T06:00:00Z", "2026-12-23T07:00:00Z"),
    ("понедельник закрыли в воскресенье", MONDAYS, "2026-12-28T06:00:00Z", "2026-12-27T12:00:00Z"),
    ("будни — пятницу закрыли в пятницу", WEEKDAYS, "2026-12-25T06:00:00Z", "2026-12-25T08:00:00Z"),
    ("31-е — февральский раз закрыли рано", MONTH_31, "2027-02-28T06:00:00Z", "2027-02-27T06:00:00Z"),
    ("перенесённый раз — по расписанию якоря", MONDAYS, "2026-12-23T06:00:00Z", "2026-12-23T07:00:00Z"),
]


def main() -> None:
    vectors = {
        "zone": "Europe/Moscow",
        "advance_margin_minutes": 5,
        "next": [
            {"name": name, "rule": r, "after": after, "expected": iso(brute_next(r, parse(after)))}
            for name, r, after in NEXT
        ],
        "catch_up": [
            {"name": name, "rule": r, "deadline": deadline, "reminders": reminders, "now": now,
             "expected": iso(brute_catch_up(r, parse(deadline), reminders, parse(now)))}
            for name, r, deadline, reminders, now in CATCH_UP
        ],
        "after_done": [
            {"name": name, "rule": r, "deadline": deadline, "now": now,
             "expected": iso(brute_after_done(r, parse(deadline), parse(now)))}
            for name, r, deadline, now in AFTER_DONE
        ],
    }
    path = HERE / "vectors.json"
    path.write_text(json.dumps(vectors, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"{path}: {sum(len(v) for v in vectors.values() if isinstance(v, list))} примеров")


if __name__ == "__main__":
    main()
