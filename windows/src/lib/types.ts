// Типы данных, которые присылает приложение (src-tauri/src/state.rs, ring.rs и ядро).

export type Status = "planned" | "active" | "done" | "cancelled";
export type Priority = "low" | "normal" | "high" | "critical";
export const PRIORITIES: Priority[] = ["low", "normal", "high", "critical"];

export interface Item {
  id: string;
  title: string;
  body: string;
  deadlineAt: number | null;
  status: Status;
  priority: Priority;
  reminders: number[];
  createdAt: number;
  updatedAt: number;
  completedAt: number | null;
  deletedAt: number | null;
  snoozeAt: number | null;
  categoryIds: string[];
  tags: string[];
  checklist: ChecklistEntry[];
  attachments: Attachment[];
  /** Повтор по расписанию (этап 5) — у записи со сроком. */
  repeat: Repeat | null;
  history: HistoryEntry[];
  /** Сумма (этап 6): открытая запись с суммой — платёж, выполненная — трата. */
  money: Money | null;
  /** Как напоминать: звонком или тихо — окном без звука. */
  alert: Alert;
}

export type Currency = "RUB" | "USD" | "EUR";
export const CURRENCIES: Currency[] = ["RUB", "USD", "EUR"];
export type SpendCategory = "sub" | "server" | "domain" | "telecom" | "service" | "home" | "other";
export const SPEND_CATEGORIES: SpendCategory[] = ["sub", "server", "domain", "telecom", "service", "home", "other"];
export type Alert = "ring" | "quiet";

/** Сумма в копейках (центах). of — у траты, записанной «Оплачено»: id платежа. */
export interface Money {
  amount: number;
  currency: Currency;
  category: SpendCategory;
  of: string | null;
}

export type Freq = "day" | "week" | "month" | "year";

/** Правило повтора — core/src/repeat.rs. days — для недели: 1 — понедельник … 7 — воскресенье. */
export interface Repeat {
  freq: Freq;
  every: number;
  days: number[];
  /** От якоря — время суток, число месяца, чётность недель. */
  anchor: number;
}

/** Один раз повторяющейся задачи: at — его срок, when — когда отметили. */
export interface HistoryEntry {
  at: number;
  done: boolean;
  when: number;
}

/** Ответ на «Готово»: прежняя версия для «Отменить», новый срок повторяющейся задачи
 *  и трата, если это был повторяющийся платёж. */
export interface DoneResult {
  before: Item;
  next: number | null;
  paid: boolean;
  expense: string | null;
}

/** Telegram (этап 6): настроен ли бот на сервере, привязан ли чат, что присылать. */
export interface TelegramSettings {
  payments: boolean;
  tasks: boolean;
  summary: boolean;
  /** «09:00». */
  summaryAt: string;
}

export interface TelegramState {
  available: boolean;
  bot: string | null;
  linked: boolean;
  settings: TelegramSettings;
}

/** Итог переноса из платёжного бота. */
export interface ImportResult {
  payments: number;
  expenses: number;
  skipped: number;
  problems: string[];
}

/** Следующий раз повторяющейся задачи — для календаря. */
export interface RepeatTime {
  itemId: string;
  at: number;
}

/** Лента календаря: включена ли и когда её забирали. */
export interface FeedState {
  enabled: boolean;
  createdAt: number | null;
  lastFetchedAt: number | null;
  lastFetchedFrom: string | null;
  fetchCount: number;
}

export interface ChecklistEntry {
  id: string;
  text: string;
  done: boolean;
  position: number;
}

export interface Attachment {
  id: string;
  name: string;
  mime: string;
  size: number;
  sha256: string;
  createdAt: number;
  /** Загружено ли содержимое на сервер — со слов сервера. */
  uploaded: boolean;
}

export interface Category {
  id: string;
  name: string;
  color: string;
  position: number;
}

/** Цвета категорий на выбор — из палитры приложения. */
export const CATEGORY_COLORS = ["#2F5FC4", "#D9A422", "#2A8A5F", "#8FB4E8", "#C63B33", "#D97A1E", "#7A5BC4", "#4A5869"];

export const isOpen = (i: Item) => i.deletedAt === null && (i.status === "planned" || i.status === "active");
export const inTrash = (i: Item) => i.deletedAt !== null;

export interface QuietHours {
  enabled: boolean;
  from: string;
  to: string;
}

export type Theme = "system" | "light" | "dark";
export type Language = "system" | "ru" | "en";
export type SoundMode = "default" | "custom" | "silent";
export type Corner = "bottom-right" | "top-right" | "bottom-left" | "top-left";
export const CORNERS: Corner[] = ["bottom-right", "top-right", "bottom-left", "top-left"];
export const RING_CHOICES = [30, 60, 120, 300];

export interface Settings {
  theme: Theme;
  language: Language;
  soundMode: SoundMode;
  soundPath: string | null;
  soundTitle: string | null;
  ringSeconds: number;
  quiet: QuietHours;
  hotkey: string;
  hotEdge: boolean;
  reminderCorner: Corner;
  autostart: boolean;
  /** Масштаб окон программы, проценты (0.5.1). */
  zoom: number;
}

export type SyncStatus =
  | { state: "off" }
  | { state: "running" }
  | { state: "ok"; at: number }
  | { state: "offline"; since: number }
  | { state: "needsLogin" }
  | { state: "failed"; message: string };

export interface Account {
  server: string;
  login: string;
  deviceName: string;
  deviceId: string;
}

export interface Conflict {
  id: string;
  /** Пусто — запись удалили навсегда на другом устройстве. */
  server: { item: Item; updatedBy: string | null } | null;
  detail: string | null;
}

export interface Snapshot {
  items: Item[];
  settings: Settings;
  account: Account | null;
  /** Стартовый экран «Вход / Регистрация / Пока без сервера» (0.5.1). */
  showWelcome: boolean;
  lastServer: string;
  lastLogin: string;
  defaultDeviceName: string;
  sync: SyncStatus;
  conflicts: Conflict[];
  unsent: number;
  version: string;
  pinned: boolean;
  autostartActive: boolean;
  categories: Category[];
  files: { local: string[]; pending: string[] };
  storageProblem: string | null;
}

export interface RemoteDevice {
  id: string;
  name: string;
  platform: string;
  lastSeenAt: number | null;
  current: boolean;
}

export type FireKind = "reminder" | "deadline" | "snooze";

export interface Ring {
  id: string;
  itemId: string;
  title: string;
  deadlineAt: number | null;
  offsetMin: number;
  kind: FireKind;
  priority: Priority;
  firedAt: number;
  silent: boolean;
  sounding: boolean;
  test: boolean;
}

export type Intent =
  | { kind: "none" }
  | { kind: "quickAdd" }
  | { kind: "item"; id: string }
  | { kind: "settings" };

export type LoginProblem =
  | "wrongPassword"
  | "tooManyAttempts"
  | "busy"
  | "noConnection"
  | "server"
  | "badServer"
  | "fillAll"
  // Регистрация (0.5.1)
  | "loginTaken"
  | "registrationClosed"
  | "badInput"
  | "badLogin"
  | "shortPassword"
  | "passwordMismatch";
