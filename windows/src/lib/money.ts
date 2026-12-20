// Платежи и траты (этап 6) — то же, что в платёжном боте: суммы, итоги месяца,
// «в месяц ≈». Платёж — открытая запись с суммой и сроком, трата — выполненная
// запись с суммой. Те же правила — на телефоне (domain/Money.kt).

import { atLocal, dayAsDate, dayOf, DAY } from "./time";
import type { Currency, Item, Money, Repeat, SpendCategory } from "./types";
import { isOpen } from "./types";

export const MAX_AMOUNT = 100_000_000_00;
const SIGN: Record<Currency, string> = { RUB: "₽", USD: "$", EUR: "€" };
export const CATEGORY_EMOJI: Record<SpendCategory, string> = {
  sub: "📺",
  server: "🖥",
  domain: "🌐",
  telecom: "📱",
  service: "🛠",
  home: "🏠",
  other: "📦",
};
/** Напоминания о платеже — как в боте: за 3 дня, за день и в день. */
export const PAYMENT_OFFSETS = [3 * 1440, 1440, 0];
/** Варианты в редакторе для платежа: за неделю, за 3 дня, за день, в день. */
export const PAYMENT_CHOICES = [7 * 1440, 3 * 1440, 1440, 0];
export const UPCOMING_DAYS = 30;

/** «899», «1 290,50», «$5.99», «10 евро» → сумма в копейках и валюта. Как в боте (utils.parse_amount). */
export function parseAmount(text: string): { amount: number; currency: Currency } | null {
  const s = text.trim().toLowerCase().replace(/\u00a0/g, " ");
  if (!s || /^[^\d]*[-\u2212\u2013]\s*\d/.test(s)) return null;
  let currency: Currency = "RUB";
  if (s.includes("$") || s.includes("usd") || s.includes("долл")) currency = "USD";
  else if (s.includes("€") || s.includes("eur") || s.includes("евро")) currency = "EUR";
  const m = /\d[\d ]*(?:[.,]\d{1,2})?/.exec(s);
  if (!m) return null;
  const amount = Math.round(Number(m[0].replace(/ /g, "").replace(",", ".")) * 100);
  if (!Number.isFinite(amount) || amount <= 0 || amount > MAX_AMOUNT) return null;
  return { amount, currency };
}

/** Сумма для поля ввода: «1290,50», «590». */
export function amountInput(amount: number): string {
  const whole = Math.floor(amount / 100);
  const frac = amount % 100;
  return frac ? `${whole},${String(frac).padStart(2, "0")}` : String(whole);
}

/** «1 290,50 ₽» — как в боте. */
export function formatMoney(amount: number, currency: Currency = "RUB"): string {
  const whole = Math.floor(Math.abs(amount) / 100);
  const frac = Math.abs(amount) % 100;
  let s = String(whole).replace(/\B(?=(\d{3})+(?!\d))/g, "\u00a0");
  if (frac) s += `,${String(frac).padStart(2, "0")}`;
  return `${amount < 0 ? "−" : ""}${s}\u00a0${SIGN[currency] ?? currency}`;
}

export type Totals = Partial<Record<Currency, number>>;

/** «1 290 ₽ + 5,99 $». */
export function formatTotals(totals: Totals): string {
  const parts = (Object.keys(totals) as Currency[])
    .sort()
    .filter((c) => (totals[c] ?? 0) !== 0)
    .map((c) => formatMoney(totals[c] ?? 0, c));
  return parts.length ? parts.join(" + ") : formatMoney(0);
}

export function add(totals: Totals, money: Pick<Money, "amount" | "currency">, times = 1): Totals {
  return { ...totals, [money.currency]: (totals[money.currency] ?? 0) + money.amount * times };
}

export const isPayment = (i: Item) => i.money !== null && isOpen(i) && i.deadlineAt !== null;
export const isExpense = (i: Item) => i.money !== null && i.deletedAt === null && i.status === "done";

/** Сколько регулярный платёж стоит в месяц: неделя — ×52/12, год — /12, шаг «раз в N» — делит. */
export function monthlyEquivalent(amount: number, repeat: Repeat | null): number {
  if (!repeat) return 0;
  const every = Math.max(1, repeat.every);
  switch (repeat.freq) {
    case "day":
      return Math.round((amount * 365) / 12 / every);
    case "week":
      return Math.round((amount * 52 * Math.max(1, repeat.days.length)) / 12 / every);
    case "month":
      return Math.round(amount / every);
    case "year":
      return Math.round(amount / 12 / every);
  }
}

/** Месяц по Москве: первый день и первый день следующего — номера дней. */
export function monthOf(ms: number): { start: number; end: number } {
  const d = dayAsDate(dayOf(ms));
  const start = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), 1) / DAY;
  const end = Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 1) / DAY;
  return { start, end };
}

export interface Overview {
  overdue: Item[];
  soon: Item[];
  later: Item[];
  overdueTotal: Totals;
  soonTotal: Totals;
  /** Регулярно в месяц ≈. */
  monthly: Totals;
}

/** Экран «Платежи»: просроченные, ближайшие 30 дней с итогом, остальные. */
export function overview(items: Item[], now: number): Overview {
  const payments = items.filter(isPayment).sort((a, b) => (a.deadlineAt ?? 0) - (b.deadlineAt ?? 0));
  const today = dayOf(now);
  const out: Overview = { overdue: [], soon: [], later: [], overdueTotal: {}, soonTotal: {}, monthly: {} };
  for (const p of payments) {
    const money = p.money!;
    const day = dayOf(p.deadlineAt!);
    if (p.deadlineAt! < now && day < today) {
      out.overdue.push(p);
      out.overdueTotal = add(out.overdueTotal, money);
    } else if (day < today + UPCOMING_DAYS) {
      out.soon.push(p);
      out.soonTotal = add(out.soonTotal, money);
    } else {
      out.later.push(p);
    }
    const monthly = monthlyEquivalent(money.amount, p.repeat);
    if (monthly) out.monthly = add(out.monthly, { amount: monthly, currency: money.currency });
  }
  return out;
}

export interface MonthStats {
  spent: Totals;
  byCategory: [SpendCategory, Totals][];
  /** Осталось оплатить до конца месяца — с этого дня. */
  left: Totals;
  previous: Totals;
}

/** Итоги месяца, как «📊 Итоги» в боте. repeats — следующие разы повторяющихся
 *  записей до конца месяца (их считает ядро, как для календаря). */
export function monthStats(items: Item[], now: number, repeats: { itemId: string; at: number }[] = []): MonthStats {
  const { start, end } = monthOf(now);
  const previous = monthOf(atLocal(start - 1, 12, 0));
  const today = dayOf(now);
  const stats: MonthStats = { spent: {}, byCategory: [], left: {}, previous: {} };
  const byCategory = new Map<SpendCategory, Totals>();
  for (const e of items.filter(isExpense)) {
    const day = dayOf(e.completedAt ?? e.updatedAt);
    const money = e.money!;
    if (day >= start && day < end) {
      stats.spent = add(stats.spent, money);
      byCategory.set(money.category, add(byCategory.get(money.category) ?? {}, money));
    } else if (day >= previous.start && day < previous.end) {
      stats.previous = add(stats.previous, money);
    }
  }
  const order = ["sub", "server", "domain", "telecom", "service", "home", "other"];
  stats.byCategory = [...byCategory.entries()].sort((a, b) => order.indexOf(a[0]) - order.indexOf(b[0]));
  const payments = new Map(items.filter(isPayment).map((p) => [p.id, p]));
  for (const p of payments.values()) {
    const day = dayOf(p.deadlineAt!);
    if (day >= today && day < end) stats.left = add(stats.left, p.money!);
  }
  for (const r of repeats) {
    const p = payments.get(r.itemId);
    const day = dayOf(r.at);
    if (p && day >= today && day < end) stats.left = add(stats.left, p.money!);
  }
  return stats;
}

/** Траты — новые сверху. */
export function expenses(items: Item[]): Item[] {
  return items.filter(isExpense).sort((a, b) => (b.completedAt ?? 0) - (a.completedAt ?? 0));
}

/** Оплаты одного платежа — для его карточки. */
export function paidFor(items: Item[], paymentId: string): Item[] {
  return expenses(items).filter((e) => e.money?.of === paymentId);
}
