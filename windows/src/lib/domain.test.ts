// Те же случаи, что в тестах телефона (ListsTest.kt, UrgencyAndRemindersTest.kt):
// списки, срочность и сроки обязаны совпадать на телефоне и на компьютере.

import { describe, expect, it } from "vitest";
import * as D from "./domain";
import * as F from "./format";
import { setLanguage } from "./i18n";
import { atLocal, DAY, dayOf, fromLocalInput, HOUR, hhmm, MINUTE, parseHHMM, timeOf, toLocalInput } from "./time";
import type { Item, Status } from "./types";
import { startView } from "./types";

/** Время в тестах пишется по Москве — так же, как его видит человек. */
function msk(text: string): number {
  const ms = fromLocalInput(text);
  if (ms === null) throw new Error(text);
  return ms;
}

// Понедельник, 14 декабря 2026, 11:50 по Москве — как на макете экрана «Сегодня».
const NOW = msk("2026-12-14T11:50");

function task(id: string, deadline: string | null, extra: Partial<Item> = {}): Item {
  return {
    id,
    title: id,
    body: "",
    deadlineAt: deadline === null ? null : msk(deadline),
    status: "planned" as Status,
    priority: "normal",
    reminders: [],
    createdAt: NOW - 2 * DAY,
    updatedAt: NOW - 2 * DAY,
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

const ids = (items: Item[]) => items.map((i) => i.id);

describe("время по Москве", () => {
  it("день и время не зависят от пояса компьютера", () => {
    const late = msk("2026-12-14T23:30"); // 20:30 UTC
    const early = msk("2026-12-15T00:30"); // 21:30 UTC 14-го
    expect(new Date(late).toISOString()).toBe("2026-12-14T20:30:00.000Z");
    expect(dayOf(early) - dayOf(late)).toBe(1);
    expect(timeOf(early)).toEqual({ h: 0, m: 30 });
    expect(hhmm(late)).toBe("23:30");
  });

  it("поле даты туда и обратно", () => {
    expect(toLocalInput(msk("2026-12-18T14:05"))).toBe("2026-12-18T14:05");
    expect(atLocal(dayOf(NOW), 11, 50)).toBe(NOW);
    expect(fromLocalInput("ерунда")).toBeNull();
  });

  it("часы тишины", () => {
    expect(parseHHMM("23:00")).toBe(23 * 60);
    expect(parseHHMM("8:05")).toBe(8 * 60 + 5);
    expect(parseHHMM("24:00")).toBeNull();
  });
});

describe("Сегодня", () => {
  const items = [
    task("сертификат", "2026-12-14T21:00"),
    task("акт", "2026-12-13T18:00"),
    task("сборка", "2026-12-14T14:00"),
    task("созвон", "2026-12-14T16:30"),
    task("мониторы", "2026-12-17T12:00"),
    task("закрыто", "2026-12-14T10:00", { status: "done" }),
    task("в корзине", "2026-12-14T15:00", { deletedAt: NOW }),
    task("прошивка", null, { createdAt: NOW - DAY }),
    task("старая заметка", null, { createdAt: NOW - 30 * DAY }),
    task("свежая заметка", null, { createdAt: NOW - HOUR }),
    task("средняя заметка", null, { createdAt: NOW - 3 * DAY }),
  ];

  it("просроченное сверху, дальше сегодняшнее по времени", () => {
    const state = D.today(items, NOW);
    expect(ids(state.overdue)).toEqual(["акт"]);
    expect(ids(state.today)).toEqual(["сборка", "созвон", "сертификат"]);
    expect(state.isEmptyDay).toBe(false);
  });

  it("три последние заметки и их общее число", () => {
    const state = D.today(items, NOW);
    expect(ids(state.latestNotes)).toEqual(["свежая заметка", "прошивка", "средняя заметка"]);
    expect(state.notesTotal).toBe(4);
  });

  it("сегодняшняя задача, чьё время прошло, — просрочена", () => {
    const state = D.today(items, msk("2026-12-14T14:05"));
    expect(ids(state.overdue)).toEqual(["акт", "сборка"]);
    expect(ids(state.today)).toEqual(["созвон", "сертификат"]);
  });

  it("на пустой день — ближайшее из будущего", () => {
    const state = D.today([task("мониторы", "2026-12-17T12:00"), task("созвон", "2026-12-15T10:00")], NOW);
    expect(state.isEmptyDay).toBe(true);
    expect(ids(state.upcoming)).toEqual(["созвон", "мониторы"]);
  });

  it("закрытое и удалённое не показывается", () => {
    const state = D.today(items, NOW);
    const shown = ids([...state.overdue, ...state.today, ...state.latestNotes]);
    expect(shown).not.toContain("закрыто");
    expect(shown).not.toContain("в корзине");
  });
});

describe("по дням", () => {
  it("неделя делится по московским датам", () => {
    const items = [
      task("поздно", "2026-12-14T23:30"),
      task("утро", "2026-12-15T00:30"),
      task("через неделю", "2026-12-21T09:00"),
      task("последний день", "2026-12-20T09:00"),
      task("вчера", "2026-12-13T09:00"),
    ];
    const week = D.byDays(items, NOW, D.WEEK_DAYS);
    expect(ids(week.overdue)).toEqual(["вчера"]);
    expect(week.days.map((s) => toLocalInput(atLocal(s.day, 0, 0)).slice(0, 10))).toEqual(["2026-12-14", "2026-12-15", "2026-12-20"]);
    expect(ids(week.days[0].items)).toEqual(["поздно"]);
    const all = D.byDays(items, NOW);
    expect(toLocalInput(atLocal(all.days[all.days.length - 1].day, 0, 0)).slice(0, 10)).toBe("2026-12-21");
  });

  it("подписи дней", () => {
    const today = dayOf(NOW);
    expect(D.dayLabel(today, today)).toBe("today");
    expect(D.dayLabel(today + 1, today)).toBe("tomorrow");
    expect(D.dayLabel(today - 1, today)).toBe("yesterday");
    expect(D.dayLabel(today + 3, today)).toBe("other");
  });

  it("planned становится active в полночь дня срока", () => {
    const tomorrow = task("завтра", "2026-12-15T10:00");
    expect(D.effectiveStatus(tomorrow, NOW)).toBe("planned");
    expect(D.effectiveStatus(tomorrow, msk("2026-12-15T00:00"))).toBe("active");
    expect(D.effectiveStatus(task("сегодня", "2026-12-14T20:00"), NOW)).toBe("active");
    expect(D.effectiveStatus(task("заметка", null), NOW)).toBe("planned");
    expect(D.effectiveStatus(task("готово", "2026-12-14T20:00", { status: "done" }), NOW)).toBe("done");
  });

  it("архив и корзина — отдельно", () => {
    const items = [
      task("готово", "2026-12-14T09:00", { status: "done", completedAt: NOW }),
      task("отменено", "2026-12-14T09:00", { status: "cancelled", updatedAt: NOW - HOUR }),
      task("удалено", null, { deletedAt: NOW }),
      task("открыто", "2026-12-15T09:00"),
    ];
    expect(ids(D.archive(items))).toEqual(["готово", "отменено"]);
    expect(ids(D.trash(items))).toEqual(["удалено"]);
  });

  it("сервер без оплаты — не заметка, отключённый — не в архиве", () => {
    const server = { group: "ВПН", hosting: "", location: "", ip: "", specs: "", panel: "" };
    const items = [
      task("заметка", null),
      task("сервер без оплаты", null, { server }),
      task("отключённый сервер", "2026-12-10T10:00", { status: "cancelled", server }),
      task("отменено", "2026-12-14T09:00", { status: "cancelled" }),
    ];
    expect(ids(D.notes(items))).toEqual(["заметка"]);
    expect(D.today(items, NOW).notesTotal).toBe(1);
    expect(ids(D.archive(items))).toEqual(["отменено"]);
  });

  it("остаток — дни, часы, минуты", () => {
    expect(D.remaining(NOW, msk("2026-12-14T14:00"))).toEqual({ days: 0, hours: 2, minutes: 10 });
    expect(D.remaining(NOW, NOW + 3 * DAY)).toEqual({ days: 3, hours: 0, minutes: 0 });
    expect(D.remaining(NOW, NOW - HOUR)).toEqual({ days: 0, hours: 0, minutes: 0 });
  });
});

describe("отложить и готовые сроки", () => {
  it("на завтра, то же время", () => {
    expect(D.postponeByDay(msk("2026-12-14T14:00"), NOW)).toBe(msk("2026-12-15T14:00"));
  });

  it("просроченное со вчера — на завтра, а не в прошлое", () => {
    expect(D.postponeByDay(msk("2026-12-13T18:00"), NOW)).toBe(msk("2026-12-15T18:00"));
  });

  it("будущий срок — ещё на день", () => {
    expect(D.postponeByDay(msk("2026-12-17T12:00"), NOW)).toBe(msk("2026-12-18T12:00"));
  });

  it("сегодня вечером, пока есть время", () => {
    expect(D.defaultWhen(NOW)).toBe(msk("2026-12-14T18:00"));
    expect(D.tomorrowMorning(NOW)).toBe(msk("2026-12-15T10:00"));
  });

  it("поздно вечером — завтра утром", () => {
    const evening = msk("2026-12-14T17:50");
    expect(D.todayEvening(evening)).toBeNull();
    expect(D.defaultWhen(evening)).toBe(msk("2026-12-15T10:00"));
    expect(D.todayEvening(msk("2026-12-14T17:45"))).toBe(msk("2026-12-14T18:00"));
  });

  it("напоминания без повторов, от дальнего к ближнему", () => {
    expect(D.cleanOffsets([0, 15, 60, 15, -5])).toEqual([60, 15, 0]);
  });
});

describe("срочность", () => {
  const T0 = Date.parse("2026-09-08T12:00:00Z");
  const u = (created: number, deadline: number | null, now: number) =>
    D.urgencyOf(task("x", null, { createdAt: created, deadlineAt: deadline }), now);

  it("заметка без срока — без срочности", () => expect(u(T0 - DAY, null, T0)).toBe("none"));
  it("срок прошёл — просрочено", () => expect(u(T0 - 3 * DAY, T0 - MINUTE, T0)).toBe("overdue"));
  it("ровно в срок — просрочено", () => expect(u(T0 - 3 * DAY, T0, T0)).toBe("overdue"));
  it("длинная задача начинается спокойно", () => expect(u(T0, T0 + 21 * DAY, T0 + DAY)).toBe("calm"));

  it("длинная задача теплеет по шкале", () => {
    const deadline = T0 + 20 * DAY;
    const at = (percent: number) => T0 + Math.floor((20 * 24 * 60 * percent) / 100) * MINUTE;
    expect(u(T0, deadline, at(30))).toBe("calm");
    expect(u(T0, deadline, at(60))).toBe("soon");
    expect(u(T0, deadline, at(80))).toBe("pressing");
    expect(u(T0, deadline, at(95))).toBe("burning");
  });

  it("ровно 50 % — уже следующая ступень", () => expect(u(T0, T0 + 100 * HOUR, T0 + 50 * HOUR)).toBe("soon"));

  it("свежая короткая задача — не спокойная", () => {
    expect(D.byPercent(T0, T0 + 20 * MINUTE, T0)).toBe("calm");
    expect(u(T0, T0 + 20 * MINUTE, T0)).toBe("burning");
  });

  it("абсолютная шкала выручает поздно заведённую задачу", () => expect(u(T0, T0 + 3 * HOUR, T0)).toBe("pressing"));
  it("в пределах суток — «скоро»", () => expect(u(T0, T0 + 20 * HOUR, T0)).toBe("soon"));

  it("процент побеждает, когда он срочнее", () => {
    expect(D.byRemaining(T0 + 20 * HOUR, T0)).toBe("soon");
    expect(u(T0 - 29 * DAY, T0 + 20 * HOUR, T0)).toBe("burning");
  });

  it("срок раньше создания — горит", () => expect(u(T0, T0 - HOUR, T0 - 2 * HOUR)).toBe("burning"));
  it("закрытая задача — без срочности", () => {
    expect(D.urgencyOf(task("x", "2026-12-14T10:00", { status: "done" }), NOW)).toBe("none");
  });
});

describe("подписи", () => {
  it("срок в строке списка", () => {
    setLanguage("ru");
    expect(F.deadline(msk("2026-12-14T14:00"), NOW)).toBe("14:00");
    expect(F.deadline(msk("2026-12-15T09:30"), NOW)).toBe("завтра 09:30");
    expect(F.deadline(msk("2026-12-13T18:00"), NOW)).toBe("вчера 18:00");
    expect(F.deadline(msk("2026-12-17T12:00"), NOW)).toBe("17 дек · 12:00");
  });

  it("напоминания и остаток", () => {
    setLanguage("ru");
    expect(F.offsetLabel(60)).toBe("1 ч");
    expect(F.offsetLabel(24 * 60)).toBe("1 дн");
    expect(F.offsetLabel(90)).toBe("90 мин");
    expect(F.remainingText(msk("2026-12-14T14:00"), NOW)).toBe("осталось 2 ч 10 мин");
  });

  it("по-английски", () => {
    setLanguage("en");
    expect(F.deadline(msk("2026-12-15T09:30"), NOW)).toBe("tomorrow 09:30");
    expect(F.deadline(msk("2026-12-17T12:00"), NOW)).toBe("17 Dec · 12:00");
    setLanguage("ru");
  });
});

describe("закреплённые (0.10.0)", () => {
  // Те же случаи — у телефона (ListsTest.kt, PinnedTest).
  const items = [
    task("заметка", null, { pinned: true }),
    task("позже", "2026-12-20T10:00", { pinned: true }),
    task("раньше", "2026-12-15T10:00", { pinned: true }),
    task("обычная", "2026-12-14T14:00"),
    task("закрыто", "2026-12-14T10:00", { pinned: true, status: "done" }),
    task("в корзине", "2026-12-14T15:00", { pinned: true, deletedAt: NOW }),
  ];

  it("наверху — открытые, по сроку, без срока — в конце", () => {
    expect(ids(D.pinnedOpen(items))).toEqual(["раньше", "позже", "заметка"]);
  });

  it("остальное — на своих местах", () => {
    expect(ids(D.unpinned(items))).toEqual(["обычная", "закрыто", "в корзине"]);
    const state = D.today(D.unpinned(items), NOW);
    expect(ids(state.today)).toEqual(["обычная"]);
    expect(state.notesTotal).toBe(0);
  });

  it("«На завтра» — тот же час завтрашнего дня", () => {
    expect(D.toTomorrow(msk("2026-12-14T16:30"), NOW)).toBe(msk("2026-12-15T16:30"));
    // Просроченная вчерашняя — тоже на завтра, а не на сегодня.
    expect(D.toTomorrow(msk("2026-12-13T18:00"), NOW)).toBe(msk("2026-12-15T18:00"));
  });
});

describe("экран при запуске (0.10.2)", () => {
  // Те же случаи — у телефона (StartScreenTest.kt).
  it("выбранный экран, а скрытые «Серверы» и незнакомое — «Сегодня»", () => {
    expect(startView("payments", false)).toBe("payments");
    expect(startView("calendar", false)).toBe("calendar");
    expect(startView("notes", true)).toBe("notes");
    expect(startView("servers", true)).toBe("servers");
    expect(startView("servers", false)).toBe("today");
    expect(startView(undefined, true)).toBe("today");
    expect(startView("week" as never, true)).toBe("today");
  });
});
