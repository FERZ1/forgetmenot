// Подписи времени и сроков так, как их читает человек: «14:00», «вчера 18:00»,
// «17 дек · 12:00» — повтор Format.kt телефона.

import { dayLabel, remaining } from "./domain";
import { locale, t } from "./i18n";
import { dayAsDate, dayOf, hhmm } from "./time";
import type { Priority, Status } from "./types";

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
