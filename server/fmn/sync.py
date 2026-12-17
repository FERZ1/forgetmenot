"""Слияние правок одной записи, сделанных на разных устройствах.

Устройство присылает две версии записи: ту, что видело последней от сервера
(«база»), и свою нынешнюю. Сервер сравнивает их со своей текущей версией
поле за полем — это трёхстороннее слияние:

* поле изменило только устройство — берётся значение устройства;
* только сервер (другое устройство) — остаётся серверное;
* оба, и одинаково — совпало, спорить не о чем;
* оба, и по-разному — конфликт: человек выбирает версию целиком.

Исключение из последнего правила — статус: о нём не спорят. «Сделано»
побеждает всегда (решение из спецификации): задачу закрыли на телефоне, а на
ПК в это же время отложили — закрыта. Дальше по решительности: «отменена»,
«в работе», «запланирована». Поэтому и ночной перевод задач «в работу» на
сервере не спорит с отменой, сделанной на телефоне без связи, — побеждает отмена.

Так правки, которые не пересекаются (на телефоне поменяли срок, на ПК —
текст), сливаются без вопросов, а конфликт возникает только там, где без
человека правильного ответа нет.

Модуль держится на одной стандартной библиотеке: логику проверяют обычные
юнит-тесты, без базы и сети.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime
from typing import Any, Optional

# Поля, которые сливаются по общему правилу. Статус и момент выполнения —
# отдельно, у них своё правило.
FIELDS: tuple[str, ...] = ("title", "body", "deadline_at", "priority", "reminders", "deleted_at")

DONE = "done"

# Чем решительнее статус, тем он сильнее, когда оба устройства поменяли его по-разному.
STATUS_STRENGTH = {"planned": 0, "active": 1, "cancelled": 2, "done": 3}


@dataclass
class MergeResult:
    merged: dict[str, Any]
    conflicts: list[str] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        return not self.conflicts


def _ms(value: Optional[datetime]) -> Optional[datetime]:
    """Время с точностью до миллисекунды: телефон хранит миллисекунды, база —
    микросекунды, и без округления одно и то же время выглядело бы правкой."""
    if value is None:
        return None
    return value.replace(microsecond=value.microsecond // 1000 * 1000)


def normalize(item: dict[str, Any]) -> dict[str, Any]:
    """Привести версию записи к виду, в котором её можно сравнивать."""
    out = dict(item)
    for key in ("deadline_at", "deleted_at", "completed_at", "created_at"):
        if key in out:
            out[key] = _ms(out[key])
    reminders = out.get("reminders") or []
    out["reminders"] = sorted({int(r) for r in reminders}, reverse=True)
    # Без срока напоминаний не бывает — то же правило, что в базе.
    if out.get("deadline_at") is None:
        out["reminders"] = []
    if out.get("status") != DONE:
        out["completed_at"] = None
    return out


def same(a: dict[str, Any], b: dict[str, Any]) -> bool:
    """Совпадают ли две версии по всему, что синхронизируется."""
    a, b = normalize(a), normalize(b)
    return all(a.get(k) == b.get(k) for k in FIELDS + ("status",))


def merge(base: Optional[dict[str, Any]], mine: dict[str, Any], theirs: dict[str, Any]) -> MergeResult:
    """Слить правку устройства (mine) с текущей версией сервера (theirs).

    base — версия, которую устройство видело последней. Если её нет (запись
    создавалась на устройстве и ответ сервера потерялся, или устройство
    почему-то не помнит базу), любое расхождение считается конфликтом: без
    базы не понять, кто что менял.
    """
    mine, theirs = normalize(mine), normalize(theirs)
    merged = dict(theirs)

    if base is None:
        conflicts = [k for k in FIELDS + ("status",) if mine.get(k) != theirs.get(k)]
        return MergeResult(merged=merged, conflicts=conflicts)

    base = normalize(base)
    conflicts: list[str] = []

    for key in FIELDS:
        m, t, b = mine.get(key), theirs.get(key), base.get(key)
        if m == t or m == b:
            merged[key] = t
        elif t == b:
            merged[key] = m
        else:
            conflicts.append(key)

    m, t, b = mine.get("status"), theirs.get("status"), base.get("status")
    if m == t or m == b:
        source = theirs
    elif t == b:
        source = mine
    else:
        # Оба поменяли статус по-разному — побеждает более решительный.
        source = mine if STATUS_STRENGTH.get(m, 0) > STATUS_STRENGTH.get(t, 0) else theirs
    merged["status"], merged["completed_at"] = source.get("status"), source.get("completed_at")

    # Сняли срок — напоминания пропадают вместе с ним, и спорить о них незачем.
    if "reminders" in conflicts and "deadline_at" not in conflicts and merged.get("deadline_at") is None:
        conflicts.remove("reminders")

    return MergeResult(merged=normalize(merged), conflicts=conflicts)
