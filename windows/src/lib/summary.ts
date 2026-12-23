// Сводка справа в главном окне (0.10.0), пока запись не выбрана: день, ближайшее,
// платежи и завтра. Считается здесь, чтобы её можно было проверить без экрана.

import { add, isPayment, overview, type Totals } from "./money";
import { dayOf } from "./time";
import { isOpen, type Item } from "./types";

export const NEXT_LIMIT = 5;
export const PAYMENTS_LIMIT = 3;
export const TOMORROW_LIMIT = 3;

export interface Summary {
  /** Сделано сегодня — и сколько всего было на сегодня (сделанное плюс оставшееся). */
  doneToday: number;
  totalToday: number;
  /** Просроченные задачи и платежи. */
  overdue: number;
  /** Ближайшие сроки начиная с этой минуты. */
  next: Item[];
  /** Платежи: просроченные и ближайшие 30 дней — первые несколько и сумма. */
  payments: Item[];
  paymentsTotal: Totals;
  paymentsCount: number;
  /** Завтра: задачи и платежи отдельно, и первые несколько. */
  tomorrowTasks: number;
  tomorrowPayments: number;
  tomorrow: Item[];
}

const byDeadline = (a: Item, b: Item) => a.deadlineAt! - b.deadlineAt! || a.title.localeCompare(b.title);

export function summary(items: Item[], now: number): Summary {
  const today = dayOf(now);
  const open = items.filter((i) => isOpen(i) && i.deadlineAt !== null);
  const dueToday = open.filter((i) => dayOf(i.deadlineAt!) === today);
  // Сделанное сегодня: закрытые сегодня записи (траты от «Оплачено» — не дела) и
  // сегодняшние «сделано» в истории повторов — запись при этом уже на следующем разе.
  const closedToday = items.filter(
    (i) => i.deletedAt === null && i.status === "done" && i.completedAt !== null && dayOf(i.completedAt) === today && !i.money?.of,
  ).length;
  const repeatsToday = items.reduce((n, i) => n + i.history.filter((h) => h.done && dayOf(h.when) === today).length, 0);
  const doneToday = closedToday + repeatsToday;

  const money = overview(items, now);
  const soonPayments = [...money.overdue, ...money.soon];
  let paymentsTotal: Totals = {};
  for (const p of soonPayments) paymentsTotal = add(paymentsTotal, p.money!);

  const tomorrowItems = open.filter((i) => dayOf(i.deadlineAt!) === today + 1).sort(byDeadline);
  const tomorrowPayments = tomorrowItems.filter(isPayment).length;

  return {
    doneToday,
    totalToday: doneToday + dueToday.length,
    overdue: open.filter((i) => i.deadlineAt! <= now).length,
    next: open.filter((i) => i.deadlineAt! > now).sort(byDeadline).slice(0, NEXT_LIMIT),
    payments: soonPayments.slice(0, PAYMENTS_LIMIT),
    paymentsTotal,
    paymentsCount: soonPayments.length,
    tomorrowTasks: tomorrowItems.length - tomorrowPayments,
    tomorrowPayments,
    tomorrow: tomorrowItems.slice(0, TOMORROW_LIMIT),
  };
}
