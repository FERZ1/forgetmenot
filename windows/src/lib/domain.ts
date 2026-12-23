// Срезы списка, срочность, «отложить» и готовые сроки — повтор пакета
// domain телефона (Lists.kt, Urgency.kt) и сервера (urgency.py).

import { atLocal, dayOf, HOUR, MINUTE, timeOf } from "./time";
import { isOpen, type Item, type Status } from "./types";

// ------------------------------------------------------------------- срочность

/** От спокойного к просроченному. Порядок важен: по нему выбирается максимум. */
export const URGENCY = ["none", "calm", "soon", "pressing", "burning", "overdue"] as const;
export type Urgency = (typeof URGENCY)[number];

const rank = (u: Urgency) => URGENCY.indexOf(u);

export function byPercent(createdAt: number, deadlineAt: number, now: number): Urgency {
  const span = deadlineAt - createdAt;
  // Задачу завели уже после срока или ровно в него — считать нечего.
  if (span <= 0) return "burning";
  const done = (now - createdAt) / span;
  if (done < 0.5) return "calm";
  if (done < 0.75) return "soon";
  if (done < 0.9) return "pressing";
  return "burning";
}

export function byRemaining(deadlineAt: number, now: number): Urgency {
  const left = deadlineAt - now;
  if (left <= HOUR) return "burning";
  if (left <= 4 * HOUR) return "pressing";
  if (left <= 24 * HOUR) return "soon";
  return "calm";
}

/**
 * Итог — наиболее срочный из двух расчётов: у чистого процента дыра —
 * задача, созданная за двадцать минут до срока, стояла бы на нуле.
 */
export function urgencyOf(item: Item, now: number): Urgency {
  if (!isOpen(item) || item.deadlineAt === null) return "none";
  if (now >= item.deadlineAt) return "overdue";
  const a = byPercent(item.createdAt, item.deadlineAt, now);
  const b = byRemaining(item.deadlineAt, now);
  return rank(a) >= rank(b) ? a : b;
}

/** Доля пройденного времени 0..1 — полоса под сроком в карточке. */
export function progress(createdAt: number, deadlineAt: number, now: number): number {
  const span = deadlineAt - createdAt;
  if (span <= 0) return 1;
  return Math.min(1, Math.max(0, (now - createdAt) / span));
}

// ---------------------------------------------------------------------- списки

export type DayLabel = "yesterday" | "today" | "tomorrow" | "other";

export function dayLabel(day: number, today: number): DayLabel {
  if (day === today) return "today";
  if (day === today + 1) return "tomorrow";
  if (day === today - 1) return "yesterday";
  return "other";
}

/** planned становится active в 00:00 дня срока — переход однозначно даёт сам срок. */
export function effectiveStatus(item: Item, now: number): Status {
  if (item.status !== "planned" || item.deadlineAt === null) return item.status;
  return dayOf(item.deadlineAt) > dayOf(now) ? "planned" : "active";
}

const byDeadline = (a: Item, b: Item) => a.deadlineAt! - b.deadlineAt! || a.createdAt - b.createdAt;

function openTasks(items: Item[]): Item[] {
  return items.filter((i) => isOpen(i) && i.deadlineAt !== null).sort(byDeadline);
}

/** Заметки — открытое без срока; сервер без оплаты — не заметка, он в разделе «Серверы». */
function openNotes(items: Item[]): Item[] {
  return items
    .filter((i) => isOpen(i) && i.deadlineAt === null && i.server === null)
    .sort((a, b) => b.createdAt - a.createdAt || a.id.localeCompare(b.id));
}

export const NOTES_ON_TODAY = 3;
export const UPCOMING_ON_EMPTY_DAY = 5;
export const WEEK_DAYS = 7;

export interface TodayState {
  overdue: Item[];
  today: Item[];
  latestNotes: Item[];
  notesTotal: number;
  upcoming: Item[];
  isEmptyDay: boolean;
}

/**
 * «Сегодня»: просроченное сверху и не исчезает, пока его не закроют; дальше
 * сегодняшнее по времени; в конце — три последние заметки. На пустой день —
 * ближайшее из будущего: под «Сегодня задач нет» должно быть, к чему готовиться.
 */
export function today(items: Item[], now: number): TodayState {
  const tasks = openTasks(items);
  const todayDay = dayOf(now);
  const overdue = tasks.filter((i) => i.deadlineAt! <= now);
  const todays = tasks.filter((i) => i.deadlineAt! > now && dayOf(i.deadlineAt!) === todayDay);
  const future = tasks.filter((i) => dayOf(i.deadlineAt!) > todayDay);
  const notes = openNotes(items);
  return {
    overdue,
    today: todays,
    latestNotes: notes.slice(0, NOTES_ON_TODAY),
    notesTotal: notes.length,
    upcoming: future.slice(0, UPCOMING_ON_EMPTY_DAY),
    isEmptyDay: overdue.length === 0 && todays.length === 0,
  };
}

export interface DaySection {
  day: number;
  items: Item[];
}

export interface AllState {
  overdue: Item[];
  days: DaySection[];
  notes: Item[];
}

/** Просроченное и по дням: `days` дней начиная с сегодняшнего (без ограничения — всё). */
export function byDays(items: Item[], now: number, days?: number): AllState {
  const tasks = openTasks(items);
  const todayDay = dayOf(now);
  const lastDay = days === undefined ? Infinity : todayDay + days - 1;
  const overdue = tasks.filter((i) => i.deadlineAt! <= now);
  const sections: DaySection[] = [];
  for (const item of tasks) {
    if (item.deadlineAt! <= now) continue;
    const day = dayOf(item.deadlineAt!);
    if (day > lastDay) continue;
    const last = sections[sections.length - 1];
    if (last && last.day === day) last.items.push(item);
    else sections.push({ day, items: [item] });
  }
  return { overdue, days: sections, notes: openNotes(items) };
}

export const notes = (items: Item[]) => openNotes(items);

/** Выполненные и отменённые: свежие сверху. Отключённые серверы — в своём разделе. */
export function archive(items: Item[]): Item[] {
  return items
    .filter((i) => i.deletedAt === null && !isOpen(i) && i.server === null)
    .sort((a, b) => (b.completedAt ?? b.updatedAt) - (a.completedAt ?? a.updatedAt) || a.id.localeCompare(b.id));
}

/** Корзина: удалённые недавно — сверху. */
export function trash(items: Item[]): Item[] {
  return items.filter((i) => i.deletedAt !== null).sort((a, b) => b.deletedAt! - a.deletedAt! || a.id.localeCompare(b.id));
}

// ----------------------------------------------------------------- остаток

export function remaining(from: number, to: number): { days: number; hours: number; minutes: number } {
  const total = Math.max(0, Math.floor((to - from) / MINUTE));
  return { days: Math.floor(total / (24 * 60)), hours: Math.floor(total / 60) % 24, minutes: total % 60 };
}

// ------------------------------------------------------------- готовые сроки

/** Сегодня 18:00 — пока до него не меньше четверти часа. */
export function todayEvening(now: number): number | null {
  const candidate = atLocal(dayOf(now), 18, 0);
  return candidate - now >= 15 * MINUTE ? candidate : null;
}

export function tomorrowMorning(now: number): number {
  return atLocal(dayOf(now) + 1, 10, 0);
}

/** По умолчанию новая запись — задача на сегодняшний вечер, а если вечер прошёл — на завтрашнее утро. */
export function defaultWhen(now: number): number {
  return todayEvening(now) ?? tomorrowMorning(now);
}

/** «Отложить»: на день позже, но не раньше завтрашнего дня, время суток то же. */
export function postponeByDay(deadline: number, now: number): number {
  const base = Math.max(dayOf(deadline), dayOf(now));
  const { h, m } = timeOf(deadline);
  return atLocal(base + 1, h, m);
}

// ------------------------------------------------------------- напоминания

export const DEFAULT_OFFSETS = [60, 15, 0];
export const SNOOZE_CHOICES = [10, 30, 60];
/** Варианты в редакторе: день, 3 часа, час, 30 минут, 15 минут, 5 минут, в срок. */
export const EDITOR_CHOICES = [24 * 60, 3 * 60, 60, 30, 15, 5, 0];

export function cleanOffsets(offsets: number[]): number[] {
  return [...new Set(offsets.filter((o) => o >= 0 && o <= 60 * 24 * 30))].sort((a, b) => b - a).slice(0, 10);
}

/** «На завтра» (0.10.0): завтрашний день — в то же время суток, что и срок. */
export function toTomorrow(deadline: number, now: number): number {
  const { h, m } = timeOf(deadline);
  return atLocal(dayOf(now) + 1, h, m);
}

/** Закреплённые открытые записи (0.10.0): по сроку, без срока — в конце, дальше по названию. */
export function pinnedOpen(items: Item[]): Item[] {
  return items
    .filter((i) => i.pinned && isOpen(i))
    .sort((a, b) => (a.deadlineAt ?? Infinity) - (b.deadlineAt ?? Infinity) || a.title.localeCompare(b.title));
}

/** Всё, кроме закреплённых открытых: они уже наверху. */
export function unpinned(items: Item[]): Item[] {
  return items.filter((i) => !(i.pinned && isOpen(i)));
}
