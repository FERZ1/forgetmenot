// Подставное приложение для обычного браузера: вёрстка и снимки экранов без
// Windows. В окне приложения не загружается вовсе.

import { postponeByDay } from "./domain";
import { DAY, HOUR, MINUTE, atLocal, dayOf } from "./time";
import type {
  AiAnswer,
  AiProviderChange,
  AiProviderId,
  AiRequest,
  AiResult,
  AiState,
  Category,
  ChecklistEntry,
  FeedState,
  Item,
  Ring,
  Settings,
  Snapshot,
  TelegramState,
  UpdateState,
} from "./types";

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
    ...partial,
  };
}

const categories: Category[] =
  scenario === "empty"
    ? []
    : [
        { id: "cat-work", name: "Основная работа", color: "#2F5FC4", position: 0 },
        { id: "cat-shop", name: "Магазин", color: "#D9A422", position: 1 },
        { id: "cat-vpn", name: "ВПН", color: "#2A8A5F", position: 2 },
        { id: "cat-home", name: "Личное", color: "#8FB4E8", position: 3 },
      ];

function checks(...texts: [string, boolean][]): ChecklistEntry[] {
  return texts.map(([text, done], position) => ({ id: `chk-${seq}-${position}`, text, done, position }));
}

// ——— ИИ (этап 7)

const ANSWER = `### План на сегодня
1. **Память** — сверить со списком совместимости платы; если модуля там нет, предложить замену.
2. **Блок питания** — прогнать тест под нагрузкой 20 минут, записать температуру.
3. **Корпус** — подобрать под длину видеокарты с запасом и хороший вдув.

### Что сказать клиенту
- сборка будет готова к 15:00;
- уточнить бюджет на корпус;
- предложить забрать вместе со сметой.

- [ ] позвонить клиенту после теста блока питания`;

const uid = () => `req-${Math.random().toString(16).slice(2, 10)}`;

function answered(prompt: string, text: string, at: number): Pick<Item, "ai" | "aiResult"> {
  const id = uid();
  const answer: AiAnswer = { requestId: id, prompt, text, provider: "home", model: "qwen4-notes", finish: "stop", at: at + 40_000, tokensIn: 812, tokensOut: 356 };
  return {
    ai: { prompt, provider: null, id, at, mode: "standard" },
    aiResult: { requestId: id, status: "done", error: null, provider: "home", updatedAt: at + 40_000, answer },
  };
}

function waiting(prompt: string, at: number): Pick<Item, "ai" | "aiResult"> {
  const id = uid();
  return {
    ai: { prompt, provider: null, id, at, mode: "deep" },
    aiResult: {
      requestId: id,
      status: "waiting",
      error: "Qwen дома недоступен — компьютер выключен или загружен в другую систему. Повторю сам, когда он появится.",
      provider: "home",
      updatedAt: at + 5_000,
      answer: null,
    },
  };
}

let aiState: AiState = {
  enabled: scenario !== "noai",
  defaultProvider: "home",
  perHour: 30,
  providers: [
    { id: "home", kind: "openai", title: "Qwen дома", baseUrl: "https://ai.example.com/v1", model: "qwen4-notes", keySet: true, ready: true, custom: true },
    { id: "deepseek", kind: "openai", title: "DeepSeek", baseUrl: "https://api.deepseek.com", model: "deepseek-v4-pro", keySet: false, ready: false, custom: false },
    { id: "glm", kind: "openai", title: "GLM (Z.ai)", baseUrl: "https://api.z.ai/api/paas/v4", model: "glm-5.3", keySet: false, ready: false, custom: false },
    { id: "gemini", kind: "openai", title: "Gemini", baseUrl: "https://generativelanguage.googleapis.com/v1beta/openai", model: "gemini-3.8-flash", keySet: false, ready: false, custom: false },
    { id: "claude", kind: "anthropic", title: "Claude", baseUrl: "https://api.anthropic.com", model: "claude-opus-5-5", keySet: true, ready: true, custom: false },
  ],
};

/** Как ядро (repo::new_request): тот же текст и модель — прежний запрос, иначе новый. */
function nextRequest(before: AiRequest | null, wanted: Partial<AiRequest> | null | undefined): AiRequest | null {
  const prompt = (wanted?.prompt ?? "").trim();
  if (!prompt) return null;
  const provider = (wanted?.provider ?? null) as AiProviderId | null;
  const mode = wanted?.mode === "deep" ? "deep" : "standard";
  if (before && before.prompt === prompt && before.provider === provider && before.mode === mode) return before;
  return { prompt, provider, id: uid(), at: Date.now(), mode };
}

/** Макет ответа сервера: очередь, работа, готово. */
function simulateAnswer(id: string) {
  const step = (delay: number, result: (it: Item) => AiResult) =>
    setTimeout(() => {
      const it = items.find((i) => i.id === id);
      if (!it?.ai) return;
      it.aiResult = result(it);
      changed();
    }, delay);
  const base = (it: Item) => ({ requestId: it.ai!.id, error: null, provider: it.ai!.provider ?? aiState.defaultProvider, updatedAt: Date.now() });
  step(1_000, (it) => ({ ...base(it), status: "queued", answer: it.aiResult?.answer ?? null }));
  step(2_500, (it) => ({ ...base(it), status: "running", answer: it.aiResult?.answer ?? null }));
  step(6_000, (it) => ({
    ...base(it),
    status: "done",
    answer: { requestId: it.ai!.id, prompt: it.ai!.prompt, text: ANSWER, provider: "home", model: "qwen4-notes", finish: "stop", at: Date.now(), tokensIn: 700, tokensOut: 300 },
  }));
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
    item("Позвонить поставщику по видеокартам", { deadlineAt: now - 2 * HOUR - 10 * MINUTE, priority: "high", createdAt: now - 3 * DAY, categoryIds: ["cat-shop"] }),
    item("Ответить клиенту по сборке на 4070", {
      deadlineAt: now + 40 * MINUTE,
      createdAt: now - 6 * HOUR,
      body: "Клиент заберёт после 15:00. Проверить **совместимость памяти** и запас по мощности блока питания.\n\n- уточнить бюджет\n- подобрать корпус\n\nСпецификация: https://example.com/spec",
      categoryIds: ["cat-shop"],
      tags: ["ПК", "клиент"],
      checklist: checks(["Проверить совместимость памяти", true], ["Прогнать тест блока питания", false], ["Упаковать и позвонить клиенту", false]),
      attachments: [
        { id: "att-1", name: "Смета Иванов.pdf", mime: "application/pdf", size: 184_320, sha256: "a".repeat(64), createdAt: now - 5 * HOUR, uploaded: true },
        { id: "att-2", name: "фото корпуса.jpg", mime: "image/jpeg", size: 2_621_440, sha256: "b".repeat(64), createdAt: now - 4 * HOUR, uploaded: false },
      ],
      ...answered("Составь план на сегодня и что сказать клиенту", ANSWER, now - 50 * MINUTE),
    }),
    item("Сдать отчёт по заявкам за неделю", {
      deadlineAt: now + 3 * HOUR,
      priority: "critical",
      createdAt: now - DAY,
      categoryIds: ["cat-work"],
      tags: ["заявки"],
      ...waiting("Собери из описания черновик отчёта: что сделано, что в работе, что мешает", now - 20 * MINUTE),
    }),
    item("Обновить прайс в группе", { deadlineAt: atLocal(today, 21, 0) > now ? atLocal(today, 21, 0) : now + 5 * HOUR, status: "active", categoryIds: ["cat-shop", "cat-work"] }),
    item("Забрать комплектующие с почты", { deadlineAt: atLocal(today + 1, 10, 0) }),
    item("Продлить домен programulsky.com", { deadlineAt: atLocal(today + 3, 12, 0), priority: "low", pinned: true }),
    item("Купить подарок к Новому году", { deadlineAt: atLocal(today + 6, 18, 0) }),
    item("Проверить бэкапы серверов", {
      deadlineAt: atLocal(today + 2, 9, 0),
      categoryIds: ["cat-vpn"],
      checklist: checks(["База forgetmenot", false], ["Ноды ВПН", false]),
      repeat: { freq: "week", every: 1, days: [1, 4], anchor: atLocal(today + 2, 9, 0) },
      history: [
        { at: atLocal(today - 5, 9, 0), done: true, when: atLocal(today - 5, 8, 40) },
        { at: atLocal(today - 1, 9, 0), done: false, when: atLocal(today - 1, 8, 0) },
      ],
    }),
    item("Идеи для конфигуратора: фильтр по сокету", { createdAt: now - 3 * HOUR }),
    item("Пароль от роутера на работе — в менеджере паролей", { createdAt: now - DAY }),
    item("Книги: «Чистая архитектура», «DDD»", { createdAt: now - 3 * DAY }),
    item("Список для ВПН: проверить ноды", { createdAt: now - 4 * DAY, categoryIds: ["cat-vpn"], tags: ["remnawave"] }),
    item("Заказать термопасту", { status: "done", completedAt: now - 5 * HOUR, deadlineAt: now - 6 * HOUR }),
    item("Старый черновик", { deletedAt: now - DAY }),
    // Этап 6: платежи и траты.
    item("VPS Timeweb", {
      id: "pay-vps",
      deadlineAt: atLocal(today + 3, 10, 0),
      reminders: [4320, 1440, 0],
      alert: "quiet",
      categoryIds: ["cat-vpn"],
      money: { amount: 59000, currency: "RUB", category: "server", of: null },
      repeat: { freq: "month", every: 1, days: [], anchor: atLocal(today + 3, 10, 0) },
    }),
    item("Домен programulsky.com", {
      deadlineAt: atLocal(today - 2, 10, 0),
      reminders: [1440, 0],
      alert: "quiet",
      money: { amount: 129000, currency: "RUB", category: "domain", of: null },
      repeat: { freq: "year", every: 1, days: [], anchor: atLocal(today - 2, 10, 0) },
    }),
    item("ChatGPT Plus", {
      deadlineAt: atLocal(today + 12, 10, 0),
      reminders: [1440, 0],
      alert: "quiet",
      money: { amount: 2000, currency: "USD", category: "sub", of: null },
      repeat: { freq: "month", every: 1, days: [], anchor: atLocal(today + 12, 10, 0) },
    }),
    item("VPS Timeweb", {
      status: "done",
      completedAt: atLocal(today - 27, 11, 0),
      reminders: [],
      money: { amount: 59000, currency: "RUB", category: "server", of: "pay-vps" },
    }),
    item("Такси до сервиса", { status: "done", completedAt: atLocal(today - 1, 20, 0), reminders: [], money: { amount: 45050, currency: "RUB", category: "other", of: null } }),
    // Этап 8: серверы — как на карте серверов в Obsidian. Адреса — из примеров документации.
    ...servers(),
  ];
}

function servers(): Item[] {
  const server = (
    title: string,
    info: Partial<NonNullable<Item["server"]>>,
    price: number | null,
    every: number,
    inDays: number,
    partial: Partial<Item> = {},
  ): Item => {
    const deadlineAt = price === null ? null : atLocal(today + inDays, 10, 0);
    return item(title, {
      deadlineAt,
      reminders: price === null ? [] : [4320, 1440, 0],
      alert: "quiet",
      money: price === null ? null : { amount: price * 100, currency: "RUB", category: "server", of: null },
      repeat: deadlineAt === null ? null : { freq: "month", every, days: [], anchor: deadlineAt },
      server: { group: "", hosting: "", location: "", ip: "", specs: "", panel: "", ...info },
      ...partial,
    });
  };
  const node = "2 CPU / 4 RAM / 60 SSD";
  return [
    server("NL-1 Remnawave", { group: "ВПН", hosting: "Cloudrfs", location: "Нидерланды", ip: "203.0.113.10", specs: node, panel: "https://my.example.com/vps/1" }, 900, 1, 2),
    server("FI-1 Remnawave", { group: "ВПН", hosting: "Hostoff", location: "Финляндия", ip: "203.0.113.21", specs: node }, 2700, 3, 9),
    server("DE-1 Remnawave", { group: "ВПН", hosting: "Hostoff", location: "Германия", ip: "203.0.113.22", specs: node }, 2700, 3, 40),
    server("RU-1 Remnawave", { group: "ВПН", hosting: "ServHosting", location: "Москва", ip: "198.51.100.7", specs: node }, 390, 1, -1),
    server("Панель Remnawave", { group: "ВПН", hosting: "RawHost", location: "Нидерланды", ip: "198.51.100.40", specs: "4 CPU / 8 RAM / 120 SSD" }, 4880, 1, 16),
    server("Бот платежей", { group: "Боты", hosting: "VDSka", location: "Москва", ip: "198.51.100.61", specs: "1 CPU / 2 RAM / 30 SSD" }, 1161, 1, 21),
    server("Домашний Qwen", { group: "ИИ", location: "Дом", specs: "RTX 4090 / 64 RAM" }, null, 1, 0),
    server("Старая нода US", { group: "ВПН", hosting: "TimeWeb", location: "США", ip: "192.0.2.15", specs: node }, 650, 1, -20, { status: "cancelled" }),
  ];
}

const items: Item[] = sample();

let settings: Settings = {
  theme: (params.get("theme") as Settings["theme"]) ?? "light",
  darkTheme: (params.get("dark") as Settings["darkTheme"]) ?? "blue",
  lightTheme: (params.get("light") as Settings["lightTheme"]) ?? "classic",
  accent: params.get("accent") ? `#${params.get("accent")}` : null,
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
  zoom: Number(params.get("zoom") ?? 100),
  servers: scenario === "full",
  startScreen: (params.get("start") as Settings["startScreen"]) ?? "today",
};

const signedIn = scenario !== "signedout" && scenario !== "welcome";
let welcomeSkipped = scenario !== "welcome";
let maximized = false;
let feed: FeedState =
  scenario === "full"
    ? { enabled: true, createdAt: now - 3 * DAY, lastFetchedAt: now - 2 * HOUR, lastFetchedFrom: "66.249.66.1", fetchCount: 12 }
    : { enabled: false, createdAt: null, lastFetchedAt: null, lastFetchedFrom: null, fetchCount: 0 };
let pinned = false;
let telegram: TelegramState = {
  available: true,
  bot: "@forgetmenot_bot",
  linked: scenario === "full",
  settings: { payments: true, tasks: true, summary: true, summaryAt: "09:00", ai: true },
};

// Обновление по кнопке (0.9.0): ?mock=update — на сервере уже лежит версия новее.
let update: UpdateState = {
  stage: scenario === "update" ? "available" : "latest",
  version: scenario === "update" ? "0.10.3" : null,
  notes: scenario === "update" ? "0.10.3: правки календаря и карточек" : null,
  size: 7 * 1024 * 1024,
  received: 0,
  total: null,
  error: null,
  checkedAt: now - 20 * MINUTE,
};

/** Скачивание и установка — как у настоящей программы, только понарошку. */
function simulateInstall() {
  const total = update.size;
  update = { ...update, stage: "downloading", received: 0, total, error: null };
  changed();
  const step = () => {
    const received = Math.min(total, update.received + total / 8);
    update = { ...update, received, stage: received >= total ? "installing" : "downloading" };
    changed();
    if (received < total) setTimeout(step, 250);
  };
  setTimeout(step, 250);
}

function snapshot(): Snapshot {
  const conflictItem = items[1];
  return {
    items: items.map((i) => ({ ...i })),
    settings,
    account: signedIn
      ? { server: "https://forgetmenot.programulsky.com", login: "arseny", deviceName: "DESKTOP-ARSENY", deviceId: "d1" }
      : null,
    showWelcome: !signedIn && !welcomeSkipped,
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
    version: "0.10.2",
    build: "512",
    update,
    pinned,
    autostartActive: settings.autostart,
    categories: [...categories].sort((a, b) => a.position - b.position),
    files: { local: ["att-1"], pending: [] },
    storageProblem: null,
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
        const content = (args.content as Partial<Item> | undefined) ?? {};
        const created = item(String(args.title), {
          body: String(args.body ?? ""),
          deadlineAt: (args.deadlineAt as number | null) ?? null,
          priority: (args.priority as Item["priority"]) ?? "normal",
          reminders: (args.reminders as number[]) ?? [],
          createdAt: Date.now(),
          categoryIds: content.categoryIds ?? [],
          tags: content.tags ?? [],
          money: content.money ?? null,
          alert: content.alert ?? "ring",
          ai: nextRequest(null, content.ai),
          repeat: content.repeat ?? null,
          server: content.server ?? null,
        });
        items.push(created);
        if (created.ai && signedIn) simulateAnswer(created.id);
        changed();
        return created;
      }
      case "put_item": {
        const next = args.item as Item;
        const index = items.findIndex((i) => i.id === next.id);
        if (index >= 0) {
          const before = items[index];
          const ai = nextRequest(before.ai, next.ai);
          // Ответ пишет только сервер — тот, что прислал экран, не берём.
          items[index] = { ...next, ai, aiResult: ai ? before.aiResult : null };
          if (ai && ai.id !== before.ai?.id && signedIn) simulateAnswer(next.id);
        }
        changed();
        return null;
      }
      case "mark_done": {
        if (!it) return null;
        const before = { ...it };
        if (it.repeat && it.deadlineAt !== null) {
          // Упрощённо для макета: повтор переезжает на неделю вперёд.
          const next = it.deadlineAt + 7 * DAY;
          Object.assign(it, { deadlineAt: next, history: [...it.history, { at: it.deadlineAt, done: true, when: Date.now() }] });
          let expense: string | null = null;
          if (it.money) {
            const paid = item(it.title, { status: "done", completedAt: Date.now(), reminders: [], money: { ...it.money, of: it.id } });
            items.push(paid);
            expense = paid.id;
          }
          changed();
          return { before, next, paid: Boolean(it.money), expense };
        }
        Object.assign(it, { status: "done", completedAt: Date.now(), updatedAt: Date.now() });
        changed();
        return { before, next: null, paid: Boolean(before.money), expense: null };
      }
      case "undo_done": {
        const before = args.before as Item;
        const index = items.findIndex((i) => i.id === before.id);
        if (index >= 0) items[index] = { ...before };
        const expense = items.findIndex((i) => i.id === args.expense);
        if (expense >= 0) items.splice(expense, 1);
        changed();
        return null;
      }
      case "record_expense": {
        const created = item(String(args.title), {
          status: "done",
          completedAt: Number(args.spentAt),
          reminders: [],
          money: args.money as Item["money"],
        });
        items.push(created);
        changed();
        return created;
      }
      case "ai_state":
        if (!signedIn) throw "notSignedIn";
        return aiState;
      case "ai_provider": {
        const change = args.change as AiProviderChange;
        aiState = {
          ...aiState,
          providers: aiState.providers.map((p) => {
            if (p.id !== args.provider) return p;
            const q = {
              ...p,
              title: p.custom && change.title !== undefined ? change.title || "Свой сервер" : p.title,
              baseUrl: p.custom && change.baseUrl !== undefined ? change.baseUrl : p.baseUrl,
              model: change.model ?? p.model,
              keySet: change.key === undefined ? p.keySet : change.key !== "",
            };
            return { ...q, ready: Boolean(q.baseUrl && q.model && (q.custom || q.keySet)) };
          }),
        };
        return aiState;
      }
      case "ai_default":
        aiState = { ...aiState, defaultProvider: args.provider as AiProviderId };
        return aiState;
      case "ai_test": {
        const p = aiState.providers.find((x) => x.id === args.provider);
        const answer = p?.ready
          ? { ok: true, text: "Работает", model: p.model, ms: 1400, error: null }
          : { ok: false, text: null, model: null, ms: null, error: `${p?.title ?? "Модель"} не настроен: нужен адрес, модель и ключ.` };
        // Проверка идёт заметное время — как настоящая.
        return new Promise((resolve) => setTimeout(() => resolve(answer), 900));
      }
      case "ai_ask_again": {
        if (!it?.ai) return false;
        it.ai = { ...it.ai, id: uid(), at: Date.now() };
        if (signedIn) simulateAnswer(it.id);
        changed();
        return true;
      }
      case "update_check":
        update = { ...update, stage: "checking", error: null };
        changed();
        return new Promise((resolve) =>
          setTimeout(() => {
            update = { ...update, stage: update.version ? "available" : "latest", checkedAt: Date.now() };
            changed();
            resolve(update);
          }, 700),
        );
      case "update_install":
        if (update.stage === "available" || update.stage === "error") simulateInstall();
        return null;
      case "telegram_state":
        return telegram;
      case "telegram_connect":
        telegram = { ...telegram, linked: true };
        return "https://t.me/forgetmenot_bot?start=mockcode";
      case "telegram_disconnect":
        telegram = { ...telegram, linked: false };
        return null;
      case "telegram_settings":
        telegram = { ...telegram, settings: args.settings as TelegramState["settings"] };
        return telegram;
      case "import_payments_bot":
        return { payments: 7, expenses: 23, skipped: 2, problems: [] };
      case "open_url":
        return null;
      case "calendar_repeats": {
        const from = Number(args.from);
        const to = Number(args.to);
        const out: { itemId: string; at: number }[] = [];
        for (const i of items) {
          if (!i.repeat || i.deadlineAt === null || i.status === "done" || i.deletedAt !== null) continue;
          // Макет: следующие разы — каждые 3 и 4 дня по очереди (пн и чт).
          let at = i.deadlineAt;
          let k = 0;
          while (at <= to && k < 200) {
            at += (k % 2 === 0 ? 3 : 4) * DAY;
            k += 1;
            if (at >= from && at <= to) out.push({ itemId: i.id, at });
          }
        }
        return out;
      }
      case "feed_state":
        return feed;
      case "feed_create":
        feed = { enabled: true, createdAt: Date.now(), lastFetchedAt: null, lastFetchedFrom: null, fetchCount: 0 };
        return "https://forgetmenot.programulsky.com/ics/Hq3v1Xw0yC8kRj5ZpT2mL9sNcB7aEfGd6uYoPiK4rWe.ics";
      case "feed_delete":
        feed = { enabled: false, createdAt: null, lastFetchedAt: null, lastFetchedFrom: null, fetchCount: 0 };
        return null;
      case "set_status":
        if (it) Object.assign(it, { status: args.status, completedAt: args.status === "done" ? Date.now() : null });
        changed();
        return null;
      case "set_pinned":
        if (it) Object.assign(it, { pinned: Boolean(args.pinned), updatedAt: Date.now() });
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
      case "sign_up":
        throw "loginTaken";
      case "welcome_skip":
        welcomeSkipped = true;
        changed();
        return null;
      case "set_zoom":
        settings = { ...settings, zoom: Number(args.zoom) };
        document.documentElement.style.zoom = String(settings.zoom / 100);
        changed();
        return settings.zoom;
      case "window_maximized":
        return maximized;
      case "window_toggle_maximize":
        maximized = !maximized;
        emit("window-maximized", maximized);
        return maximized;
      case "window_minimize":
      case "window_close":
      case "window_start_drag":
        return null;
      case "devices":
        return [
          { id: "d1", name: "DESKTOP-ARSENY", platform: "windows", lastSeenAt: now, current: true },
          { id: "d2", name: "Samsung SM-S916B", platform: "android", lastSeenAt: now - 25 * MINUTE, current: false },
        ];
      case "revoke_device":
        return true;
      case "sync_now":
        return snapshot().sync;
      case "category_create": {
        const name = String(args.name).trim();
        if (!name) throw "empty";
        if (categories.some((c) => c.name.toLowerCase() === name.toLowerCase())) throw "taken";
        const created = { id: `cat-${Date.now()}`, name, color: String(args.color), position: categories.length };
        categories.push(created);
        changed();
        return created;
      }
      case "category_update": {
        const next = args.category as Category;
        const index = categories.findIndex((c) => c.id === next.id);
        if (index >= 0) categories[index] = next;
        changed();
        return null;
      }
      case "category_delete": {
        const index = categories.findIndex((c) => c.id === args.id);
        if (index >= 0) categories.splice(index, 1);
        for (const i of items) i.categoryIds = i.categoryIds.filter((c) => c !== args.id);
        changed();
        return null;
      }
      case "category_reorder": {
        (args.ids as string[]).forEach((id, position) => {
          const c = categories.find((x) => x.id === id);
          if (c) c.position = position;
        });
        changed();
        return null;
      }
      case "check_add": {
        if (!it) return null;
        const entry = { id: `chk-${Date.now()}`, text: String(args.text), done: false, position: it.checklist.length };
        it.checklist.push(entry);
        changed();
        return entry;
      }
      case "check_set": {
        const e = it?.checklist.find((x) => x.id === args.entryId);
        if (e) {
          if (typeof args.text === "string") e.text = args.text;
          if (typeof args.done === "boolean") e.done = args.done;
        }
        changed();
        return null;
      }
      case "check_remove": {
        if (it) it.checklist = it.checklist.filter((x) => x.id !== args.entryId);
        changed();
        return null;
      }
      case "check_move": {
        if (it) {
          const from = it.checklist.findIndex((x) => x.id === args.entryId);
          const [entry] = it.checklist.splice(from, 1);
          it.checklist.splice(Number(args.index), 0, entry);
          it.checklist.forEach((x, position) => (x.position = position));
        }
        changed();
        return null;
      }
      case "attach_remove": {
        if (it) it.attachments = it.attachments.filter((a) => a.id !== args.attachmentId);
        changed();
        return null;
      }
      case "attach_open":
        return "opened";
      case "attach_pick":
      case "attach_dropped":
        return 0;
      case "rings":
        return { rings, language: settings.language };
      case "panel_pin":
        pinned = Boolean(args.pinned);
        changed();
        return pinned;
      case "hotkey_valid":
        return true;
      case "main_intent":
        // Снимки главного окна: ?item=mock-3 — сразу с открытой карточкой.
        return params.get("item");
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
