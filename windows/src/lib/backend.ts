// Связь с приложением. В окне приложения — команды и события Tauri; в обычном
// браузере (просмотр вёрстки, снимки экранов) — подставное приложение в памяти.

import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";

const inTauri = typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;

let mock: Promise<typeof import("./mock")> | null = null;
const loadMock = () => (mock ??= import("./mock"));

export async function call<T>(cmd: string, args?: Record<string, unknown>): Promise<T> {
  if (inTauri) return invoke<T>(cmd, args);
  return (await loadMock()).call<T>(cmd, args);
}

/** Подписка на событие приложения; возвращает отписку. */
export async function on<T>(event: string, handler: (payload: T) => void): Promise<() => void> {
  if (inTauri) return listen<T>(event, (e) => handler(e.payload));
  return (await loadMock()).on(event, handler as (payload: unknown) => void);
}

/** Текст ошибки команды: Tauri присылает строку, остальное — как есть. */
export function errorText(e: unknown): string {
  return typeof e === "string" ? e : e instanceof Error ? e.message : String(e);
}
