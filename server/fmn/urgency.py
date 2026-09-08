"""Цвет срочности задачи.

Основная шкала — доля пройденного пути от создания до дедлайна: задача,
заведённая за три недели, краснеет плавно, заведённая за два часа — быстро.

У чистого процента есть дыра: задача, созданная за двадцать минут до срока,
находится на нуле процентов и была бы спокойной, хотя она горит. Поэтому
итоговый уровень — наиболее срочный из двух расчётов, процентного и
абсолютного.

Модуль намеренно не зависит ни от чего, кроме стандартной библиотеки:
ту же логику потом повторят Android и Windows, и она должна быть проверяемой
отдельно от базы и сети.
"""

from __future__ import annotations

from datetime import datetime, timedelta
from typing import Optional

# От спокойного к горящему. Порядок важен: по нему выбирается максимум.
CALM = "calm"
SOON = "soon"
PRESSING = "pressing"
BURNING = "burning"
OVERDUE = "overdue"
NONE = "none"

ORDER = (CALM, SOON, PRESSING, BURNING, OVERDUE)

# Процентная шкала: доля израсходованного времени -> уровень.
PERCENT_STEPS = (
    (0.50, CALM),
    (0.75, SOON),
    (0.90, PRESSING),
)

# Абсолютная страховка: сколько осталось до срока -> уровень.
ABSOLUTE_STEPS = (
    (timedelta(hours=1), BURNING),
    (timedelta(hours=4), PRESSING),
    (timedelta(hours=24), SOON),
)


def _rank(level: str) -> int:
    return ORDER.index(level)


def by_percent(created_at: datetime, deadline_at: datetime, now: datetime) -> str:
    """Уровень по доле пройденного времени."""
    span = (deadline_at - created_at).total_seconds()
    if span <= 0:
        # Задачу завели уже после срока или ровно в него — считать нечего.
        return BURNING
    done = (now - created_at).total_seconds() / span
    for threshold, level in PERCENT_STEPS:
        if done < threshold:
            return level
    return BURNING


def by_remaining(deadline_at: datetime, now: datetime) -> str:
    """Уровень по абсолютному остатку времени."""
    left = deadline_at - now
    for threshold, level in ABSOLUTE_STEPS:
        if left <= threshold:
            return level
    return CALM


def urgency(
    created_at: datetime,
    deadline_at: Optional[datetime],
    now: datetime,
) -> str:
    """Итоговый уровень срочности.

    Возвращает NONE для заметки без срока, OVERDUE после наступления срока
    и наиболее срочный из двух расчётов во всех остальных случаях.
    """
    if deadline_at is None:
        return NONE
    if now >= deadline_at:
        return OVERDUE

    percent_level = by_percent(created_at, deadline_at, now)
    absolute_level = by_remaining(deadline_at, now)
    return percent_level if _rank(percent_level) >= _rank(absolute_level) else absolute_level
