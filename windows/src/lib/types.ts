// Типы данных, которые присылает приложение (src-tauri/src/state.rs, ring.rs и ядро).

import type { DarkThemeId, LightThemeId } from "./themes.gen";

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
  /** Запрос к ИИ (этап 7). Экран задаёт только текст и модель — id и время даёт ядро. */
  ai: AiRequest | null;
  /** Что сервер сделал с запросом и последний ответ. Пишет только сервер. */
  aiResult: AiResult | null;
  /** Запись-сервер (этап 8): поля сервера; оплата — обычные money, срок и повтор. */
  server: ServerInfo | null;
  /** Закреплена наверху списков (0.10.0) — на всех устройствах. */
  pinned: boolean;
}

/** Запись-сервер (этап 8). Пустые поля допустимы: сервер — уже то, что поле есть. */
export interface ServerInfo {
  /** Для чего: «ВПН», «Боты». */
  group: string;
  hosting: string;
  location: string;
  ip: string;
  /** Характеристики одной строкой: «2 CPU / 4 RAM / 60 SSD». */
  specs: string;
  /** Ссылка на панель хостинга — только http(s). */
  panel: string;
}

export const MAX_SERVER_NAME = 60;
export const MAX_SERVER_LINE = 300;
export const MAX_SERVER_LINK = 500;

export type AiProviderId = "home" | "deepseek" | "glm" | "gemini" | "claude";
export const AI_PROVIDERS: AiProviderId[] = ["home", "deepseek", "glm", "gemini", "claude"];
export const MAX_AI_PROMPT = 20_000;
/** Предел описания — как у ядра (model.rs MAX_BODY) и сервера. */
export const MAX_BODY = 100_000;

/** Режим запроса (0.8.1): deep — глубокий анализ своей нейросетью, с рассуждениями. */
export type AiMode = "standard" | "deep";

export interface AiRequest {
  prompt: string;
  /** null — модель по умолчанию из настроек. */
  provider: AiProviderId | null;
  id: string;
  at: number;
  mode: AiMode;
}

export interface AiAnswer {
  requestId: string;
  prompt: string;
  text: string;
  provider: string;
  model: string;
  /** «stop» — целиком, «length» — обрезан пределом модели. */
  finish: string;
  at: number;
  tokensIn: number | null;
  tokensOut: number | null;
}

export type AiStatus = "queued" | "running" | "waiting" | "done" | "failed";

export interface AiResult {
  requestId: string;
  status: AiStatus;
  error: string | null;
  provider: string | null;
  updatedAt: number;
  answer: AiAnswer | null;
}

/** Провайдер в настройках. Ключ сюда не приходит — только «задан». */
export interface AiProvider {
  id: AiProviderId;
  kind: string;
  title: string;
  baseUrl: string;
  model: string;
  keySet: boolean;
  ready: boolean;
  custom: boolean;
}

export interface AiState {
  /** Владелец сервера включил ИИ этому пользователю. */
  enabled: boolean;
  defaultProvider: AiProviderId;
  providers: AiProvider[];
  perHour: number;
}

/** Правка провайдера: чего нет — не меняется; key "" — убрать ключ. */
export interface AiProviderChange {
  title?: string;
  baseUrl?: string;
  model?: string;
  key?: string;
}

export interface AiTestResult {
  ok: boolean;
  text: string | null;
  model: string | null;
  ms: number | null;
  error: string | null;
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
  /** Ответы ИИ (этап 7). */
  ai: boolean;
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
/** Экран главного окна при запуске (0.10.2) — свой у каждого компьютера. */
export type StartScreen = "today" | "calendar" | "notes" | "payments" | "servers";
export const START_SCREENS: StartScreen[] = ["today", "calendar", "notes", "payments", "servers"];

/** С чего начать: выбранный экран, а «Серверы», когда раздел скрыт, — «Сегодня». */
export function startView(screen: StartScreen | undefined, serversShown: boolean): StartScreen {
  if (!screen || !START_SCREENS.includes(screen)) return "today";
  return screen === "servers" && !serversShown ? "today" : screen;
}

export interface Settings {
  theme: Theme;
  /** Темы для тёмного и светлого режима и свой акцент «#RRGGBB» (0.10.0) — свои у компьютера. */
  darkTheme: DarkThemeId;
  lightTheme: LightThemeId;
  accent: string | null;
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
  /** Раздел «Серверы» (этап 8); выключен — виден, только если серверы уже есть. */
  servers: boolean;
  /** Экран главного окна при запуске (0.10.2). */
  startScreen: StartScreen;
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

/**
 * Обновление по кнопке (0.9.0). off — сборка без ключа обновлений; idle — ещё не
 * проверяли; latest — стоит последняя; available — есть новее; downloading;
 * installing — установщик запущен, программа сейчас закроется; error.
 */
export type UpdateStage = "off" | "idle" | "checking" | "latest" | "available" | "downloading" | "installing" | "error";

export interface UpdateState {
  stage: UpdateStage;
  version: string | null;
  notes: string | null;
  size: number;
  received: number;
  total: number | null;
  /** notSignedIn, needsLogin, offline, notConfigured, server, foreign, signature, download, install, unknown. */
  error: string | null;
  checkedAt: number | null;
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
  /** Номер сборки из GitHub Actions; у своей сборки — null. */
  build: string | null;
  update: UpdateState;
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
