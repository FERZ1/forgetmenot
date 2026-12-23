import { describe, expect, it } from "vitest";
import { summary } from "./summary";
import { fromLocalInput, HOUR } from "./time";
import type { Item } from "./types";

function msk(text: string): number {
  const ms = fromLocalInput(text);
  if (ms === null) throw new Error(text);
  return ms;
}

const NOW = msk("2026-12-14T11:50");

function item(id: string, deadline: string | null, extra: Partial<Item> = {}): Item {
  return {
    id,
    title: id,
    body: "",
    deadlineAt: deadline === null ? null : msk(deadline),
    status: "planned",
    priority: "normal",
    reminders: [],
    createdAt: NOW - 48 * HOUR,
    updatedAt: NOW - 48 * HOUR,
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

const rub = (amount: number, of: string | null = null) => ({ amount, currency: "RUB" as const, category: "other" as const, of });

describe("сводка справа", () => {
  const items = [
    item("утром", "2026-12-14T09:00"), // просрочено сегодня
    item("вчера", "2026-12-13T18:00"),
    item("днём", "2026-12-14T15:00"),
    item("вечером", "2026-12-14T20:00"),
    item("сделано", "2026-12-14T10:00", { status: "done", completedAt: msk("2026-12-14T10:05") }),
    item("трата", null, { status: "done", completedAt: msk("2026-12-14T09:00"), money: rub(500, "pay") }),
    item("повтор", "2026-12-15T08:00", { history: [{ at: msk("2026-12-14T08:00"), done: true, when: msk("2026-12-14T08:10") }] }),
    item("завтра", "2026-12-15T10:00"),
    item("хостинг", "2026-12-15T12:00", { money: rub(39000), alert: "quiet" }),
    item("домен", "2026-12-20T12:00", { money: rub(129000), alert: "quiet" }),
    item("заметка", null),
    item("в корзине", "2026-12-14T16:00", { deletedAt: NOW - HOUR }),
  ];
  const s = summary(items, NOW);

  it("день: сделано сегодня из всего на сегодня", () => {
    // Сделано: закрытая сегодня и раз повтора; трата не считается.
    expect(s.doneToday).toBe(2);
    // На сегодня: сделанное + утреннее, дневное и вечернее.
    expect(s.totalToday).toBe(5);
  });

  it("просроченные и ближайшее", () => {
    expect(s.overdue).toBe(2);
    expect(s.next.map((i) => i.id)).toEqual(["днём", "вечером", "повтор", "завтра", "хостинг"]);
  });

  it("платежи и завтра", () => {
    expect(s.payments.map((i) => i.id)).toEqual(["хостинг", "домен"]);
    expect(s.paymentsTotal).toEqual({ RUB: 168000 });
    expect(s.paymentsCount).toBe(2);
    expect([s.tomorrowTasks, s.tomorrowPayments]).toEqual([2, 1]);
    expect(s.tomorrow.map((i) => i.id)).toEqual(["повтор", "завтра", "хостинг"]);
  });

  it("пустой день", () => {
    const empty = summary([], NOW);
    expect([empty.doneToday, empty.totalToday, empty.overdue, empty.next.length, empty.paymentsCount]).toEqual([0, 0, 0, 0, 0]);
  });
});
