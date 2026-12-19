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

Категории, теги, чек-лист и вложения (этап 4) не конфликтуют никогда —
сливаются сами:

* категории, теги, вложения — как наборы: добавленное на любом устройстве
  остаётся, убранное на одном и не тронутое на другом — убирается;
* чек-лист — по пунктам. Отметку, текст и место пункта каждое устройство
  меняет независимо; убранный на одном устройстве пункт, который на другом в
  это время поправили, остаётся. Если один и тот же пункт переписали
  по-разному на двух устройствах, остаются оба текста: второй — отдельным
  пунктом сразу под первым. Потерять написанное хуже, чем получить лишнюю строку.

Модуль держится на одной стандартной библиотеке: логику проверяют обычные
юнит-тесты, без базы и сети.
"""

from __future__ import annotations

import uuid
from dataclasses import dataclass, field
from datetime import datetime
from typing import Any, Optional

# Поля, которые сливаются по общему правилу. Статус и момент выполнения —
# отдельно, у них своё правило.
FIELDS: tuple[str, ...] = ("title", "body", "deadline_at", "priority", "reminders", "deleted_at")

DONE = "done"

# Поля этапа 4: сливаются сами и в конфликт не попадают.
AUTO_FIELDS: tuple[str, ...] = ("categories", "tags", "checklist", "attachments")

# Пространство имён для id второго текста пункта чек-листа: id выводится из
# исходного пункта и текста, поэтому повторно присланная правка не плодит копий.
CHECKLIST_COPY = uuid.UUID("5b0f3b5e-4d1b-4d7e-9a43-0d3a7c1f9e21")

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


def _categories(value: Optional[list]) -> list[str]:
    return sorted({str(v) for v in value or []})


def _tags(value: Optional[list]) -> list[str]:
    seen: dict[str, str] = {}
    for tag in value or []:
        seen.setdefault(tag.casefold(), tag)
    return sorted(seen.values(), key=lambda t: (t.casefold(), t))


def _checklist(value: Optional[list]) -> list[dict[str, Any]]:
    """Пункты по порядку; места — подряд с нуля, чтобы один и тот же порядок
    на двух устройствах выглядел одинаково."""
    entries = sorted(
        (
            {"id": str(e["id"]), "text": e["text"], "done": bool(e["done"]), "position": int(e["position"])}
            for e in value or []
        ),
        key=lambda e: (e["position"], e["id"]),
    )
    for index, entry in enumerate(entries):
        entry["position"] = index
    return entries


def _attachments(value: Optional[list]) -> list[dict[str, Any]]:
    entries = [
        {
            "id": str(a["id"]),
            "name": a["name"],
            "mime": a["mime"],
            "size": int(a["size"]),
            "sha256": a["sha256"],
            "created_at": _ms(a["created_at"]),
        }
        for a in value or []
    ]
    return sorted(entries, key=lambda a: (a["created_at"], a["id"]))


def normalize(item: dict[str, Any]) -> dict[str, Any]:
    """Привести версию записи к виду, в котором её можно сравнивать.

    Поля этапа 4, которых в версии нет (None), остаются None: это «устройство
    о них не знает», и решает за него вызывающий — см. fill_missing.
    """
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
    for key, clean in (("categories", _categories), ("tags", _tags),
                       ("checklist", _checklist), ("attachments", _attachments)):
        if out.get(key) is not None:
            out[key] = clean(out[key])
    return out


def fill_missing(item: dict[str, Any], source: Optional[dict[str, Any]]) -> dict[str, Any]:
    """Поля этапа 4, которых в версии нет, — взять из source, а без него — пустыми.

    Правка от старого приложения (полей нет вовсе) получает их из версии
    сервера и потому ничего в них не меняет. База без этих полей получает
    пустые: до этапа 4 этих полей не было ни у кого.
    """
    out = dict(item)
    for key in AUTO_FIELDS:
        if out.get(key) is None:
            out[key] = list(source.get(key) or []) if source is not None else []
    return out


def same(a: dict[str, Any], b: dict[str, Any]) -> bool:
    """Совпадают ли две версии по всему, что синхронизируется."""
    a, b = normalize(fill_missing(a, None)), normalize(fill_missing(b, None))
    return all(a.get(k) == b.get(k) for k in FIELDS + ("status",) + AUTO_FIELDS)


def _merge_set(base: list, mine: list, theirs: list, key=lambda v: v) -> list:
    """Трёхстороннее слияние набора: добавленное где угодно остаётся,
    убранное на устройстве убирается, если сервер его не трогал."""
    base_keys = {key(v) for v in base}
    mine_keys = {key(v) for v in mine}
    removed = base_keys - mine_keys
    result: dict[Any, Any] = {}
    for value in theirs:
        k = key(value)
        if k not in removed:
            result[k] = value
    for value in mine:
        k = key(value)
        if k not in base_keys:
            result.setdefault(k, value)
    return list(result.values())


def _merge_checklist(base: list, mine: list, theirs: list) -> list[dict[str, Any]]:
    by_base = {e["id"]: e for e in base}
    by_mine = {e["id"]: e for e in mine}
    by_theirs = {e["id"]: e for e in theirs}
    order = [e["id"] for e in theirs] + [e["id"] for e in mine if e["id"] not in by_theirs]

    def content(entry: Optional[dict[str, Any]]):
        # Место пункта меняется само, когда выше вставили другой, — правкой его не считаем.
        return None if entry is None else (entry["text"], entry["done"])

    merged: list[dict[str, Any]] = []
    copies: dict[str, dict[str, Any]] = {}
    for entry_id in order:
        b, m, t = by_base.get(entry_id), by_mine.get(entry_id), by_theirs.get(entry_id)
        if t is None:
            # На сервере пункта нет: новый на устройстве — остаётся; удалённый на
            # другом устройстве и не тронутый здесь — уходит; тронутый здесь — остаётся.
            if b is None or content(m) != content(b):
                merged.append(dict(m))
            continue
        if m is None:
            if b is None or content(t) != content(b):
                merged.append(dict(t))
            continue
        entry = {"id": entry_id}
        for name in ("text", "done", "position"):
            mv, tv = m[name], t[name]
            bv = b[name] if b is not None else None
            if mv == tv or mv == bv:
                entry[name] = tv
            elif tv == bv:
                entry[name] = mv
            else:
                entry[name] = tv
                if name == "text":
                    copy_id = str(uuid.uuid5(CHECKLIST_COPY, f"{entry_id}:{mv}"))
                    copies[entry_id] = {"id": copy_id, "text": mv, "done": m["done"], "position": 0}
        merged.append(entry)

    merged.sort(key=lambda e: (e["position"], e["id"]))
    result: list[dict[str, Any]] = []
    present = {e["id"] for e in merged}
    for entry in merged:
        result.append(entry)
        copy = copies.get(entry["id"])
        if copy is not None and copy["id"] not in present:
            result.append(copy)
    for index, entry in enumerate(result):
        entry["position"] = index
    return result


def _merge_auto(base: Optional[dict[str, Any]], mine: dict[str, Any], theirs: dict[str, Any]) -> dict[str, Any]:
    b = base or {}
    return {
        "categories": sorted(_merge_set(b.get("categories") or [], mine["categories"], theirs["categories"])),
        "tags": _tags(_merge_set(b.get("tags") or [], mine["tags"], theirs["tags"], key=str.casefold)),
        "checklist": _merge_checklist(b.get("checklist") or [], mine["checklist"], theirs["checklist"]),
        "attachments": _attachments(
            _merge_set(b.get("attachments") or [], mine["attachments"], theirs["attachments"],
                       key=lambda a: a["id"])
        ),
    }


def merge(base: Optional[dict[str, Any]], mine: dict[str, Any], theirs: dict[str, Any]) -> MergeResult:
    """Слить правку устройства (mine) с текущей версией сервера (theirs).

    base — версия, которую устройство видело последней. Если её нет (запись
    создавалась на устройстве и ответ сервера потерялся, или устройство
    почему-то не помнит базу), любое расхождение считается конфликтом: без
    базы не понять, кто что менял.
    """
    theirs = normalize(fill_missing(theirs, None))
    mine = normalize(fill_missing(mine, theirs))
    merged = dict(theirs)

    if base is None:
        conflicts = [k for k in FIELDS + ("status",) if mine.get(k) != theirs.get(k)]
        merged.update(_merge_auto(None, mine, theirs))
        return MergeResult(merged=normalize(merged), conflicts=conflicts)

    base = normalize(fill_missing(base, None))
    conflicts: list[str] = []
    merged.update(_merge_auto(base, mine, theirs))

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
