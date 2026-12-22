// Правила показа запроса к ИИ (этап 7). Те же случаи проверяет телефон (AiViewTest.kt).

import { describe, expect, it } from "vitest";
import { aiView, appendAnswer, canAskAgain, choosableProviders, deepAvailable, modeToSave, providerTitle, seconds, targetProvider } from "./ai";
import type { AiAnswer, AiRequest, AiResult, AiState } from "./types";

const request = (id: string, prompt = "Составь план", provider: AiRequest["provider"] = null): AiRequest => ({
  prompt,
  provider,
  id,
  at: 1,
  mode: "standard",
});

const answer = (requestId: string, text = "План: …"): AiAnswer => ({
  requestId,
  prompt: "Составь план",
  text,
  provider: "home",
  model: "qwen4-notes",
  finish: "stop",
  at: 2,
  tokensIn: 100,
  tokensOut: 50,
});

const result = (requestId: string, status: AiResult["status"], extra: Partial<AiResult> = {}): AiResult => ({
  requestId,
  status,
  error: null,
  provider: "home",
  updatedAt: 3,
  answer: null,
  ...extra,
});

const state: AiState = {
  enabled: true,
  defaultProvider: "home",
  perHour: 30,
  providers: [
    { id: "home", kind: "openai", title: "Qwen дома", baseUrl: "https://ai.example.com/v1", model: "qwen4-notes", keySet: true, ready: true, custom: true },
    { id: "deepseek", kind: "openai", title: "DeepSeek", baseUrl: "https://api.deepseek.com", model: "deepseek-v4-pro", keySet: false, ready: false, custom: false },
    { id: "claude", kind: "anthropic", title: "Claude", baseUrl: "https://api.anthropic.com", model: "claude-opus-5-5", keySet: true, ready: true, custom: false },
  ],
};

describe("aiView", () => {
  it("нет запроса — нечего показывать, даже если остался прежний ответ", () => {
    expect(aiView({ ai: null, aiResult: null })).toBeNull();
    expect(aiView({ ai: null, aiResult: result("r1", "done", { answer: answer("r1") }) })).toBeNull();
    expect(aiView({ ai: request("r1", "   "), aiResult: null })).toBeNull();
  });

  it("сервер ещё не видел запрос — ждёт отправки", () => {
    expect(aiView({ ai: request("r1"), aiResult: null })).toEqual({ stage: "unsent", error: null, answer: null, old: false, provider: null });
  });

  it("новый запрос, а ответ — на прежний: показываем его как прежний", () => {
    const view = aiView({ ai: request("r2"), aiResult: result("r1", "done", { answer: answer("r1") }) })!;
    expect(view.stage).toBe("unsent");
    expect(view.old).toBe(true);
    expect(view.answer?.requestId).toBe("r1");
  });

  it("очередь, работа и ожидание — с объяснением сервера", () => {
    expect(aiView({ ai: request("r1"), aiResult: result("r1", "queued") })!.stage).toBe("queued");
    expect(aiView({ ai: request("r1"), aiResult: result("r1", "running") })!.stage).toBe("running");
    const waiting = aiView({ ai: request("r1"), aiResult: result("r1", "waiting", { error: "Свой сервер недоступен" }) })!;
    expect(waiting).toMatchObject({ stage: "waiting", error: "Свой сервер недоступен", provider: "home" });
  });

  it("готово — ответ на этот запрос; ошибка — с прежним ответом", () => {
    const done = aiView({ ai: request("r1"), aiResult: result("r1", "done", { answer: answer("r1") }) })!;
    expect(done).toMatchObject({ stage: "done", old: false });
    expect(canAskAgain(done)).toBe(true);
    const failed = aiView({ ai: request("r2"), aiResult: result("r2", "failed", { error: "Ключ не подходит", answer: answer("r1") }) })!;
    expect(failed).toMatchObject({ stage: "failed", error: "Ключ не подходит", old: true });
    expect(canAskAgain(failed)).toBe(true);
  });

  it("«готово» без ответа — считаем неудачей, а не пустым ответом", () => {
    expect(aiView({ ai: request("r1"), aiResult: result("r1", "done") })).toMatchObject({ stage: "failed", answer: null });
  });

  it("модель: выбранная в задаче, иначе та, что назвал сервер", () => {
    expect(aiView({ ai: request("r1", "x", "claude"), aiResult: null })!.provider).toBe("claude");
    expect(aiView({ ai: request("r1"), aiResult: result("r1", "queued", { provider: "deepseek" }) })!.provider).toBe("deepseek");
    expect(aiView({ ai: request("r1"), aiResult: result("r1", "queued", { provider: "что-то" }) })!.provider).toBeNull();
  });

  it("пока ждём или работаем — заново не спрашиваем", () => {
    for (const status of ["queued", "running", "waiting"] as const) {
      expect(canAskAgain(aiView({ ai: request("r1"), aiResult: result("r1", status) })!)).toBe(false);
    }
  });
});

describe("модели", () => {
  it("на выбор — готовые и уже выбранная", () => {
    expect(choosableProviders(state, null)).toEqual(["home", "claude"]);
    expect(choosableProviders(state, "deepseek")).toEqual(["home", "deepseek", "claude"]);
    expect(choosableProviders(null, null)).toEqual([]);
  });

  it("названия — из настроек сервера", () => {
    expect(providerTitle(state, "home")).toBe("Qwen дома");
    expect(providerTitle(null, "glm")).toBe("GLM (Z.ai)");
    expect(providerTitle(state, null)).toBe("");
  });

  it("куда уйдёт запрос", () => {
    expect(targetProvider(null, state)).toBe("home");
    expect(targetProvider("claude", state)).toBe("claude");
    expect(targetProvider(null, { ...state, defaultProvider: "gemini" })).toBe("gemini");
    expect(targetProvider(null, null)).toBe("home");
  });
});

describe("ответ в описание", () => {
  it("разделом в конце, с отбивкой", () => {
    expect(appendAnswer("Купить БП\n\n", "Ответ ИИ", "  План  ", 1000)).toBe("Купить БП\n\n---\n\n### Ответ ИИ\n\nПлан");
    expect(appendAnswer("", "Ответ ИИ", "План", 1000)).toBe("### Ответ ИИ\n\nПлан");
  });

  it("не длиннее предела описания", () => {
    expect(appendAnswer("a", "h", "x".repeat(50), 20)).toHaveLength(20);
  });
});

it("секунды проверки", () => {
  expect(seconds(1400, "ru")).toBe("1,4");
  expect(seconds(1449, "en")).toBe("1.4");
  expect(seconds(250, "ru")).toBe("0,3");
});

describe("глубокий анализ (0.8.1)", () => {
  const state = (defaultProvider: AiState["defaultProvider"]): AiState => ({
    enabled: true,
    defaultProvider,
    perHour: 30,
    providers: [],
  });

  it("только у своей нейросети — выбранной или по умолчанию", () => {
    expect(deepAvailable("home", state("claude"))).toBe(true);
    expect(deepAvailable(null, state("home"))).toBe(true);
    expect(deepAvailable(null, state("deepseek"))).toBe(false);
    expect(deepAvailable("claude", state("home"))).toBe(false);
  });

  it("галочка у облака не уходит — запрос обычный", () => {
    expect(modeToSave(true, "home", state("home"))).toBe("deep");
    expect(modeToSave(true, "deepseek", state("home"))).toBe("standard");
    expect(modeToSave(false, "home", state("home"))).toBe("standard");
  });

  it("модель по умолчанию стала облачной — прежний запрос не меняется", () => {
    const before = { prompt: "Разбери план", provider: null, id: "r1", at: 1, mode: "deep" as const };
    // Правка названия задачи не должна задавать вопрос заново.
    expect(modeToSave(true, null, state("claude"), before, "  Разбери план ")).toBe("deep");
    // Новый текст — новый запрос, и облаку он уходит обычным.
    expect(modeToSave(true, null, state("claude"), before, "Другой вопрос")).toBe("standard");
    // Своя модель: решает галочка.
    expect(modeToSave(false, null, state("home"), before, "Разбери план")).toBe("standard");
  });
});
