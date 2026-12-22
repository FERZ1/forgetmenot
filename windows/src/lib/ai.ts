// ИИ (этап 7): что показать по запросу задачи и как добавить ответ в её текст.
// Состояние настроек ИИ приходит с сервера (команда ai_state); здесь — только
// чистые правила, их проверяет ai.test.ts.

import type { AiAnswer, AiMode, AiProviderId, AiRequest, AiState, Item } from "./types";
import { AI_PROVIDERS } from "./types";

/** Что сейчас с запросом задачи — для карточки. */
export type AiStage = "unsent" | "queued" | "running" | "waiting" | "failed" | "done";

export interface AiView {
  stage: AiStage;
  /** Объяснение сервера: почему ждём или почему не вышло. */
  error: string | null;
  /** Последний ответ — на этот запрос или на прежний. */
  answer: AiAnswer | null;
  /** Ответ на прежний запрос: текст или модель с тех пор поменяли. */
  old: boolean;
  /** Модель, которой адресован запрос: своя или по умолчанию. */
  provider: AiProviderId | null;
}

export const isProvider = (value: unknown): value is AiProviderId =>
  typeof value === "string" && (AI_PROVIDERS as string[]).includes(value);

/**
 * Состояние запроса. Запроса нет — ничего не показываем, даже если от прежнего
 * остался ответ: сервер уберёт его при следующей синхронизации. Ответ сервера
 * относится к другому запросу — значит, новый ещё не дошёл до сервера.
 */
export function aiView(item: Pick<Item, "ai" | "aiResult">): AiView | null {
  const request = item.ai;
  if (!request || !request.prompt.trim()) return null;
  const result = item.aiResult;
  const answer = result?.answer ?? null;
  const current = result !== null && result.requestId === request.id;
  const provider = request.provider ?? (current && isProvider(result.provider) ? result.provider : null);
  if (!current) return { stage: "unsent", error: null, answer, old: answer !== null, provider };
  const old = answer !== null && answer.requestId !== request.id;
  switch (result.status) {
    case "queued":
    case "running":
    case "waiting":
    case "failed":
      return { stage: result.status, error: result.error, answer, old, provider };
    default:
      return answer
        ? { stage: "done", error: null, answer, old, provider }
        : { stage: "failed", error: result.error, answer: null, old: false, provider };
  }
}

/** Можно ли спросить заново: ответ уже есть или запрос не удался. */
export const canAskAgain = (view: AiView) => view.stage === "done" || view.stage === "failed";

/** Название модели для людей: из настроек сервера, иначе — как есть. */
export function providerTitle(state: AiState | null, id: string | null): string {
  if (!id) return "";
  return state?.providers.find((p) => p.id === id)?.title || FALLBACK_TITLES[id] || id;
}

const FALLBACK_TITLES: Record<string, string> = {
  home: "Свой сервер",
  deepseek: "DeepSeek",
  glm: "GLM (Z.ai)",
  gemini: "Gemini",
  claude: "Claude",
};

/** Облачная модель — сторонний сервис: текст задачи уходит к нему. */
export const isCloud = (id: AiProviderId) => id !== "home";

/** Модели, которые можно выбрать в задаче: готовые — и уже выбранная, даже если её ключ убрали. */
export function choosableProviders(state: AiState | null, selected: AiProviderId | null): AiProviderId[] {
  const ready = (state?.providers ?? []).filter((p) => p.ready).map((p) => p.id);
  return AI_PROVIDERS.filter((id) => ready.includes(id) || id === selected);
}

/** Модель, к которой уйдёт запрос: выбранная или по умолчанию. */
export const targetProvider = (selected: AiProviderId | null, state: AiState | null): AiProviderId =>
  selected ?? state?.defaultProvider ?? "home";

/** Глубокий анализ (0.8.1) — только у своей нейросети: облака его не замечают. */
export const deepAvailable = (selected: AiProviderId | null, state: AiState | null): boolean =>
  targetProvider(selected, state) === "home";

/**
 * Режим, с которым запрос уходит: глубокий — только если его выбрали и модель своя.
 * Запрос прежний (`before` с тем же текстом и моделью), а модель по умолчанию стала
 * облачной — режим остаётся: облако его не замечает, а смена режима задала бы
 * вопрос заново при любой правке задачи.
 */
export function modeToSave(
  deep: boolean,
  selected: AiProviderId | null,
  state: AiState | null,
  before: AiRequest | null = null,
  prompt = "",
): AiMode {
  if (deepAvailable(selected, state)) return deep ? "deep" : "standard";
  const same = before !== null && before.prompt === prompt.trim() && (before.provider ?? null) === selected;
  return same && before.mode === "deep" ? "deep" : "standard";
}

/**
 * Ответ в конец описания задачи — отдельным разделом с моделью и временем, чтобы
 * потом было видно, откуда текст. Описание ограничено — лишнее отрезается.
 */
export function appendAnswer(body: string, heading: string, answer: string, limit: number): string {
  const text = answer.trim();
  const head = body.replace(/\s+$/, "");
  const section = `### ${heading}\n\n${text}`;
  return (head ? `${head}\n\n---\n\n${section}` : section).slice(0, limit);
}

/** «1,4» — секунды для «Проверить», по-русски с запятой. */
export function seconds(ms: number, language: "ru" | "en"): string {
  const value = (Math.round(ms / 100) / 10).toFixed(1);
  return language === "ru" ? value.replace(".", ",") : value;
}
