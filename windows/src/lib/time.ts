// Время. Все сроки — по Москве (решение из спецификации). В Москве нет
// перевода часов, поэтому московское время — это UTC плюс три часа ровно,
// какой бы пояс ни стоял на самом компьютере.

export const MINUTE = 60_000;
export const HOUR = 60 * MINUTE;
export const DAY = 24 * HOUR;
export const MSK_OFFSET = 3 * HOUR;

/** Номер московского дня от 1970-01-01 — даты сравниваются как числа. */
export function dayOf(ms: number): number {
  return Math.floor((ms + MSK_OFFSET) / DAY);
}

/** Часы и минуты по Москве. */
export function timeOf(ms: number): { h: number; m: number } {
  const minutes = Math.floor(((ms + MSK_OFFSET) % DAY + DAY) % DAY / MINUTE);
  return { h: Math.floor(minutes / 60), m: minutes % 60 };
}

/** Момент по московскому дню и времени. */
export function atLocal(day: number, h: number, m: number): number {
  return day * DAY + h * HOUR + m * MINUTE - MSK_OFFSET;
}

/** День как дата UTC — чтобы Intl подписал его без сдвига пояса. */
export function dayAsDate(day: number): Date {
  return new Date(day * DAY);
}

export function pad2(n: number): string {
  return n < 10 ? `0${n}` : String(n);
}

/** «14:05». */
export function hhmm(ms: number): string {
  const { h, m } = timeOf(ms);
  return `${pad2(h)}:${pad2(m)}`;
}

/** Значение для <input type="datetime-local">: «2026-12-18T14:00» по Москве. */
export function toLocalInput(ms: number): string {
  const d = dayAsDate(dayOf(ms));
  const { h, m } = timeOf(ms);
  return `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}T${pad2(h)}:${pad2(m)}`;
}

/** Обратно: строку из <input type="datetime-local"> читаем как московское время. */
export function fromLocalInput(value: string): number | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/.exec(value);
  if (!match) return null;
  const [, y, mo, d, h, mi] = match.map(Number);
  return Date.UTC(y, mo - 1, d, h, mi) - MSK_OFFSET;
}

/** «23:00» → минуты от полуночи. */
export function parseHHMM(value: string): number | null {
  const match = /^(\d{1,2}):(\d{2})/.exec(value);
  if (!match) return null;
  const h = Number(match[1]);
  const m = Number(match[2]);
  return h < 24 && m < 60 ? h * 60 + m : null;
}
