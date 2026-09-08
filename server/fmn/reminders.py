"""Расписание напоминаний: когда звонить и когда молчать.

Правила, зафиксированные в спецификации:

* эскалация по умолчанию — за 60, за 15 и за 0 минут до срока;
* набор смещений настраивается у каждой задачи;
* после наступления срока напоминания прекращаются, задача просто горит;
* в тихие часы напоминание приходит без звука — кроме критичного приоритета;
* тихие часы общие для всех устройств и могут переходить через полночь.

Как и модуль срочности, этот файл держится на одной стандартной библиотеке:
ровно эту же логику предстоит повторить на Android и на Windows, и расхождение
между платформами здесь стоило бы дороже всего.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, time, timedelta
from typing import Iterable, List, Optional, Sequence

DEFAULT_OFFSETS: tuple[int, ...] = (60, 15, 0)

CRITICAL = "critical"

SNOOZE_CHOICES: tuple[int, ...] = (10, 30, 60)


@dataclass(frozen=True)
class Fire:
    """Одно запланированное срабатывание."""

    at: datetime
    offset_min: int
    silent: bool

    def __repr__(self) -> str:  # удобочитаемо в отчётах тестов
        mark = "тихо" if self.silent else "звук"
        return f"Fire({self.at.isoformat()}, за {self.offset_min} мин, {mark})"


def in_quiet_hours(moment: time, quiet_from: time, quiet_to: time) -> bool:
    """Попадает ли время в тихие часы.

    Окно, заданное как 23:00–08:00, переходит через полночь — это обычный
    случай, а не исключение, поэтому он разобран явно.
    """
    if quiet_from == quiet_to:
        return False
    if quiet_from < quiet_to:
        return quiet_from <= moment < quiet_to
    return moment >= quiet_from or moment < quiet_to


def schedule(
    deadline_at: Optional[datetime],
    offsets: Sequence[int] = DEFAULT_OFFSETS,
    *,
    now: datetime,
    priority: str = "normal",
    quiet_enabled: bool = True,
    quiet_from: time = time(23, 0),
    quiet_to: time = time(8, 0),
    local_offset: timedelta = timedelta(hours=3),
) -> List[Fire]:
    """Список будущих срабатываний для одной задачи.

    Смещения в прошлом отбрасываются: приложение, открытое вечером, не должно
    отзвонить за все пропущенные точки разом. `local_offset` — сдвиг часового
    пояса пользователя относительно UTC, нужен только чтобы понять, попадает ли
    момент в тихие часы по его местным часам.
    """
    if deadline_at is None:
        return []

    fires: List[Fire] = []
    for offset in sorted(set(int(o) for o in offsets), reverse=True):
        if offset < 0:
            continue
        fire_at = deadline_at - timedelta(minutes=offset)
        if fire_at <= now:
            continue

        silent = False
        if quiet_enabled and priority != CRITICAL:
            local_moment = (fire_at + local_offset).time()
            silent = in_quiet_hours(local_moment, quiet_from, quiet_to)

        fires.append(Fire(at=fire_at, offset_min=offset, silent=silent))

    fires.sort(key=lambda f: f.at)
    return fires


def next_fire(fires: Iterable[Fire], now: datetime) -> Optional[Fire]:
    """Ближайшее срабатывание из списка, если оно ещё впереди."""
    upcoming = [f for f in fires if f.at > now]
    return min(upcoming, key=lambda f: f.at) if upcoming else None


def snooze_until(now: datetime, minutes: int) -> datetime:
    """Время повторного показа после «отложить»."""
    if minutes not in SNOOZE_CHOICES:
        raise ValueError(f"отложить можно на {SNOOZE_CHOICES}, а не на {minutes}")
    return now + timedelta(minutes=minutes)
