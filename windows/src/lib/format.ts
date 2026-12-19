// Подписи времени и сроков так, как их читает человек: «14:00», «вчера 18:00»,
// «17 дек · 12:00» — повтор Format.kt телефона.

import { dayLabel, remaining } from "./domain";
import { locale, plural, t } from "./i18n";
import { dayAsDate, dayOf, hhmm } from "./time";
import type { HistoryEntry, Priority, Repeat, Status } from "./types";

export const time = hhmm;

/** «17 дек» — без точки сокращения, как на телефоне. */
export function shortDate(day: number): string {
  const d = dayAsDate(day);
  const month = new Intl.DateTimeFormat(locale(), { month: "short", timeZone: "UTC" }).format(d).replace(/\.$/, "");
  return `${d.getUTCDate()} ${month}`;
}

/** «17 декабря». */
export function longDate(day: number): string {
  return new Intl.DateTimeFormat(locale(), { day: "numeric", month: "long", timeZone: "UTC" }).format(dayAsDate(day));
}

/** «понедельник, 14 декабря». */
export function weekdayDate(day: number): string {
  const weekday = new Intl.DateTimeFormat(locale(), { weekday: "long", timeZone: "UTC" }).format(dayAsDate(day));
  return t("weekday_date", weekday, longDate(day));
}

/** Заголовок раздела: «Сегодня», «Завтра», «пятница, 18 декабря». */
export function dayTitle(day: number, today: number): string {
  switch (dayLabel(day, today)) {
    case "today":
      return t("day_today");
    case "tomorrow":
      return t("day_tomorrow");
    case "yesterday":
      return t("day_yesterday");
    default:
      return weekdayDate(day);
  }
}

/** Срок в строке списка: сегодня — просто время, остальное — с днём. */
export function deadline(ms: number, now: number): string {
  const day = dayOf(ms);
  const tm = hhmm(ms);
  switch (dayLabel(day, dayOf(now))) {
    case "today":
      return tm;
    case "tomorrow":
      return t("deadline_tomorrow", tm);
    case "yesterday":
      return t("deadline_yesterday", tm);
    default:
      return t("deadline_other", shortDate(day), tm);
  }
}

/** Срок в карточке: «Срок сегодня 14:00», «Срок 17 декабря, 12:00». */
export function deadlineLong(ms: number, now: number): string {
  const day = dayOf(ms);
  const tm = hhmm(ms);
  switch (dayLabel(day, dayOf(now))) {
    case "today":
      return t("card_deadline_today", tm);
    case "tomorrow":
      return t("card_deadline_tomorrow", tm);
    case "yesterday":
      return t("card_deadline_yesterday", tm);
    default:
      return t("card_deadline_other", longDate(day), tm);
  }
}

function duration(from: number, to: number): string {
  const r = remaining(from, to);
  if (r.days > 0) return t("dur_days_hours", r.days, r.hours);
  if (r.hours > 0) return t("dur_hours_minutes", r.hours, r.minutes);
  return t("dur_minutes", r.minutes);
}

/** «осталось 2 ч 9 мин» или «просрочено на 3 ч 5 мин». */
export function remainingText(deadlineMs: number, now: number): string {
  return now < deadlineMs ? t("remaining_left", duration(now, deadlineMs)) : t("remaining_overdue", duration(deadlineMs, now));
}

/** «1 ч», «15 мин», «1 дн». */
export function offsetLabel(minutes: number): string {
  if (minutes >= 24 * 60 && minutes % (24 * 60) === 0) return t("unit_days", minutes / (24 * 60));
  if (minutes >= 60 && minutes % 60 === 0) return t("unit_hours", minutes / 60);
  return t("unit_minutes", minutes);
}

/** «за 1 ч», «в срок». */
export function reminder(offset: number): string {
  return offset === 0 ? t("reminder_at_deadline") : t("reminder_before", offsetLabel(offset));
}

export function priority(p: Priority): string {
  return t(`priority_${p}` as const);
}

export function status(s: Status): string {
  return t(`status_${s}` as const);
}

/** Короткие имена дней недели с понедельника: «пн», «вт»… */
export function weekdayShort(): string[] {
  // 5 января 1970 — понедельник.
  const format = new Intl.DateTimeFormat(locale(), { weekday: "short", timeZone: "UTC" });
  return Array.from({ length: 7 }, (_, i) => format.format(new Date(Date.UTC(1970, 0, 5 + i))).replace(/\.$/, ""));
}

const WEEKDAYS = [1, 2, 3, 4, 5];

/** Повтор словами: «каждый день», «раз в 2 недели: пн, пт», «каждый месяц, 15-го числа». */
export function repeatText(rule: Repeat): string {
  const anchorDay = dayAsDate(dayOf(rule.anchor));
  switch (rule.freq) {
    case "day":
      return rule.every === 1 ? t("repeat_day_every") : plural("repeat_days", rule.every);
    case "week": {
      if (rule.every === 1 && rule.days.join() === WEEKDAYS.join()) return t("repeat_weekdays_text");
      const names = weekdayShort();
      const days = rule.days.map((d) => names[d - 1]).join(", ");
      const head = rule.every === 1 ? t("repeat_week_every") : plural("repeat_weeks", rule.every);
      return t("repeat_on_days", head, days);
    }
    case "month": {
      const head = rule.every === 1 ? t("repeat_month_every") : plural("repeat_months", rule.every);
      return t("repeat_on_month_day", head, anchorDay.getUTCDate());
    }
    case "year": {
      const head = rule.every === 1 ? t("repeat_year_every") : plural("repeat_years", rule.every);
      return t("repeat_on_date", head, longDate(dayOf(rule.anchor)));
    }
  }
}

/** Строка истории: «пн, 21 декабря — сделано 21 дек, 08:40» или «— пропущено». */
export function historyLine(entry: HistoryEntry): { day: string; what: string } {
  const day = weekdayDate(dayOf(entry.at));
  const what = entry.done ? t("history_done", `${shortDate(dayOf(entry.when))}, ${time(entry.when)}`) : t("history_missed");
  return { day, what };
}
