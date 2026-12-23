// Те же случаи, что у телефона (MoneyTest.kt) и платёжного бота (utils.py).

import { describe, expect, it } from "vitest";
import * as M from "./money";
import { DAY, fromLocalInput } from "./time";
import type { Item, Money, Repeat, Status } from "./types";

function msk(text: string): number {
  const ms = fromLocalInput(text);
  if (ms === null) throw new Error(text);
  return ms;
}

const NOW = msk("2026-12-21T12:00"); // понедельник

function rec(id: string, extra: Partial<Item>): Item {
  return {
    id,
    title: id,
    body: "",
    deadlineAt: null,
    status: "planned" as Status,
    priority: "normal",
    reminders: [],
    createdAt: NOW - 40 * DAY,
    updatedAt: NOW - 40 * DAY,
    completedAt: null,
    deletedAt: null,
    snoozeAt: null,
    categoryIds: [],
    tags: [],
    checklist: [],
    attachments: [],
    repeat: null,
    history: [],
    money: null,
    alert: "ring",
    ai: null,
    aiResult: null,
    server: null,
    pinned: false,
    ...extra,
  };
}

const rub = (amount: number, category: Money["category"] = "other", of: string | null = null): Money => ({
  amount,
  currency: "RUB",
  category,
  of,
});
const monthly = (anchor: number): Repeat => ({ freq: "month", every: 1, days: [], anchor });

describe("суммы как в боте", () => {
  it("разбор", () => {
    expect(M.parseAmount("899")).toEqual({ amount: 89900, currency: "RUB" });
    expect(M.parseAmount("1 290,50")).toEqual({ amount: 129050, currency: "RUB" });
    expect(M.parseAmount("$5.99")).toEqual({ amount: 599, currency: "USD" });
    expect(M.parseAmount("10 евро")).toEqual({ amount: 1000, currency: "EUR" });
    for (const bad of ["", "-500", "0", "99999999999", "много"]) expect(M.parseAmount(bad)).toBeNull();
  });

  it("подписи", () => {
    expect(M.formatMoney(59000)).toBe("590\u00a0₽");
    expect(M.formatMoney(129050)).toBe("1\u00a0290,50\u00a0₽");
    expect(M.formatTotals({ RUB: 59000, USD: 599 })).toBe("590\u00a0₽ + 5,99\u00a0$");
    expect(M.formatTotals({})).toBe("0\u00a0₽");
    expect(M.amountInput(129050)).toBe("1290,50");
    expect(M.amountInput(59000)).toBe("590");
  });

  it("в месяц ≈", () => {
    const anchor = NOW;
    expect(M.monthlyEquivalent(1200, { freq: "year", every: 1, days: [], anchor })).toBe(100);
    expect(M.monthlyEquivalent(1200, { freq: "week", every: 1, days: [1], anchor })).toBe(5200);
    expect(M.monthlyEquivalent(1200, { freq: "month", every: 3, days: [], anchor })).toBe(400);
    expect(M.monthlyEquivalent(1200, null)).toBe(0);
  });
});

describe("экран «Платежи» и итоги", () => {
  const vps = rec("vps", { deadlineAt: msk("2026-12-24T10:00"), money: rub(59000, "server"), repeat: monthly(msk("2026-11-24T10:00")) });
  const late = rec("late", { deadlineAt: msk("2026-12-19T10:00"), money: rub(50000) });
  const today = rec("today", { deadlineAt: msk("2026-12-21T10:00"), money: rub(10000, "sub") });
  const far = rec("far", { deadlineAt: msk("2027-03-01T10:00"), money: rub(129000, "domain") });
  const task = rec("task", { deadlineAt: msk("2026-12-22T10:00") });
  const paid = rec("paid", { status: "done", completedAt: msk("2026-12-02T10:00"), money: rub(59000, "server", "vps") });
  const taxi = rec("taxi", { status: "done", completedAt: msk("2026-12-20T20:00"), money: rub(45050) });
  const old = rec("old", { status: "done", completedAt: msk("2026-11-15T10:00"), money: rub(30000) });
  const trashed = rec("trashed", { status: "done", completedAt: msk("2026-12-10T10:00"), money: rub(99900), deletedAt: NOW });
  const items = [vps, late, today, far, task, paid, taxi, old, trashed];

  it("просроченные, ближайшие, позже", () => {
    const o = M.overview(items, NOW);
    expect(o.overdue.map((i) => i.id)).toEqual(["late"]);
    expect(o.soon.map((i) => i.id)).toEqual(["today", "vps"]);
    expect(o.later.map((i) => i.id)).toEqual(["far"]);
    expect(o.soonTotal).toEqual({ RUB: 69000 });
    expect(o.overdueTotal).toEqual({ RUB: 50000 });
    expect(o.monthly).toEqual({ RUB: 59000 });
  });

  it("итоги месяца", () => {
    const s = M.monthStats(items, NOW, [{ itemId: "vps", at: msk("2026-12-31T10:00") }, { itemId: "task", at: msk("2026-12-29T10:00") }]);
    expect(s.spent).toEqual({ RUB: 59000 + 45050 });
    expect(s.byCategory).toEqual([["server", { RUB: 59000 }], ["other", { RUB: 45050 }]]);
    // Сегодняшний, VPS 24-го и ещё раз 31-го; просроченный и мартовский — нет.
    expect(s.left).toEqual({ RUB: 10000 + 59000 + 59000 });
    expect(s.previous).toEqual({ RUB: 30000 });
  });

  it("траты и оплаты платежа", () => {
    expect(M.expenses(items).map((i) => i.id)).toEqual(["taxi", "paid", "old"]);
    expect(M.paidFor(items, "vps").map((i) => i.id)).toEqual(["paid"]);
  });
});
