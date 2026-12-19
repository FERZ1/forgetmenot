"""Повторы по расписанию (этап 5).

Повторяющаяся задача — одна запись. Её срок — ближайший раз; когда раз
выполнен или пропущен, срок переезжает на следующий, а в историю записи
ложится «сделано» или «пропущено». Сдвигают срок сами устройства: сервер
видит правило только расшифровав запись, а обслуживанию ключ не выдаётся.
Здесь правило нужно серверу для ленты .ics — показать будущие разы.

Тот же алгоритм живёт в приложениях: Windows — windows/core/src/repeat.rs,
Android — domain/Repeat.kt. Все три сверяются по общим примерам
tools/recurrence/vectors.json, поэтому менять его — только вместе.

Правило:

* ``freq`` — ``day``, ``week``, ``month`` или ``year``;
* ``every`` — шаг: «раз в N дней (недель, месяцев, лет)», от 1 до 99;
* ``days`` — дни недели для ``week``, 1 — понедельник … 7 — воскресенье;
  пусто — день недели якоря;
* ``anchor`` — с какого мгновения отсчитывается расписание. От него берутся
  время суток, число месяца, месяц года и чётность недель при шаге больше
  одного. Перенос одного раза (перетащили в календаре, отложили на день)
  якорь не трогает — расписание продолжается как было.

Даты считаются по московскому времени: «каждый день в 09:00» — это 09:00 по
Москве в любой день. 31-е число в коротком месяце — последний день месяца,
29 февраля в невисокосный год — 28-е.
"""

from __future__ import annotations

import calendar
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta, timezone
from typing import Any, Iterator, Optional
from zoneinfo import ZoneInfo

ZONE = ZoneInfo("Europe/Moscow")
FREQS = ("day", "week", "month", "year")
MAX_EVERY = 99
# Сколько записей истории хранит запись: последние по времени раза.
MAX_HISTORY = 30
# Пропущенный раз сменяется следующим за столько до первого напоминания
# следующего: чтобы оно успело встать в расписание звонков.
ADVANCE_MARGIN = timedelta(minutes=5)
# Предохранитель от бесконечного цикла на испорченном правиле.
_GUARD = 100_000


@dataclass(frozen=True)
class Rule:
    freq: str
    every: int
    days: tuple[int, ...]
    anchor: datetime

    @staticmethod
    def parse(value: dict[str, Any]) -> "Rule":
        anchor = value["anchor"]
        if isinstance(anchor, str):
            anchor = datetime.fromisoformat(anchor.replace("Z", "+00:00"))
        if value["freq"] not in FREQS:
            raise ValueError("неизвестный вид повтора")
        every = int(value.get("every", 1))
        if not 1 <= every <= MAX_EVERY:
            raise ValueError("шаг повтора — от 1 до 99")
        days = tuple(sorted({int(d) for d in value.get("days") or []}))
        if any(not 1 <= d <= 7 for d in days):
            raise ValueError("день недели — от 1 до 7")
        if value["freq"] != "week":
            days = ()
        elif not days:
            days = (anchor.astimezone(ZONE).isoweekday(),)
        return Rule(value["freq"], every, days, anchor.astimezone(timezone.utc))


def _local(moment: datetime) -> datetime:
    return moment.astimezone(ZONE)


def _at(day: date, clock: time) -> datetime:
    return datetime.combine(day, clock, tzinfo=ZONE).astimezone(timezone.utc)


def _monday(day: date) -> date:
    return day - timedelta(days=day.isoweekday() - 1)


def _clamped(year: int, month: int, day: int) -> date:
    return date(year, month, min(day, calendar.monthrange(year, month)[1]))


def next_after(rule: Rule, after: datetime) -> datetime:
    """Первый раз по расписанию строго позже ``after``."""
    start = _local(rule.anchor)
    a_day, clock = start.date(), start.time()
    after_day = _local(after).date()

    def first(candidates: Iterator[date]) -> datetime:
        for day in candidates:
            moment = _at(day, clock)
            if moment > after:
                return moment
        raise AssertionError("расписание не дало следующего раза")  # недостижимо

    if rule.freq == "day":
        k = max(0, (after_day - a_day).days // rule.every)
        return first(a_day + timedelta(days=(k + i) * rule.every) for i in range(3))

    if rule.freq == "week":
        a_monday = _monday(a_day)
        w = max(0, (_monday(after_day) - a_monday).days // 7)
        w -= w % rule.every

        def weeks() -> Iterator[date]:
            for i in range(3):
                monday = a_monday + timedelta(weeks=w + i * rule.every)
                for weekday in rule.days:
                    day = monday + timedelta(days=weekday - 1)
                    if day >= a_day:
                        yield day

        return first(weeks())

    if rule.freq == "month":
        m = max(0, (after_day.year - a_day.year) * 12 + after_day.month - a_day.month)
        m -= m % rule.every

        def months() -> Iterator[date]:
            for i in range(3):
                year, month = divmod(a_day.month - 1 + m + i * rule.every, 12)
                yield _clamped(a_day.year + year, month + 1, a_day.day)

        return first(months())

    # year
    y = max(0, after_day.year - a_day.year)
    y -= y % rule.every
    return first(_clamped(a_day.year + y + i * rule.every, a_day.month, a_day.day) for i in range(3))


def occurrences(rule: Rule, after: datetime, until: datetime, limit: int = 500) -> list[datetime]:
    """Разы строго после ``after`` и не позже ``until`` — для ленты .ics."""
    out: list[datetime] = []
    moment = after
    while len(out) < limit:
        moment = next_after(rule, moment)
        if moment > until:
            break
        out.append(moment)
    return out


def lead(reminders: list[int]) -> timedelta:
    """Самое раннее напоминание — за сколько до срока."""
    return timedelta(minutes=max(reminders, default=0))


def advance_at(rule: Rule, deadline: datetime, reminders: list[int]) -> datetime:
    """Когда невыполненный раз сменяется следующим: перед первым напоминанием
    следующего раза, но не раньше собственного срока."""
    upcoming = next_after(rule, deadline)
    return max(deadline, upcoming - lead(reminders) - ADVANCE_MARGIN)


def catch_up(rule: Rule, deadline: datetime, reminders: list[int], now: datetime) -> Optional[datetime]:
    """Новый срок, если текущий раз пора считать пропущенным, иначе None.

    Если устройство долго молчало и прошло несколько разов, срок встаёт на тот,
    чьё окно уже открылось, а промежуточные просто пропускаются: в историю
    попадает только тот раз, что висел в списке.
    """
    if now < advance_at(rule, deadline, reminders):
        return None
    moment = next_after(rule, deadline)
    for _ in range(_GUARD):
        if now < advance_at(rule, moment, reminders):
            return moment
        moment = next_after(rule, moment)
    return moment


def after_done(rule: Rule, deadline: datetime, now: datetime) -> datetime:
    """Новый срок после «Готово»: следующий раз после срока и после «сейчас».
    Выполнили заранее — следующий после этого; с опозданием на несколько
    разов — ближайший впереди."""
    return next_after(rule, max(deadline, now))
