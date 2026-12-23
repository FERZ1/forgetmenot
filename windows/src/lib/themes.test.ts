import { describe, expect, it } from "vitest";
import { ACCENT_VECTORS, DARK_THEMES, LIGHT_THEMES } from "./themes.gen";
import { contrast, cssVariables, isDark, normalizeHex, onAccent, paletteFor, readableAccent, softAccent, withAccent } from "./themes";

const ALL = { ...LIGHT_THEMES, ...DARK_THEMES } as Record<string, (typeof LIGHT_THEMES)["classic"]>;

describe("свой акцентный цвет", () => {
  it("считается так же, как в общем образце (tools/themes)", () => {
    expect(ACCENT_VECTORS.length).toBeGreaterThan(100);
    for (const v of ACCENT_VECTORS) {
      const p = ALL[v.theme];
      const readable = readableAccent(v.accent, p.paper, p.dark);
      expect([v.theme, v.accent, readable]).toEqual([v.theme, v.accent, v.readable]);
      expect(softAccent(readable, p.surface)).toBe(v.soft);
      expect(onAccent(readable)).toBe(v.on);
    }
  });

  it("подправленный цвет видно на фоне темы", () => {
    for (const p of Object.values(ALL)) {
      for (const accent of ["#000000", "#FFFFFF", "#17654F", "#FFD166"]) {
        expect(contrast(readableAccent(accent, p.paper, p.dark), p.paper)).toBeGreaterThanOrEqual(3);
      }
    }
  });

  it("цвет из поля ввода", () => {
    expect(normalizeHex(" #abc ")).toBe("#AABBCC");
    expect(normalizeHex("17654f")).toBe("#17654F");
    expect(normalizeHex("#12345")).toBeNull();
    expect(normalizeHex("синий")).toBeNull();
  });
});

describe("палитра окна", () => {
  const look = { theme: "system" as const, darkTheme: "mint" as const, lightTheme: "ivory" as const, accent: null };

  it("режим выбирает тёмную или светлую тему", () => {
    expect(paletteFor(look, true)).toEqual(DARK_THEMES.mint);
    expect(paletteFor(look, false)).toEqual(LIGHT_THEMES.ivory);
    expect(paletteFor({ ...look, theme: "dark" }, false)).toEqual(DARK_THEMES.mint);
    expect(paletteFor({ ...look, theme: "light" }, true)).toEqual(LIGHT_THEMES.ivory);
    expect(isDark({ theme: "system" }, true)).toBe(true);
  });

  it("неизвестная тема — нынешняя", () => {
    const odd = { ...look, darkTheme: "neon", lightTheme: "sepia" } as unknown as typeof look;
    expect(paletteFor(odd, true)).toEqual(DARK_THEMES.blue);
    expect(paletteFor(odd, false)).toEqual(LIGHT_THEMES.classic);
  });

  it("свой цвет меняет только акцент и то, что от него зависит", () => {
    const p = withAccent(DARK_THEMES.coffee, "#9bcb6a");
    expect(p.accent).toBe("#9BCB6A");
    expect(p.paper).toBe(DARK_THEMES.coffee.paper);
    expect(p.onAccent).toBe("#0B1018");
    expect(withAccent(DARK_THEMES.coffee, "не цвет")).toEqual(DARK_THEMES.coffee);
    expect(withAccent(DARK_THEMES.coffee, null)).toEqual(DARK_THEMES.coffee);
  });

  it("переменные CSS", () => {
    const vars = cssVariables(LIGHT_THEMES.classic);
    expect(vars["--accent"]).toBe("#2F5FC4");
    expect(vars["--on-accent"]).toBe("#FFFFFF");
    expect(vars["--petal"]).toBe(LIGHT_THEMES.classic.calm);
    expect(Object.keys(vars).every((k) => k.startsWith("--"))).toBe(true);
  });
});
