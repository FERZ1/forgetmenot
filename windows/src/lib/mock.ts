// Подставное приложение для обычного браузера: вёрстка и снимки экранов без
// Windows. В окне приложения не загружается вовсе.

import { postponeByDay } from "./domain";
import { DAY, HOUR, MINUTE, atLocal, dayOf } from "./time";
import type { Item, Ring, Settings, Snapshot } from "./types";

type Handler = (payload: unknown) => void;
const handlers = new Map<string, Set<Handler>>();

const params = new URLSearchParams(typeof location !== "undefined" ? location.search : "");
const scenario = params.get("mock") ?? "full";
const now = Number(params.get("now")) || Date.now();
const today = dayOf(now);

let seq = 0;
function item(title: string, partial: Partial<Item> = {}): Item {
  seq += 1;
  const created = partial.createdAt ?? now - 2 * DAY;
  return {
    id: `mock-${seq}`,
    title,
    body: "",
    deadlineAt: null,
    status: "planned",
    priority: "normal",
    reminders: [60, 15, 0],
    createdAt: created,
    updatedAt: created,
    completedAt: null,
    deletedAt: null,
    snoozeAt: null,
    ...partial,
  };
}

function sample(): Item[] {
  if (scenario === "empty") {
    return [
      item("Купить подарок к Новому году", { deadlineAt: atLocal(today + 2, 18, 0) }),
      item("Продлить домен programulsky.com", { deadlineAt: atLocal(today + 5, 12, 0), priority: "high" }),
      item("Идеи для конфигуратора: фильтр по сокету", { createdAt: now - 3 * HOUR }),
    ];
  }
  return [
    item("Позвонить поставщику по видеокартам", { deadlineAt: now - 2 * HOUR - 10 * MINUTE, priority: "high", createdAt: now - 3 * DAY }),
    item("Ответить клиенту по сборке на 4070", { deadlineAt: now + 40 * MINUTE, createdAt: now - 6 * HOUR, body: "Спросить про бюджет и корпус." }),
    item("Сдать отчёт по заявкам за неделю", { deadlineAt: now + 3 * HOUR, priority: "critical", createdAt: now - DAY }),
    item("Обновить прайс в группе", { deadlineAt: atLocal(today, 21, 0) > now ? atLocal(today, 21, 0) : now + 5 * HOUR, status: "active" }),
    item("Забрать комплектующие с почты", { deadlineAt: atLocal(today + 1, 10, 0) }),
    item("Продлить домен programulsky.com", { deadlineAt: atLocal(today + 3, 12, 0), priority: "low" }),
    item("Купить подарок к Новому году", { deadlineAt: atLocal(today + 6, 18, 0) }),
    item("Идеи для конфигуратора: фильтр по сокету", { createdAt: now - 3 * HOUR }),
    item("Пароль от роутера на работе — в менеджере паролей", { createdAt: now - DAY }),
    item("Книги: «Чистая архитектура», «DDD»", { createdAt: now - 3 * DAY }),
    item("Список для ВПН: проверить ноды", { createdAt: now - 4 * DAY }),
    item("Заказать термопасту", { status: "done", completedAt: now - 5 * HOUR, deadlineAt: now - 6 * HOUR }),
    item("Старый черновик", { deletedAt: now - DAY }),
  ];
}

const items: Item[] = sample();

let settings: Settings = {
  theme: (params.get("theme") as Settings["theme"]) ?? "light",
  language: (params.get("lang") as Settings["language"]) ?? "ru",
  soundMode: "default",
  soundPath: null,
  soundTitle: null,
  ringSeconds: 60,
  quiet: { enabled: true, from: "23:00", to: "08:00" },
  hotkey: "Ctrl+Alt+N",
  hotEdge: true,
  reminderCorner: "bottom-right",
  autostart: true,
};

const signedIn = scenario !== "signedout";
let pinned = false;

function snapshot(): Snapshot {
  const conflictItem = items[1];
  return {
    items: items.map((i) => ({ ...i })),
    settings,
    account: signedIn
      ? { server: "https://forgetmenot.programulsky.com", login: "arseny", deviceName: "DESKTOP-ARSENY", deviceId: "d1" }
      : null,
    lastServer: "https://forgetmenot.programulsky.com",
    lastLogin: "arseny",
    defaultDeviceName: "DESKTOP-ARSENY",
    sync: !signedIn
      ? { state: "off" }
      : scenario === "offline"
        ? { state: "offline", since: now - 10 * MINUTE }
        : scenario === "needslogin"
          ? { state: "needsLogin" }
          : { state: "ok", at: now - 2 * MINUTE },
    conflicts:
      scenario === "conflict"
        ? [{ id: conflictItem.id, server: { item: { ...conflictItem, title: "Ответить клиенту по сборке на 4070 Super", updatedAt: now - 20 * MINUTE }, updatedBy: "Samsung SM-S916B" }, detail: "title" }]
        : [],
    unsent: scenario === "offline" ? 3 : 0,
    version: "0.3.0",
    pinned,
    autostartActive: settings.autostart,
  };
}

function emit(event: string, payload: unknown) {
  handlers.get(event)?.forEach((h) => h(payload));
}

function changed() {
  setTimeout(() => emit("state", snapshot()), 0);
}

function find(id: unknown): Item | undefined {
  return items.find((i) => i.id === id);
}

const rings: Ring[] =
  scenario === "rings"
    ? [
        { id: "r1", itemId: "mock-2", title: "Ответить клиенту по сборке на 4070", deadlineAt: now + 15 * MINUTE, offsetMin: 15, kind: "reminder", priority: "normal", firedAt: now, silent: false, sounding: true, test: false },
        { id: "r2", itemId: "mock-1", title: "Позвонить поставщику по видеокартам", deadlineAt: now - 10 * MINUTE, offsetMin: 0, kind: "deadline", priority: "high", firedAt: now - 10 * MINUTE, silent: true, sounding: false, test: false },
      ]
    : [];

export async function call<T>(cmd: string, args: Record<string, unknown> = {}): Promise<T> {
  const result = ((): unknown => {
    const it = find(args.id);
    switch (cmd) {
      case "snapshot":
        return snapshot();
      case "create_item": {
        const created = item(String(args.title), {
          body: String(args.body ?? ""),
          deadlineAt: (args.deadlineAt as number | null) ?? null,
          priority: (args.priority as Item["priority"]) ?? "normal",
          reminders: (args.reminders as number[]) ?? [],
          createdAt: Date.now(),
        });
        items.push(created);
        changed();
        return created;
      }
      case "put_item": {
        const next = args.item as Item;
        const index = items.findIndex((i) => i.id === next.id);
        if (index >= 0) items[index] = { ...next };
        changed();
        return null;
      }
      case "mark_done": {
        const before = it ? { ...it } : null;
        if (it) Object.assign(it, { status: "done", completedAt: Date.now(), updatedAt: Date.now() });
        changed();
        return before;
      }
      case "set_status":
        if (it) Object.assign(it, { status: args.status, completedAt: args.status === "done" ? Date.now() : null });
        changed();
        return null;
      case "postpone_day":
      case "postpone_hours":
      case "set_deadline": {
        if (!it || it.deadlineAt === null) return null;
        const next =
          cmd === "set_deadline"
            ? Number(args.deadlineAt)
            : cmd === "postpone_hours"
              ? Math.max(it.deadlineAt, Date.now()) + Number(args.hours) * HOUR
              : postponeByDay(it.deadlineAt, Date.now());
        it.deadlineAt = next;
        changed();
        return next;
      }
      case "trash": {
        const before = it ? { ...it } : null;
        if (it) it.deletedAt = Date.now();
        changed();
        return before;
      }
      case "restore":
        if (it) it.deletedAt = null;
        changed();
        return null;
      case "delete_forever":
        items.splice(items.findIndex((i) => i.id === args.id), 1);
        changed();
        return null;
      case "empty_trash": {
        const n = items.filter((i) => i.deletedAt !== null).length;
        for (let k = items.length - 1; k >= 0; k -= 1) if (items[k].deletedAt !== null) items.splice(k, 1);
        changed();
        return n;
      }
      case "any_silent":
        return false;
      case "update_settings":
        settings = { ...(args.settings as Settings) };
        changed();
        return settings;
      case "pick_sound":
        return null;
      case "sign_in":
        throw "wrongPassword";
      case "devices":
        return [
          { id: "d1", name: "DESKTOP-ARSENY", platform: "windows", lastSeenAt: now, current: true },
          { id: "d2", name: "Samsung SM-S916B", platform: "android", lastSeenAt: now - 25 * MINUTE, current: false },
        ];
      case "revoke_device":
        return true;
      case "sync_now":
        return snapshot().sync;
      case "rings":
        return { rings, language: settings.language };
      case "panel_pin":
        pinned = Boolean(args.pinned);
        changed();
        return pinned;
      case "hotkey_valid":
        return true;
      default:
        return null;
    }
  })();
  return result as T;
}

export function on(event: string, handler: Handler): () => void {
  if (!handlers.has(event)) handlers.set(event, new Set());
  handlers.get(event)!.add(handler);
  return () => handlers.get(event)?.delete(handler);
}
