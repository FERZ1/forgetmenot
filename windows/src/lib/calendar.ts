// Дни календаря: недели с понедельника, месяцы целыми неделями. Дни — номера
// московских дней от 1970-01-01 (lib/time.ts), поэтому сравниваются как числа.

import * as F from "./format";
import { atLocal, DAY, dayAsDate, dayOf } from "./time";

export type CalendarView = "day" | "week" | "month";

/** Понедельник недели, где лежит день (1 января 1970 — четверг). */
export function mondayOf(day: number): number {
  return day - ((((day + 3) % 7) + 7) % 7);
}

export function monthStart(day: number): number {
  const d = dayAsDate(day);
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), 1) / DAY;
}

export function monthLength(day: number): number {
  const d = dayAsDate(day);
  return new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 0)).getUTCDate();
}

/** Тот же день месяца в соседнем месяце (31-е в коротком — последний день). */
export function shiftMonth(day: number, delta: number): number {
  const d = dayAsDate(day);
  const first = Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + delta, 1) / DAY;
  return first + Math.min(d.getUTCDate(), monthLength(first)) - 1;
}

/** Какие дни видны: месяц — целыми неделями. */
export function visibleRange(view: CalendarView, day: number): { from: number; to: number } {
  if (view === "day") return { from: day, to: day };
  if (view === "week") return { from: mondayOf(day), to: mondayOf(day) + 6 };
  const first = monthStart(day);
  return { from: mondayOf(first), to: mondayOf(first + monthLength(first) - 1) + 6 };
}

export function weekTitle(monday: number): string {
  const a = dayAsDate(monday);
  const b = dayAsDate(monday + 6);
  return a.getUTCMonth() === b.getUTCMonth()
    ? `${a.getUTCDate()}–${F.longDate(monday + 6)}`
    : `${F.longDate(monday)} – ${F.longDate(monday + 6)}`;
}

/** Новая запись на выбранный день: сегодня — как обычно, другой день — на 10:00. */
export function defaultOnDay(day: number, now: number, fallback: number): number {
  return day > dayOf(now) ? atLocal(day, 10, 0) : fallback;
}
