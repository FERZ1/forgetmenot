import { describe, expect, it } from "vitest";
import { defaultOnDay, mondayOf, shiftMonth, visibleRange } from "./calendar";
import { repeatText } from "./format";
import { setLanguage } from "./i18n";
import { atLocal, dayOf } from "./time";

// 21 декабря 2026 — понедельник.
const MON = Date.UTC(2026, 11, 21) / 86_400_000;

describe("календарь", () => {
  it("неделя начинается с понедельника", () => {
    expect(mondayOf(MON)).toBe(MON);
    expect(mondayOf(MON + 6)).toBe(MON);
    expect(mondayOf(MON + 7)).toBe(MON + 7);
  });

  it("месяц виден целыми неделями", () => {
    const { from, to } = visibleRange("month", MON);
    // Декабрь 2026: 1-е — вторник, 31-е — четверг.
    expect(from).toBe(mondayOf(MON - 20));
    expect((to - from + 1) % 7).toBe(0);
    expect(to).toBe(MON + 13);
  });

  it("31-е в коротком месяце — последний день", () => {
    const jan31 = Date.UTC(2027, 0, 31) / 86_400_000;
    expect(shiftMonth(jan31, 1)).toBe(Date.UTC(2027, 1, 28) / 86_400_000);
    expect(shiftMonth(jan31, -1)).toBe(Date.UTC(2026, 11, 31) / 86_400_000);
  });

  it("новая запись на будущий день — на 10:00, на сегодня — как обычно", () => {
    const now = atLocal(MON, 12, 0);
    expect(defaultOnDay(MON + 3, now, 42)).toBe(atLocal(MON + 3, 10, 0));
    expect(defaultOnDay(MON, now, 42)).toBe(42);
    expect(dayOf(defaultOnDay(MON + 1, now, 0))).toBe(MON + 1);
  });
});

describe("повтор словами", () => {
  setLanguage("ru");
  const anchor = atLocal(MON, 9, 0);
  it("по-русски", () => {
    expect(repeatText({ freq: "day", every: 1, days: [], anchor })).toBe("каждый день");
    expect(repeatText({ freq: "day", every: 2, days: [], anchor })).toBe("каждые 2 дня");
    expect(repeatText({ freq: "day", every: 21, days: [], anchor })).toBe("каждый 21 день");
    expect(repeatText({ freq: "week", every: 1, days: [1, 2, 3, 4, 5], anchor })).toBe("по будням");
    expect(repeatText({ freq: "week", every: 2, days: [1, 5], anchor })).toBe("раз в 2 недели: пн, пт");
    expect(repeatText({ freq: "month", every: 1, days: [], anchor })).toBe("каждый месяц, 21-го числа");
    expect(repeatText({ freq: "year", every: 5, days: [], anchor })).toBe("раз в 5 лет, 21 декабря");
  });
});
