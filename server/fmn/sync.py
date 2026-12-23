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

Повтор (этап 5) — правило сливается по общему правилу: поменяли по-разному
на двух устройствах — конфликт. История разов («сделано» / «пропущено») не
конфликтует: записи с обоих устройств объединяются, а если один и тот же раз
одно устройство отметило сделанным, а другое пропущенным — сделано. Срок
повторяющейся задачи двигают сами устройства, одинаково: от одного правила и
одного прежнего срока оба получают один и тот же новый.

Сумма и способ напоминания (этап 6) сливаются по общему правилу: сумму
поменяли по-разному на двух устройствах — конфликт.

Запрос к ИИ (этап 7) не конфликтует: если на двух устройствах спросили
по-разному, остаётся запрос, заданный позже, — каждый новый вопрос получает
свой id и время. Ответ ИИ пишет только сервер, и в слиянии он не участвует.

Закрепление (0.10.0) тоже не конфликтует: поменяли на одном устройстве —
остаётся правка; без базы и по-разному — запись остаётся закреплённой.

Модуль держится на одной стандартной библиотеке: логику проверяют обычные
юнит-тесты, без базы и сети.
"""

from __future__ import annotations

import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Optional

from .recurrence import MAX_HISTORY, Rule

# Поля, которые сливаются по общему правилу. Статус и момент выполнения —
# отдельно, у них своё правило.
FIELDS: tuple[str, ...] = (
    "title", "body", "deadline_at", "priority", "reminders", "deleted_at", "repeat", "money", "alert", "ai",
    "server",
)

# Поля записи-сервера (этап 8) — как в schemas.ServerInfo.
SERVER_KEYS: tuple[str, ...] = ("group", "hosting", "location", "ip", "specs", "panel")

# Как напоминать, если устройство не сказало: звонком — так было до этапа 6.
DEFAULT_ALERT = "ring"

DONE = "done"

# Поля этапа 4: сливаются сами и в конфликт не попадают.
AUTO_FIELDS: tuple[str, ...] = ("categories", "tags", "checklist", "attachments")

# Пространство имён для id второго текста пункта чек-листа: id выводится из
# исходного пункта и текста, поэтому повторно присланная правка не плодит копий.
CHECKLIST_COPY = uuid.UUID("5b0f3b5e-4d1b-4d7e-9a43-0d3a7c1f9e21")

# Самое раннее время: у снятого запроса к ИИ его нет, и при споре побеждает заданный.
NEVER = datetime(1970, 1, 1, tzinfo=timezone.utc)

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


def _repeat(value: dict[str, Any]) -> dict[str, Any]:
    """Правило в одном виде: дни недели по порядку, у недели без дней — день якоря.
    Пустой словарь — «не повторяется»."""
    if not value:
        return {}
    rule = Rule.parse(value)
    return {"freq": rule.freq, "every": rule.every, "days": list(rule.days), "anchor": _ms(rule.anchor)}


def _money(value: dict[str, Any]) -> dict[str, Any]:
    """Сумма в одном виде. Пустой словарь — «без суммы»."""
    if not value:
        return {}
    of = value.get("of")
    return {
        "amount": int(value["amount"]),
        "currency": str(value.get("currency") or "RUB"),
        "category": str(value.get("category") or "other"),
        "of": str(of) if of else None,
    }


def _server(value: dict[str, Any]) -> dict[str, Any]:
    """Сервер в одном виде. Пустой словарь — «не сервер»; сервер с пустыми полями —
    словарь со всеми ключами."""
    if not value:
        return {}
    return {key: str(value.get(key) or "") for key in SERVER_KEYS}


def _ai(value: dict[str, Any]) -> dict[str, Any]:
    """Запрос к ИИ в одном виде. Пустой словарь — «запроса нет»."""
    if not value:
        return {}
    return {
        "prompt": str(value["prompt"]),
        "provider": value.get("provider") or None,
        "id": str(value["id"]),
        "at": _ms(value["at"]),
        # None — режима устройство не прислало (приложение до 0.8.1), см. fill_missing.
        "mode": None if value.get("mode") is None else ("deep" if value["mode"] == "deep" else "standard"),
    }


def _ai_mode_from(ai: dict[str, Any], source: Optional[dict[str, Any]]) -> dict[str, Any]:
    """Запрос от приложения до 0.8.1 приходит без режима: у того же запроса (тот же
    id) режим остаётся, каким его знает сервер, — иначе старое приложение молча
    выключало бы глубокий анализ, заданный на другом устройстве. Новый запрос
    без режима — обычный."""
    if not ai or ai.get("mode") is not None:
        return ai
    known = (source or {}).get("ai") or {}
    same_request = bool(known) and str(known.get("id")) == str(ai.get("id"))
    return {**ai, "mode": (known.get("mode") if same_request else None) or "standard"}


def _later_ai(a: dict[str, Any], b: dict[str, Any]) -> dict[str, Any]:
    """Из двух запросов — заданный позже; снятый (пустой) проигрывает любому."""
    return a if (a.get("at") or NEVER) > (b.get("at") or NEVER) else b


def _history_entry(entry: dict[str, Any]) -> dict[str, Any]:
    return {"at": _ms(entry["at"]), "done": bool(entry["done"]), "when": _ms(entry["when"])}


def _stronger(a: dict[str, Any], b: dict[str, Any]) -> dict[str, Any]:
    """Один и тот же раз в двух историях: сделано сильнее пропуска, при равенстве — раньше отмеченный."""
    if a["done"] != b["done"]:
        return a if a["done"] else b
    return a if a["when"] <= b["when"] else b


def _history(value: list) -> list[dict[str, Any]]:
    """История по времени разов, один раз — одна запись, не больше MAX_HISTORY последних."""
    by_at: dict[datetime, dict[str, Any]] = {}
    for raw in value:
        entry = _history_entry(raw)
        known = by_at.get(entry["at"])
        by_at[entry["at"]] = entry if known is None else _stronger(known, entry)
    return [by_at[at] for at in sorted(by_at)][-MAX_HISTORY:]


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
                       ("checklist", _checklist), ("attachments", _attachments),
                       ("history", _history)):
        if out.get(key) is not None:
            out[key] = clean(out[key])
    if out.get("repeat") is not None:
        # Повторяется только то, у чего есть срок, — как и напоминания.
        out["repeat"] = _repeat(out["repeat"]) if out.get("deadline_at") is not None else {}
    if out.get("money") is not None:
        out["money"] = _money(out["money"])
    if out.get("ai") is not None:
        out["ai"] = _ai(out["ai"])
    if out.get("server") is not None:
        out["server"] = _server(out["server"])
    if out.get("pinned") is not None:
        out["pinned"] = bool(out["pinned"])
    return out


def fill_missing(item: dict[str, Any], source: Optional[dict[str, Any]]) -> dict[str, Any]:
    """Поля этапов 4–6, которых в версии нет, — взять из source, а без него — пустыми.

    Правка от старого приложения (полей нет вовсе) получает их из версии
    сервера и потому ничего в них не меняет. База без этих полей получает
    пустые: до своего этапа этих полей не было ни у кого.
    """
    out = dict(item)
    for key in AUTO_FIELDS + ("history",):
        if out.get(key) is None:
            out[key] = list(source.get(key) or []) if source is not None else []
    if out.get("repeat") is None:
        out["repeat"] = dict(source.get("repeat") or {}) if source is not None else {}
    if out.get("money") is None:
        out["money"] = dict(source.get("money") or {}) if source is not None else {}
    if out.get("alert") is None:
        out["alert"] = (source.get("alert") if source is not None else None) or DEFAULT_ALERT
    if out.get("ai") is None:
        out["ai"] = dict(source.get("ai") or {}) if source is not None else {}
    else:
        out["ai"] = _ai_mode_from(out["ai"], source)
    if out.get("server") is None:
        out["server"] = dict(source.get("server") or {}) if source is not None else {}
    if out.get("pinned") is None:
        out["pinned"] = bool(source.get("pinned")) if source is not None else False
    return out


def same(a: dict[str, Any], b: dict[str, Any]) -> bool:
    """Совпадают ли две версии по всему, что синхронизируется."""
    a, b = normalize(fill_missing(a, None)), normalize(fill_missing(b, None))
    return all(a.get(k) == b.get(k) for k in FIELDS + ("status", "pinned") + AUTO_FIELDS + ("history",))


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


def _merge_history(base: list, mine: list, theirs: list) -> list[dict[str, Any]]:
    """Истории двух устройств: убранное на устройстве (так делает «Отменить»)
    уходит, если сервер этот раз не трогал; один раз в обеих — сильнейшая отметка."""
    base_at = {e["at"] for e in base}
    mine_at = {e["at"] for e in mine}
    removed = base_at - mine_at
    result = {e["at"]: e for e in theirs if e["at"] not in removed}
    for entry in mine:
        known = result.get(entry["at"])
        if known is not None:
            result[entry["at"]] = _stronger(known, entry)
        elif entry["at"] not in base_at:
            result[entry["at"]] = entry
    return _history(list(result.values()))


def _merge_pinned(base: Optional[dict[str, Any]], mine: dict[str, Any], theirs: dict[str, Any]) -> bool:
    """Закрепление: устройство его не трогало — как на сервере, тронуло — как на
    устройстве. Без базы и по-разному — закреплена: снять можно ещё раз, а
    молча пропавшее закрепление никто не заметит."""
    m, t = bool(mine.get("pinned")), bool(theirs.get("pinned"))
    if base is None:
        return m or t
    return t if m == bool(base.get("pinned")) else m


def _merge_auto(base: Optional[dict[str, Any]], mine: dict[str, Any], theirs: dict[str, Any]) -> dict[str, Any]:
    b = base or {}
    return {
        "pinned": _merge_pinned(base, mine, theirs),
        "history": _merge_history(b.get("history") or [], mine["history"], theirs["history"]),
        "categories": sorted(_merge_set(b.get("categories") or [], mine["categories"], theirs["categories"])),
        "tags": _tags(_merge_set(b.get("tags") or [], mine["tags"], theirs["tags"], key=str.casefold)),
        "checklist": _merge_checklist(b.get("checklist") or [], mine["checklist"], theirs["checklist"]),
        "attachments": _attachments(
            _merge_set(b.get("attachments") or [], mine["attachments"], theirs["attachments"],
                       key=lambda a: a["id"])
        ),
    }


def _settle_ai(conflicts: list[str], merged: dict[str, Any], mine: dict[str, Any], theirs: dict[str, Any]) -> None:
    """Запрос к ИИ, заданный на двух устройствах по-разному, — не конфликт: остаётся поздний."""
    if "ai" in conflicts:
        conflicts.remove("ai")
        merged["ai"] = _later_ai(mine.get("ai") or {}, theirs.get("ai") or {})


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
        _settle_ai(conflicts, merged, mine, theirs)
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

    _settle_ai(conflicts, merged, mine, theirs)

    # Сняли срок — напоминания пропадают вместе с ним, и спорить о них незачем.
    if "reminders" in conflicts and "deadline_at" not in conflicts and merged.get("deadline_at") is None:
        conflicts.remove("reminders")

    return MergeResult(merged=normalize(merged), conflicts=conflicts)
