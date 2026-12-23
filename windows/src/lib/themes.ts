// Темы оформления (0.10.0): режим «как в системе / светлая / тёмная», тёмная и
// светлая тема на выбор и свой акцентный цвет поверх. Палитры — общие с
// телефоном (tools/themes), расчёт своего цвета — тот же, что в gen.py и на
// телефоне: проверяется по общим примерам.

import { ACCENT, DARK_THEMES, LIGHT_THEMES, type DarkThemeId, type LightThemeId, type Palette } from "./themes.gen";

export type { DarkThemeId, LightThemeId, Palette };

const HEX = /^#[0-9A-F]{6}$/;

/** «#abc», «abc123», « #ABC123 » → «#AABBCC» / «#ABC123»; не цвет — null. */
export function normalizeHex(value: string): string | null {
  let v = value.trim().toUpperCase();
  if (!v.startsWith("#")) v = `#${v}`;
  if (/^#[0-9A-F]{3}$/.test(v)) v = `#${v[1]}${v[1]}${v[2]}${v[2]}${v[3]}${v[3]}`;
  return HEX.test(v) ? v : null;
}

function rgb(value: string): [number, number, number] {
  return [parseInt(value.slice(1, 3), 16), parseInt(value.slice(3, 5), 16), parseInt(value.slice(5, 7), 16)];
}

function hexOf(r: number, g: number, b: number): string {
  return `#${[r, g, b].map((v) => v.toString(16).toUpperCase().padStart(2, "0")).join("")}`;
}

function channel(v: number): number {
  const c = v / 255;
  return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
}

function luminance(value: string): number {
  const [r, g, b] = rgb(value);
  return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
}

export function contrast(a: string, b: string): number {
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

function toHsl(value: string): [number, number, number] {
  const [r, g, b] = rgb(value).map((v) => v / 255);
  const hi = Math.max(r, g, b);
  const lo = Math.min(r, g, b);
  const light = (hi + lo) / 2;
  if (hi === lo) return [0, 0, light];
  const d = hi - lo;
  const sat = light > 0.5 ? d / (2 - hi - lo) : d / (hi + lo);
  let hue: number;
  if (hi === r) hue = (g - b) / d + (g < b ? 6 : 0);
  else if (hi === g) hue = (b - r) / d + 2;
  else hue = (r - g) / d + 4;
  return [hue / 6, sat, light];
}

function huePart(p: number, q: number, t: number): number {
  if (t < 0) t += 1;
  if (t > 1) t -= 1;
  if (t < 1 / 6) return p + (q - p) * 6 * t;
  if (t < 1 / 2) return q;
  if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
  return p;
}

/** Округление как в gen.py и на телефоне: floor(x + 0.5), не «к чётному». */
const round255 = (x: number) => Math.min(255, Math.max(0, Math.floor(x * 255 + 0.5)));

function fromHsl(h: number, s: number, light: number): string {
  if (s === 0) {
    const v = round255(light);
    return hexOf(v, v, v);
  }
  const q = light < 0.5 ? light * (1 + s) : light + s - light * s;
  const p = 2 * light - q;
  return hexOf(round255(huePart(p, q, h + 1 / 3)), round255(huePart(p, q, h)), round255(huePart(p, q, h - 1 / 3)));
}

/** Свой цвет, который видно на фоне темы: светлее на тёмной, темнее на светлой. */
export function readableAccent(accent: string, paper: string, dark: boolean): string {
  if (contrast(accent, paper) >= ACCENT.minContrast) return accent;
  const [h, s, light] = toHsl(accent);
  const sign = dark ? 1 : -1;
  let current = accent;
  for (let i = 1; i <= ACCENT.maxSteps; i++) {
    current = fromHsl(h, s, Math.min(1, Math.max(0, light + sign * ACCENT.step * i)));
    if (contrast(current, paper) >= ACCENT.minContrast) return current;
  }
  return current;
}

/** Мягкий оттенок акцента — для выбранного пункта и включённых меток. */
export function softAccent(accent: string, surface: string): string {
  const a = rgb(accent);
  const s = rgb(surface);
  const mix = (i: number) => Math.floor(s[i] + (a[i] - s[i]) * ACCENT.soft + 0.5);
  return hexOf(mix(0), mix(1), mix(2));
}

/** Текст на кнопке цвета акцента: тёмный или белый — что контрастнее. */
export function onAccent(accent: string): string {
  return contrast(accent, ACCENT.onDark) >= contrast(accent, ACCENT.onLight) ? ACCENT.onDark : ACCENT.onLight;
}

/** Своя тема поверх выбранной: подправленный акцент и всё, что от него зависит. */
export function withAccent(palette: Palette, accent: string | null): Palette {
  const own = accent ? normalizeHex(accent) : null;
  if (!own) return palette;
  const readable = readableAccent(own, palette.paper, palette.dark);
  return { ...palette, accent: readable, accentSoft: softAccent(readable, palette.surface), onAccent: onAccent(readable) };
}

export interface LookSettings {
  theme: "system" | "light" | "dark";
  darkTheme: DarkThemeId;
  lightTheme: LightThemeId;
  accent: string | null;
}

export function isDark(look: Pick<LookSettings, "theme">, systemDark: boolean): boolean {
  return look.theme === "dark" || (look.theme === "system" && systemDark);
}

/** Семейство темы: тёмные или светлые. */
export type ThemeFamily = "dark" | "light";

/**
 * Нажатие на карточку темы (0.10.1): тема включается сразу. Если на экране сейчас
 * другое семейство, режим переключается на семейство этой темы; «Как в системе»
 * остаётся, только если система и так показывает это семейство.
 */
export function pickTheme(
  look: Pick<LookSettings, "theme">,
  family: ThemeFamily,
  id: DarkThemeId | LightThemeId,
  systemDark: boolean,
): Partial<LookSettings> {
  const patch: Partial<LookSettings> = family === "dark" ? { darkTheme: id as DarkThemeId } : { lightTheme: id as LightThemeId };
  if (isDark(look, systemDark) !== (family === "dark")) patch.theme = family;
  return patch;
}

/**
 * Как показать карточку темы: «active» — она на экране; «standby» — выбрана для
 * другого оформления системы и включится сама (только в режиме «Как в системе»);
 * null — не выбрана или сейчас не действует.
 */
export function themeCardState(
  look: Omit<LookSettings, "accent">,
  family: ThemeFamily,
  id: DarkThemeId | LightThemeId,
  systemDark: boolean,
): "active" | "standby" | null {
  const chosen = family === "dark" ? look.darkTheme === id : look.lightTheme === id;
  if (!chosen) return null;
  if (isDark(look, systemDark) === (family === "dark")) return "active";
  return look.theme === "system" ? "standby" : null;
}

/** Палитра окна: тёмная или светлая тема по режиму, свой цвет поверх. */
export function paletteFor(look: LookSettings, systemDark: boolean): Palette {
  const base = isDark(look, systemDark) ? DARK_THEMES[look.darkTheme] ?? DARK_THEMES.blue : LIGHT_THEMES[look.lightTheme] ?? LIGHT_THEMES.classic;
  return withAccent(base, look.accent);
}

/** Переменные CSS окна из палитры. */
export function cssVariables(p: Palette): Record<string, string> {
  return {
    "--paper": p.paper,
    "--surface": p.surface,
    "--surface2": p.surface2,
    "--ink": p.ink,
    "--ink2": p.ink2,
    "--ink3": p.ink3,
    "--line": p.line,
    "--accent": p.accent,
    "--accent-soft": p.accentSoft,
    "--on-accent": p.onAccent,
    "--calm": p.calm,
    "--soon": p.soon,
    "--pressing": p.pressing,
    "--burning": p.burning,
    "--overdue": p.overdue,
    "--ok": p.ok,
    "--petal": p.calm,
    "--eye": p.soon,
    "--shadow": p.dark ? "0 6px 24px rgba(0, 0, 0, 0.45)" : "0 6px 24px rgba(18, 25, 38, 0.16)",
  };
}

/** Применить палитру ко всему окну. */
export function applyPalette(p: Palette): void {
  const root = document.documentElement;
  root.dataset.theme = p.dark ? "dark" : "light";
  root.style.colorScheme = p.dark ? "dark" : "light";
  for (const [name, value] of Object.entries(cssVariables(p))) root.style.setProperty(name, value);
}
