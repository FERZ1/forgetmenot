// Серверы (этап 8): запись-сервер — платёж с карточкой. Группы как в Obsidian:
// назначение → хостинг → серверы, у каждой группы — сколько в месяц. Те же
// правила — на телефоне (domain/Servers.kt), их проверяет servers.test.ts.

import { fold } from "./search";
import * as M from "./money";
import type { Item, Repeat, ServerInfo } from "./types";
import { MAX_SERVER_LINK, isOpen } from "./types";

export type ServerGrouping = "group" | "hosting" | "location";
export const GROUPINGS: ServerGrouping[] = ["group", "hosting", "location"];

/** Период оплаты сервера — то, что выбирают в его редакторе; custom — другой повтор. */
export type Period = "month" | "quarter" | "half" | "year";
export const PERIODS: Period[] = ["month", "quarter", "half", "year"];

export const EMPTY_SERVER: ServerInfo = { group: "", hosting: "", location: "", ip: "", specs: "", panel: "" };

// ------------------------------------------------------- характеристики полями

/**
 * Характеристики полями (0.10.1): CPU, RAM, SSD, GPU. В записи они по-прежнему
 * одной строкой — «2 CPU / 4 RAM / 60 SSD / RTX 4090», её видят и прежние версии,
 * а сервер ничего не меняет. rest — то, что записано до 0.10.1 по-своему и по
 * полям не разбирается: не теряется, а показывается полем «Другое».
 */
export interface Specs {
  cpu: string;
  ram: string;
  ssd: string;
  gpu: string;
  rest: string;
}
export type SpecSlot = "cpu" | "ram" | "ssd" | "gpu";
export const SPEC_SLOTS: SpecSlot[] = ["cpu", "ram", "ssd", "gpu"];
export const EMPTY_SPECS: Specs = { cpu: "", ram: "", ssd: "", gpu: "", rest: "" };
/** Пределы полей: вместе с подписями и « / » — не больше 300 знаков строки. */
export const MAX_SPEC: Record<SpecSlot | "rest", number> = { cpu: 40, ram: 40, ssd: 40, gpu: 60, rest: 80 };
const SPEC_LABEL: Record<SpecSlot, string> = { cpu: "CPU", ram: "RAM", ssd: "SSD", gpu: "GPU" };
/** Слова, по которым видно, что это за часть (начало слова, без регистра). */
const SPEC_WORDS: Record<SpecSlot, RegExp> = {
  cpu: /^(v?cpu|ядр|core|vcore|xeon|epyc|ryzen)/,
  ram: /^(ram|озу|ddr)/,
  ssd: /^(ssd|nvme|hdd|диск|disk|storage)/,
  gpu: /^(gpu|rtx|gtx|radeon|rx\d|видео|vram)/,
};

/** К чему относится часть: одно поле — его имя; ни одного или несколько — null. */
function slotsOf(part: string): SpecSlot[] {
  const words = part.toLowerCase().split(/[\s,;:()]+/).filter(Boolean);
  return SPEC_SLOTS.filter((slot) => words.some((w) => SPEC_WORDS[slot].test(w)));
}

/** «2 CPU» → «2», «CPU 2» → «2»; «2 vCPU» остаётся как есть. */
function specValue(part: string, slot: SpecSlot): string {
  const label = SPEC_LABEL[slot].toLowerCase();
  const lower = part.toLowerCase();
  if (lower.endsWith(" " + label)) return part.slice(0, -(label.length + 1)).trim();
  if (lower.startsWith(label + " ")) return part.slice(label.length + 1).trim();
  return part;
}

/**
 * Строка характеристик → поля. Части через «/»: с подписью (CPU, RAM, SSD, NVMe,
 * RTX…) — в своё поле, без подписи — по порядку в первое пустое: «1/1/30» —
 * это 1 CPU, 1 RAM, 30 SSD. Остальное — в rest.
 */
export function splitSpecs(text: string): Specs {
  const out: Specs = { ...EMPTY_SPECS };
  const rest: string[] = [];
  for (const raw of text.split("/")) {
    const part = raw.trim();
    if (!part) continue;
    const found = slotsOf(part);
    if (found.length > 1) {
      rest.push(part);
      continue;
    }
    const slot = found[0] ?? SPEC_SLOTS.find((s) => out[s] === "");
    if (slot === undefined || out[slot] !== "") {
      rest.push(part);
      continue;
    }
    out[slot] = found.length === 1 ? specValue(part, slot) : part;
  }
  out.rest = rest.join(" / ");
  return out;
}

/** Значение поля без «/» (это разделитель) и лишних пробелов. */
export const cleanSpec = (value: string) => value.replace(/\//g, " ").replace(/\s+/g, " ").trim();

/** Поля → строка характеристик: подпись добавляется, если её ещё нет («4» → «4 RAM», «4 GB DDR4» — как есть). */
export function joinSpecs(specs: Specs): string {
  const parts: string[] = [];
  for (const slot of SPEC_SLOTS) {
    const value = cleanSpec(specs[slot]);
    if (!value) continue;
    const found = slotsOf(value);
    parts.push(found.length === 1 && found[0] === slot ? value : `${value} ${SPEC_LABEL[slot]}`);
  }
  const rest = specs.rest.replace(/\s+/g, " ").trim();
  if (rest) parts.push(rest);
  return parts.join(" / ");
}

export const isServer = (i: Item) => i.server !== null && i.deletedAt === null;
/** Сервер в работе; отключённый — отменённый или закрытый. */
export const isActiveServer = (i: Item) => isServer(i) && isOpen(i);

/** Показывать ли раздел: включён в настройках или серверы уже есть (заведены на другом устройстве). */
export const serversVisible = (enabled: boolean, items: Item[]) => enabled || items.some(isServer);

export function periodOf(repeat: Repeat | null): Period | "custom" | null {
  if (!repeat) return null;
  if (repeat.freq === "month" && repeat.every === 1) return "month";
  if (repeat.freq === "month" && repeat.every === 3) return "quarter";
  if (repeat.freq === "month" && repeat.every === 6) return "half";
  if (repeat.freq === "year" && repeat.every === 1) return "year";
  return "custom";
}

export function ruleOf(period: Period): Pick<Repeat, "freq" | "every" | "days"> {
  switch (period) {
    case "month":
      return { freq: "month", every: 1, days: [] };
    case "quarter":
      return { freq: "month", every: 3, days: [] };
    case "half":
      return { freq: "month", every: 6, days: [] };
    case "year":
      return { freq: "year", every: 1, days: [] };
  }
}

/** Есть ли что показать: пустые итоги «0 ₽» не пишутся. */
export const hasTotals = (totals: M.Totals) => Object.values(totals).some((v) => (v ?? 0) !== 0);

/** Сколько сервер стоит в месяц: оплата, приведённая к месяцу; без оплаты или отключён — ничего. */
export function monthly(i: Item): M.Totals {
  return sum([i]);
}

function sum(items: Item[]): M.Totals {
  let totals: M.Totals = {};
  for (const i of items) {
    if (!i.money || !isActiveServer(i)) continue;
    const amount = M.monthlyEquivalent(i.money.amount, i.repeat);
    if (amount) totals = M.add(totals, { amount, currency: i.money.currency });
  }
  return totals;
}

export interface ServerSubgroup {
  key: string;
  /** Как пишут чаще всего; пусто — «не указано». */
  title: string;
  servers: Item[];
  monthly: M.Totals;
}

export interface ServerGroup extends ServerSubgroup {
  subgroups: ServerSubgroup[];
}

export interface ServersView {
  groups: ServerGroup[];
  /** Отключённые — отдельно, внизу. */
  inactive: Item[];
  monthly: M.Totals;
  count: number;
}

/** Уровни группировки: назначение → хостинг, хостинг → страна, страна → хостинг. */
export const LEVELS: Record<ServerGrouping, [keyof ServerInfo, keyof ServerInfo]> = {
  group: ["group", "hosting"],
  hosting: ["hosting", "location"],
  location: ["location", "hosting"],
};

/** Что ещё показать в строке сервера: поле, которого нет среди уровней группировки. */
export const ROW_FIELD: Record<ServerGrouping, keyof ServerInfo> = {
  group: "location",
  hosting: "group",
  location: "group",
};

const byTitle = (a: Item, b: Item) =>
  a.title.localeCompare(b.title, "ru", { numeric: true, sensitivity: "base" }) || a.id.localeCompare(b.id);

/** Пустое — в конце, остальное по алфавиту без учёта регистра. */
const byKey = (a: { key: string; title: string }, b: { key: string; title: string }) =>
  (a.key === "" ? 1 : 0) - (b.key === "" ? 1 : 0) || a.title.localeCompare(b.title, "ru", { numeric: true, sensitivity: "base" });

/** Как подписать группу: самое частое написание, при равенстве — с заглавной буквы. */
function titleOf(values: string[]): string {
  const counts = new Map<string, number>();
  for (const v of values) counts.set(v, (counts.get(v) ?? 0) + 1);
  const upper = (v: string) => (v !== "" && v[0] === v[0].toUpperCase() && v[0] !== v[0].toLowerCase() ? 0 : 1);
  return [...counts.entries()].sort((a, b) => b[1] - a[1] || upper(a[0]) - upper(b[0]) || a[0].localeCompare(b[0], "ru"))[0][0];
}

function split(servers: Item[], field: keyof ServerInfo): ServerSubgroup[] {
  const groups = new Map<string, Item[]>();
  for (const s of servers) {
    const key = fold(s.server![field].trim());
    groups.set(key, [...(groups.get(key) ?? []), s]);
  }
  return [...groups.entries()]
    .map(([key, list]) => ({
      key,
      title: titleOf(list.map((s) => s.server![field].trim())),
      servers: [...list].sort(byTitle),
      monthly: sum(list),
    }))
    .sort(byKey);
}

/** Раздел «Серверы»: группы двух уровней с суммами в месяц и отключённые отдельно. */
export function serversView(items: Item[], by: ServerGrouping): ServersView {
  const active = items.filter(isActiveServer);
  const [first, second] = LEVELS[by];
  const groups: ServerGroup[] = split(active, first).map((g) => ({ ...g, subgroups: split(g.servers, second) }));
  return {
    groups,
    inactive: items.filter((i) => isServer(i) && !isOpen(i)).sort(byTitle),
    monthly: sum(active),
    count: active.length,
  };
}

/** Что уже вписано в поле у других серверов — подсказки при вводе: частое сначала. */
export function knownValues(items: Item[], field: keyof ServerInfo): string[] {
  const seen = new Map<string, { value: string; uses: number }>();
  for (const i of items) {
    if (!isServer(i)) continue;
    const value = i.server![field].trim();
    if (!value) continue;
    const key = fold(value);
    const entry = seen.get(key);
    if (entry) entry.uses++;
    else seen.set(key, { value, uses: 1 });
  }
  return [...seen.values()].sort((a, b) => b.uses - a.uses || a.value.localeCompare(b.value, "ru")).map((e) => e.value);
}

/** Ссылка на панель хостинга — та же проверка, что у ядра (model.rs clean_link). */
export function validLink(link: string): boolean {
  const l = link.trim();
  const lower = l.toLowerCase();
  return (
    (lower.startsWith("https://") || lower.startsWith("http://")) &&
    l.length >= 10 &&
    l.length <= MAX_SERVER_LINK &&
    /^[\x21-\x7e]+$/.test(l)
  );
}

/** Первый адрес из поля IP — его и копирует кнопка. */
export function firstIp(ip: string): string {
  return ip.trim().split(/[\s,;]+/)[0] ?? "";
}
