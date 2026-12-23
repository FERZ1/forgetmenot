import { describe, expect, it } from "vitest";
import { categoryCounts, inCategory, knownTags, search } from "./search";
import type { Item } from "./types";

function item(id: string, extra: Partial<Item> = {}): Item {
  return {
    id, title: id, body: "", deadlineAt: null, status: "planned", priority: "normal", reminders: [],
    createdAt: 0, updatedAt: 0, completedAt: null, deletedAt: null, snoozeAt: null,
    categoryIds: [], tags: [], checklist: [], attachments: [], repeat: null, history: [], money: null, alert: "ring", ai: null, aiResult: null, server: null, pinned: false, ...extra,
  };
}

const shop = { id: "c1", name: "Магазин", color: "#D9A422", position: 0 };
const items = [
  item("Собрать ПК Иванову", { body: "проверить блок питания", tags: ["ПК"], categoryIds: ["c1"], updatedAt: 5 }),
  item("Ёлка на работу", { updatedAt: 3 }),
  item("Счёт поставщику", { checklist: [{ id: "e", text: "приложить акт", done: false, position: 0 }], updatedAt: 4 }),
  item("Схема", { attachments: [{ id: "a", name: "чертёж.pdf", mime: "", size: 1, sha256: "", createdAt: 0, uploaded: true }] }),
  item("Старый блок", { deletedAt: 1, body: "блок питания" }),
  item("Закрытая про блок", { status: "done", updatedAt: 9 }),
];

describe("поиск", () => {
  it("все слова, в любом поле, ё = е", () => {
    expect(search(items, [shop], "блок питания").map((i) => i.id)).toEqual(["Собрать ПК Иванову", "Старый блок"]);
    expect(search(items, [shop], "елка").map((i) => i.id)).toEqual(["Ёлка на работу"]);
    expect(search(items, [shop], "акт").map((i) => i.id)).toEqual(["Счёт поставщику"]);
    expect(search(items, [shop], "чертеж").map((i) => i.id)).toEqual(["Схема"]);
    expect(search(items, [shop], "магазин пк").map((i) => i.id)).toEqual(["Собрать ПК Иванову"]);
    expect(search(items, [shop], "   ")).toEqual([]);
  });

  it("открытые раньше закрытых, корзина в конце", () => {
    expect(search(items, [shop], "блок").map((i) => i.id)).toEqual(["Собрать ПК Иванову", "Закрытая про блок", "Старый блок"]);
  });

  it("категории и теги", () => {
    expect(inCategory(items, "c1").map((i) => i.id)).toEqual(["Собрать ПК Иванову"]);
    expect(categoryCounts(items).get("c1")).toBe(1);
    expect(knownTags([...items, item("x", { tags: ["пк", "клиент"] })])).toEqual(["ПК", "клиент"]);
  });

  it("сервер находится по хостингу, стране, адресу и характеристикам", () => {
    const server = item("NL-1", { server: { group: "ВПН", hosting: "Hostoff", location: "Нидерланды", ip: "203.0.113.10", specs: "2 CPU", panel: "" } });
    const all = [...items, server];
    for (const q of ["hostoff", "нидерланды", "203.0.113.10", "впн 2 cpu"]) expect(search(all, [shop], q).map((i) => i.id)).toEqual(["NL-1"]);
  });
});
