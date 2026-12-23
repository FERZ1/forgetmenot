// Раздел «Серверы» (этап 8). Те же случаи — у телефона (ServersTest.kt).

import { describe, expect, it } from "vitest";
import * as S from "./servers";
import { DAY } from "./time";
import type { Item, Money, Repeat, ServerInfo, Status } from "./types";

const NOW = Date.UTC(2026, 11, 22, 9, 0);

const monthly: Repeat = { freq: "month", every: 1, days: [], anchor: NOW + 3 * DAY };
const quarterly: Repeat = { freq: "month", every: 3, days: [], anchor: NOW + 10 * DAY };

function server(id: string, info: Partial<ServerInfo>, extra: Partial<Item> = {}): Item {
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
    alert: "quiet",
    ai: null,
    aiResult: null,
    server: { ...S.EMPTY_SERVER, ...info },
    pinned: false,
    ...extra,
  };
}

const rub = (amount: number): Money => ({ amount, currency: "RUB", category: "server", of: null });
const paid = (amount: number, repeat: Repeat = monthly): Partial<Item> => ({ money: rub(amount), repeat, deadlineAt: repeat.anchor });

const fleet = [
  server("NL-2", { group: "ВПН", hosting: "Hostoff", location: "Нидерланды", ip: "203.0.113.11" }, paid(90000)),
  server("NL-1", { group: "впн", hosting: "hostoff", location: "Нидерланды", ip: "203.0.113.10" }, paid(270000, quarterly)),
  server("PL-1", { group: "ВПН", hosting: "Hostoff", location: "Польша" }, paid(90000)),
  server("RU-1", { group: "ВПН", hosting: "ServHosting", location: "Россия" }, paid(65000)),
  server("Бот", { group: "Боты", hosting: "Timeweb", location: "Россия" }, paid(48800)),
  server("Без группы", { hosting: "Timeweb" }),
  server("Старый", { group: "ВПН", hosting: "Hostoff" }, { ...paid(90000), status: "cancelled" }),
  server("Удалённый", { group: "ВПН" }, { deletedAt: NOW }),
  { ...server("Не сервер", {}), server: null, ...paid(10000) },
];

describe("группы", () => {
  it("назначение → хостинг, без учёта регистра, пустое — в конце", () => {
    const view = S.serversView(fleet, "group");
    expect(view.groups.map((g) => g.title)).toEqual(["Боты", "ВПН", ""]);
    const vpn = view.groups[1];
    expect(vpn.subgroups.map((s) => s.title)).toEqual(["Hostoff", "ServHosting"]);
    expect(vpn.subgroups[0].servers.map((s) => s.id)).toEqual(["NL-1", "NL-2", "PL-1"]);
    expect(view.count).toBe(6);
  });

  it("в месяц: квартал делится на три, отключённые и без оплаты не считаются", () => {
    const view = S.serversView(fleet, "group");
    const vpn = view.groups[1];
    expect(vpn.monthly).toEqual({ RUB: 90000 + 90000 + 90000 + 65000 });
    expect(vpn.subgroups[0].monthly).toEqual({ RUB: 270000 });
    expect(view.monthly).toEqual({ RUB: 335000 + 48800 });
    expect(S.monthly(fleet[6])).toEqual({});
    expect(S.monthly(fleet[5])).toEqual({});
    expect(S.hasTotals(view.monthly)).toBe(true);
    expect(S.hasTotals({})).toBe(false);
    expect(S.hasTotals({ RUB: 0 })).toBe(false);
  });

  it("отключённые — отдельно, удалённые и обычные записи — нигде", () => {
    const view = S.serversView(fleet, "group");
    expect(view.inactive.map((s) => s.id)).toEqual(["Старый"]);
    const all = view.groups.flatMap((g) => g.servers.map((s) => s.id));
    expect(all).not.toContain("Удалённый");
    expect(all).not.toContain("Не сервер");
  });

  it("по хостингу — хостинг → страна; по стране — страна → хостинг", () => {
    const byHosting = S.serversView(fleet, "hosting");
    expect(byHosting.groups.map((g) => g.title)).toEqual(["Hostoff", "ServHosting", "Timeweb"]);
    expect(byHosting.groups[0].subgroups.map((s) => s.title)).toEqual(["Нидерланды", "Польша"]);
    const byCountry = S.serversView(fleet, "location");
    expect(byCountry.groups.map((g) => g.title)).toEqual(["Нидерланды", "Польша", "Россия", ""]);
    expect(byCountry.groups[2].subgroups.map((s) => s.title)).toEqual(["ServHosting", "Timeweb"]);
  });
});

describe("раздел и поля", () => {
  it("раздел виден, если включён или серверы уже есть", () => {
    expect(S.serversVisible(false, [])).toBe(false);
    expect(S.serversVisible(true, [])).toBe(true);
    expect(S.serversVisible(false, fleet)).toBe(true);
    expect(S.serversVisible(false, [fleet[7]])).toBe(false);
  });

  it("период оплаты", () => {
    expect(S.periodOf(monthly)).toBe("month");
    expect(S.periodOf(quarterly)).toBe("quarter");
    expect(S.periodOf({ ...monthly, every: 6 })).toBe("half");
    expect(S.periodOf({ ...monthly, freq: "year" })).toBe("year");
    expect(S.periodOf({ ...monthly, every: 2 })).toBe("custom");
    expect(S.periodOf(null)).toBeNull();
    expect(S.ruleOf("quarter")).toEqual({ freq: "month", every: 3, days: [] });
  });

  it("подсказки: частое сначала, без повторов", () => {
    expect(S.knownValues(fleet, "hosting")).toEqual(["Hostoff", "Timeweb", "ServHosting"]);
    expect(S.knownValues(fleet, "group")).toEqual(["ВПН", "Боты"]);
  });

  it("ссылка на панель — только http(s), как у ядра", () => {
    expect(S.validLink("https://my.hostoff.example/servers/42")).toBe(true);
    expect(S.validLink(" HTTP://panel.example ")).toBe(true);
    for (const bad of ["javascript:alert(1)", "ftp://hoster.example", "https://a b.example", "https://панель.рф", "http://x"]) {
      expect(S.validLink(bad)).toBe(false);
    }
  });

  it("копируется первый адрес", () => {
    expect(S.firstIp(" 203.0.113.10, 2001:db8::1")).toBe("203.0.113.10");
    expect(S.firstIp("")).toBe("");
  });
});
