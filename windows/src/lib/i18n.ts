// Язык экрана: русский или английский; «как в системе» — по языку Windows.

import { en, enPlurals, ru, ruPlurals, type PluralKey, type StringKey } from "./strings";
import type { Language } from "./types";

export type Lang = "ru" | "en";

let lang: Lang = "ru";

export function resolveLanguage(setting: Language): Lang {
  if (setting === "ru" || setting === "en") return setting;
  const system = (typeof navigator !== "undefined" ? navigator.language : "ru").toLowerCase();
  return system.startsWith("en") ? "en" : "ru";
}

export function setLanguage(setting: Language): Lang {
  lang = resolveLanguage(setting);
  if (typeof document !== "undefined") document.documentElement.lang = lang;
  return lang;
}

export function currentLang(): Lang {
  return lang;
}

export function locale(): string {
  return lang === "ru" ? "ru-RU" : "en-GB";
}

function fill(text: string, args: (string | number)[]): string {
  return text.replace(/\{(\d)\}/g, (_, i) => String(args[Number(i)] ?? ""));
}

export function t(key: StringKey, ...args: (string | number)[]): string {
  const table = lang === "ru" ? ru : en;
  return fill(table[key] ?? ru[key] ?? key, args);
}

export function plural(key: PluralKey, n: number): string {
  const forms: Record<string, string> = lang === "ru" ? ruPlurals[key] : enPlurals[key];
  const category = new Intl.PluralRules(locale()).select(n);
  return fill(forms[category] ?? forms.other, [n]);
}
