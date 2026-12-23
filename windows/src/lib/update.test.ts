import { describe, expect, it } from "vitest";

import { setLanguage } from "./i18n";
import type { UpdateState } from "./types";
import { bannerVisible, fraction, progress, reason, statusText } from "./update";

const base: UpdateState = {
  stage: "idle",
  version: null,
  notes: null,
  size: 0,
  received: 0,
  total: null,
  error: null,
  checkedAt: null,
};

describe("обновление по кнопке (0.9.0)", () => {
  it("плашка — пока обновление можно поставить или оно ставится", () => {
    expect(bannerVisible(base)).toBe(false);
    expect(bannerVisible({ ...base, stage: "latest" })).toBe(false);
    expect(bannerVisible({ ...base, stage: "available", version: "0.9.1" })).toBe(true);
    expect(bannerVisible({ ...base, stage: "downloading", version: "0.9.1" })).toBe(true);
    expect(bannerVisible({ ...base, stage: "installing", version: "0.9.1" })).toBe(true);
    // Не удалось проверить — это для настроек, а не повод для плашки.
    expect(bannerVisible({ ...base, stage: "error", error: "offline" })).toBe(false);
    expect(bannerVisible({ ...base, stage: "error", error: "signature", version: "0.9.1" })).toBe(true);
  });

  it("сколько скачано", () => {
    setLanguage("ru");
    expect(progress({ ...base, received: 450, total: 1000 })).toBe("45 %");
    expect(progress({ ...base, received: 1000, total: 1000 })).toBe("100 %");
    expect(progress({ ...base, received: 12.3 * 1024 * 1024 })).toBe("12,3 МБ");
    expect(fraction({ ...base, received: 250, total: 1000 })).toBe(0.25);
    expect(fraction({ ...base, received: 250 })).toBeNull();
  });

  it("слова о состоянии", () => {
    setLanguage("ru");
    expect(statusText({ ...base, stage: "available", version: "0.9.1" })).toBe("Доступно обновление 0.9.1");
    expect(statusText({ ...base, stage: "error", error: "offline" })).toBe("Не удалось проверить: нет связи с сервером");
    expect(statusText({ ...base, stage: "error", error: "signature", version: "0.9.1" })).toBe(
      "Обновление не поставилось: подпись не сошлась — не ставлю",
    );
    expect(reason("что-то новое")).toBe("что-то пошло не так");
    expect(reason("notConfigured")).toBe("сервер ещё не раздаёт обновления — обновите сервер");
  });
});
