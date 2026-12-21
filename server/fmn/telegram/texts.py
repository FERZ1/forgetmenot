"""Тексты сообщений бота. Всё, что пришло от пользователя, экранируется:
заголовок «<a href=…>» остаётся текстом, а не становится ссылкой в сообщении."""

from __future__ import annotations

import html
import re
from datetime import date, datetime, timedelta
from typing import Any, Optional
from zoneinfo import ZoneInfo

CURRENCY_SIGN = {"RUB": "₽", "USD": "$", "EUR": "€"}

# Статьи расходов — те же, что в платёжном боте и в приложениях.
CATEGORIES = {
    "sub": ("📺", "Подписки"),
    "server": ("🖥", "Серверы и хостинг"),
    "domain": ("🌐", "Домены и сайты"),
    "telecom": ("📱", "Связь и интернет"),
    "service": ("🛠", "Услуги"),
    "home": ("🏠", "Жильё и ЖКХ"),
    "other": ("📦", "Другое"),
}

MONTHS_GEN = ["января", "февраля", "марта", "апреля", "мая", "июня",
              "июля", "августа", "сентября", "октября", "ноября", "декабря"]
WEEKDAYS = ["пн", "вт", "ср", "чт", "пт", "сб", "вс"]
WEEKDAYS_FULL = ["понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье"]
DAYS = ("день", "дня", "дней")
MINUTES = ("минуту", "минуты", "минут")
HOURS = ("час", "часа", "часов")

MAX_LIST = 10


def esc(text: Optional[str]) -> str:
    return html.escape(text or "", quote=False)


def plural(n: int, forms: tuple[str, str, str]) -> str:
    n = abs(n)
    if n % 10 == 1 and n % 100 != 11:
        return forms[0]
    if 2 <= n % 10 <= 4 and not 12 <= n % 100 <= 14:
        return forms[1]
    return forms[2]


def money(amount: int, currency: str = "RUB") -> str:
    """59000 → «590 ₽», 129050 → «1 290,50 ₽» — как в платёжном боте."""
    whole, frac = divmod(abs(int(amount)), 100)
    text = f"{whole:,}".replace(",", "\u00a0")
    if frac:
        text += f",{frac:02d}"
    return f"{text}\u00a0{CURRENCY_SIGN.get(currency, currency)}"


def totals(sums: dict[str, int]) -> str:
    """{'RUB': 129000, 'USD': 599} → «1 290 ₽ + 5,99 $»."""
    parts = [money(v, c) for c, v in sorted(sums.items()) if v]
    return " + ".join(parts) if parts else money(0)


def category_emoji(code: Optional[str]) -> str:
    return CATEGORIES.get(code or "other", CATEGORIES["other"])[0]


def category_label(code: Optional[str]) -> str:
    emoji, name = CATEGORIES.get(code or "other", CATEGORIES["other"])
    return f"{emoji} {name}"


def zone(name: Optional[str]) -> ZoneInfo:
    try:
        return ZoneInfo(name or "Europe/Moscow")
    except Exception:  # неизвестный пояс в настройках — по Москве, как всё остальное
        return ZoneInfo("Europe/Moscow")


def day_label(day: date) -> str:
    return f"{day.day} {MONTHS_GEN[day.month - 1]}, {WEEKDAYS[day.weekday()]}"


def relative_day(day: date, today: date) -> str:
    n = (day - today).days
    if n == 0:
        return "сегодня"
    if n == 1:
        return "завтра"
    if n > 0:
        return f"через {n} {plural(n, DAYS)}"
    return f"просрочено на {-n} {plural(n, DAYS)}"


def when_label(moment: datetime, tz: ZoneInfo, now: datetime) -> str:
    """«сегодня 15:00», «завтра 10:00», «24 декабря, ср 10:00»."""
    local = moment.astimezone(tz)
    today = now.astimezone(tz).date()
    clock = local.strftime("%H:%M")
    if local.date() == today:
        return f"сегодня {clock}"
    if local.date() == today + timedelta(days=1):
        return f"завтра {clock}"
    return f"{day_label(local.date())} {clock}"


def lead_label(offset_min: int) -> str:
    """За сколько до срока: «через 15 минут», «через 3 дня»."""
    if offset_min % 1440 == 0:
        n = offset_min // 1440
        return f"через {n} {plural(n, DAYS)}" if n != 1 else "завтра"
    if offset_min % 60 == 0:
        n = offset_min // 60
        return f"через {n} {plural(n, HOURS)}" if n != 1 else "через час"
    return f"через {offset_min} {plural(offset_min, MINUTES)}"


def repeat_label(rule: Optional[dict[str, Any]]) -> str:
    if not rule:
        return "разово"
    every = int(rule.get("every") or 1)
    freq = rule.get("freq")
    if every == 1:
        return {"day": "каждый день", "week": "каждую неделю", "month": "каждый месяц",
                "year": "каждый год"}.get(freq, "повторяется")
    units = {"day": DAYS, "week": ("неделю", "недели", "недель"), "month": ("месяц", "месяца", "месяцев"),
             "year": ("год", "года", "лет")}.get(freq, DAYS)
    return f"раз в {every} {plural(every, units)}"


# ------------------------------------------------------------------ сообщения

def payment_card(title: str, amount: dict[str, Any], deadline: datetime, rule: Optional[dict[str, Any]],
                 tz: ZoneInfo, now: datetime) -> str:
    today = now.astimezone(tz).date()
    day = deadline.astimezone(tz).date()
    warn = "⚠️ " if day < today else ""
    return "\n".join([
        f"{category_emoji(amount.get('category'))} <b>{esc(title)}</b>",
        f"💰 {money(amount['amount'], amount.get('currency', 'RUB'))} · {repeat_label(rule)}",
        f"📅 {warn}{day_label(day)} — {relative_day(day, today)}",
    ])


def payment_reminder(title: str, amount: dict[str, Any], deadline: datetime, rule: Optional[dict[str, Any]],
                     offset_min: int, tz: ZoneInfo, now: datetime) -> str:
    day = deadline.astimezone(tz).date()
    today = now.astimezone(tz).date()
    if day <= today:
        head = "🔔 <b>Сегодня платёж</b>"
    else:
        head = f"🔔 <b>Платёж {relative_day(day, today)}</b>"
    return f"{head}\n\n{payment_card(title, amount, deadline, rule, tz, now)}"


def payment_overdue(title: str, amount: dict[str, Any], deadline: datetime, rule: Optional[dict[str, Any]],
                    tz: ZoneInfo, now: datetime) -> str:
    day = deadline.astimezone(tz).date()
    today = now.astimezone(tz).date()
    return (f"⚠️ <b>Просрочен платёж</b> — {relative_day(day, today)}\n\n"
            f"{payment_card(title, amount, deadline, rule, tz, now)}")


def task_reminder(title: str, deadline: datetime, offset_min: int, priority: str, tz: ZoneInfo,
                  now: datetime) -> str:
    head = "⏰ <b>Срок</b>" if offset_min == 0 else f"🔔 <b>{lead_label(offset_min).capitalize()}</b>"
    mark = " ‼️" if priority == "critical" else ""
    return f"{head}\n\n<b>{esc(title)}</b>{mark}\n📅 {when_label(deadline, tz, now)}"


# Отметка о нажатии дописывается в конец сообщения обычным текстом: прежнее
# оформление (жирное и т. п.) остаётся на месте, а «Отменить» просто её снимает.
STAMP = "\n\n✅ "


def stamped(text: str, label: str, now: datetime, tz: ZoneInfo) -> str:
    """«…\n\n✅ Оплачено · 10:42»."""
    return f"{unstamped(text)}{STAMP}{label} · {now.astimezone(tz).strftime('%H:%M')}"


def unstamped(text: str) -> str:
    return text.rsplit(STAMP, 1)[0] if STAMP in text else text


def is_payment_text(text: str) -> bool:
    return "💰" in text


def summary(today: date, tasks: list[dict[str, Any]], overdue: list[dict[str, Any]],
            payments: list[dict[str, Any]], upcoming: list[dict[str, Any]], tz: ZoneInfo) -> str:
    """Утренняя сводка. tasks — задачи на сегодня, overdue — просроченные задачи,
    payments — платежи до конца недели и просроченные, upcoming — ближайшее, если
    сегодня пусто. У каждого: title, deadline (datetime), money (у платежей)."""
    lines = [f"☀️ <b>Доброе утро!</b> Сегодня {WEEKDAYS_FULL[today.weekday()]}, "
             f"{today.day} {MONTHS_GEN[today.month - 1]}."]

    if tasks:
        lines += ["", "<b>Сегодня</b>"]
        for t in tasks[:MAX_LIST]:
            mark = " ‼️" if t.get("priority") == "critical" else ""
            lines.append(f"• {t['deadline'].astimezone(tz).strftime('%H:%M')} {esc(t['title'])}{mark}")
        if len(tasks) > MAX_LIST:
            lines.append(f"…и ещё {len(tasks) - MAX_LIST}")

    if overdue:
        lines += ["", f"⚠️ <b>Просрочено: {len(overdue)}</b>"]
        for t in overdue[:5]:
            lines.append(f"• {esc(t['title'])} — {relative_day(t['deadline'].astimezone(tz).date(), today)}")

    if payments:
        lines += ["", "💳 <b>Платежи</b>"]
        sums: dict[str, int] = {}
        for p in payments[:MAX_LIST]:
            m = p["money"]
            day = p["deadline"].astimezone(tz).date()
            when = relative_day(day, today) if day <= today + timedelta(days=1) else day.strftime("%d.%m")
            lines.append(f"• {when} — {esc(p['title'])}, {money(m['amount'], m.get('currency', 'RUB'))}")
            sums[m.get("currency", "RUB")] = sums.get(m.get("currency", "RUB"), 0) + m["amount"]
        lines.append(f"Итого: {totals(sums)}")

    if not tasks and not overdue and not payments:
        lines += ["", "Сегодня задач нет, пора начать готовиться к будущим задачам."]
        if upcoming:
            lines += ["", "<b>Ближайшее</b>"]
            for t in upcoming[:3]:
                lines.append(f"• {day_label(t['deadline'].astimezone(tz).date())} — {esc(t['title'])}")
    return "\n".join(lines)


# ------------------------------------------------------------------- ответы ИИ

AI_EXCERPT = 1500
_FENCE = re.compile(r"^\s*```")
_HEADING = re.compile(r"^\s{0,3}#{1,6}\s+")
_TASK = re.compile(r"^(\s*)[-*+]\s+\[([ xX])\]\s+")
_BULLET = re.compile(r"^(\s*)[-*+]\s+")
_LINK = re.compile(r"\[([^\]]+)\]\((\S+?)\)")
_MARKS = re.compile(r"(\*\*|__|~~|`)")


def plain(markdown: str) -> str:
    """Ответ ИИ — простым текстом: в Telegram он уходит без разметки, чтобы
    случайный символ в ответе не сломал сообщение."""
    out: list[str] = []
    for line in markdown.replace("\r", "").split("\n"):
        if _FENCE.match(line):
            continue
        line = _HEADING.sub("", line)
        task = _TASK.match(line)
        if task:
            line = task.group(1) + ("☑ " if task.group(2) in "xX" else "☐ ") + line[task.end():]
        else:
            line = _BULLET.sub(lambda m: m.group(1) + "• ", line)
        line = _LINK.sub(lambda m: f"{m.group(1)} ({m.group(2)})", line)
        out.append(_MARKS.sub("", line))
    return "\n".join(out).strip()


def excerpt(text: str, limit: int = AI_EXCERPT) -> tuple[str, bool]:
    """Начало ответа не длиннее limit знаков — по границе абзаца или строки."""
    if len(text) <= limit:
        return text, False
    cut = text[:limit]
    for mark in ("\n\n", "\n", " "):
        at = cut.rfind(mark)
        if at > limit // 2:
            return cut[:at].rstrip(), True
    return cut.rstrip(), True


def ai_ready(title: str, answer: dict[str, Any]) -> str:
    body, cut = excerpt(plain(answer.get("text") or ""))
    lines = ["🤖 <b>Ответ ИИ готов</b>", f"<b>{esc(title)}</b>", "", esc(body) + ("\n…" if cut else "")]
    if answer.get("finish") == "length":
        lines += ["", "⚠️ Ответ обрезан: модель упёрлась в предел длины."]
    model = answer.get("model") or ""
    lines += ["", f"<i>{esc(model)} · {'полностью — ' if cut else ''}в карточке задачи</i>"]
    return "\n".join(lines)


def ai_failed(title: str, error: str) -> str:
    return f"⚠️ <b>ИИ не ответил</b>\n<b>{esc(title)}</b>\n\n{esc(error)}"


HELP = (
    "Это бот forgetmenot. Он присылает напоминания о задачах и платежах, "
    "а по утрам — сводку на день.\n\n"
    "/summary — сводка на сегодня\n"
    "/stop — отключить уведомления\n\n"
    "Что присылать, меняется в приложении: Настройки → Telegram."
)

STRANGER = (
    "Это личный бот forgetmenot. Чтобы получать уведомления, откройте в приложении "
    "Настройки → Telegram → «Подключить» и перейдите по ссылке."
)

LINK_EXPIRED = "Ссылка устарела или уже использована. Откройте новую в приложении: Настройки → Telegram."
UNLINKED = "Уведомления отключены. Подключить снова — в приложении: Настройки → Telegram."


def linked(login: str) -> str:
    return (f"Готово: уведомления forgetmenot для <b>{esc(login)}</b> будут приходить сюда.\n\n{HELP}")
