"""Темы оформления (0.10.0): пишет палитры и свой акцентный цвет из themes.json
в код компьютера и телефона — чтобы обе программы выглядели одинаково.

Здесь же образец расчёта своего цвета: по нему считаются примеры, с которыми
сверяются реализации на TypeScript и Kotlin. Запуск из корня репозитория:

    python3 tools/themes/gen.py            # записать
    python3 tools/themes/gen.py --check    # только сверить
"""
import json
import math
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = Path(__file__).resolve().parent / "themes.json"
TS = ROOT / "windows" / "src" / "lib" / "themes.gen.ts"
KT = ROOT / "android" / "app" / "src" / "main" / "java" / "com" / "programulsky" / "forgetmenot" / "ui" / "theme" / "Palettes.kt"

COLORS = ("paper", "surface", "surface2", "ink", "ink2", "ink3", "line", "accent", "accentSoft", "onAccent",
          "calm", "soon", "pressing", "burning", "overdue", "ok")
HEX = re.compile(r"^#[0-9A-F]{6}$")
NOTE = "Сгенерировано tools/themes/gen.py из tools/themes/themes.json — руками не править."

DATA = json.loads(SOURCE.read_text(encoding="utf-8"))
A = DATA["accent"]


def check_source() -> None:
    for mode in ("light", "dark"):
        for key, palette in DATA[mode].items():
            assert re.fullmatch(r"[a-z]+", key), key
            assert set(palette) == set(COLORS), (key, set(COLORS) ^ set(palette))
            for name, value in palette.items():
                assert HEX.match(value), (key, name, value)
    for value in A["presets"] + A["extraVectors"] + [A["onDark"], A["onLight"]]:
        assert HEX.match(value), value


# ------------------------------------------------------------ образец расчёта
# Те же шаги и те же округления, что в windows/src/lib/themes.ts и Accent.kt:
# округление — floor(x + 0.5), не «к чётному».

def rgb(value: str) -> tuple[int, int, int]:
    return int(value[1:3], 16), int(value[3:5], 16), int(value[5:7], 16)


def hex_of(r: int, g: int, b: int) -> str:
    return f"#{r:02X}{g:02X}{b:02X}"


def channel(v: int) -> float:
    c = v / 255
    return c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4


def luminance(value: str) -> float:
    r, g, b = rgb(value)
    return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)


def contrast(a: str, b: str) -> float:
    la, lb = luminance(a), luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)


def to_hsl(value: str) -> tuple[float, float, float]:
    r, g, b = (v / 255 for v in rgb(value))
    hi, lo = max(r, g, b), min(r, g, b)
    light = (hi + lo) / 2
    if hi == lo:
        return 0.0, 0.0, light
    d = hi - lo
    sat = d / (2 - hi - lo) if light > 0.5 else d / (hi + lo)
    if hi == r:
        hue = (g - b) / d + (6 if g < b else 0)
    elif hi == g:
        hue = (b - r) / d + 2
    else:
        hue = (r - g) / d + 4
    return hue / 6, sat, light


def hue_part(p: float, q: float, t: float) -> float:
    if t < 0:
        t += 1
    if t > 1:
        t -= 1
    if t < 1 / 6:
        return p + (q - p) * 6 * t
    if t < 1 / 2:
        return q
    if t < 2 / 3:
        return p + (q - p) * (2 / 3 - t) * 6
    return p


def round255(x: float) -> int:
    return min(255, max(0, math.floor(x * 255 + 0.5)))


def from_hsl(h: float, s: float, light: float) -> str:
    if s == 0:
        v = round255(light)
        return hex_of(v, v, v)
    q = light * (1 + s) if light < 0.5 else light + s - light * s
    p = 2 * light - q
    return hex_of(round255(hue_part(p, q, h + 1 / 3)), round255(hue_part(p, q, h)), round255(hue_part(p, q, h - 1 / 3)))


def readable(accent: str, paper: str, dark: bool) -> str:
    """Свой цвет, который видно на фоне: светлее на тёмной теме, темнее на светлой."""
    if contrast(accent, paper) >= A["minContrast"]:
        return accent
    h, s, light = to_hsl(accent)
    sign = 1 if dark else -1
    current = accent
    for i in range(1, A["maxSteps"] + 1):
        current = from_hsl(h, s, min(1.0, max(0.0, light + sign * A["step"] * i)))
        if contrast(current, paper) >= A["minContrast"]:
            return current
    return current


def soft(accent: str, surface: str) -> str:
    """Мягкий оттенок акцента — для выбранного пункта и включённых меток."""
    a, s = rgb(accent), rgb(surface)
    return hex_of(*(math.floor(sv + (av - sv) * A["soft"] + 0.5) for av, sv in zip(a, s)))


def on_accent(accent: str) -> str:
    """Текст на кнопке цвета акцента: тёмный или белый — что контрастнее."""
    return A["onDark"] if contrast(accent, A["onDark"]) >= contrast(accent, A["onLight"]) else A["onLight"]


def vectors() -> list[dict]:
    out = []
    for mode in ("light", "dark"):
        for key, palette in DATA[mode].items():
            for accent in A["presets"] + A["extraVectors"]:
                r = readable(accent, palette["paper"], mode == "dark")
                out.append({"theme": key, "accent": accent, "readable": r, "soft": soft(r, palette["surface"]),
                            "on": on_accent(r)})
    return out


# ------------------------------------------------------------ TypeScript

def ts() -> str:
    lines = [f"// {NOTE}", "", "export interface Palette {", "  dark: boolean;"]
    lines += [f"  {name}: string;" for name in COLORS]
    lines += ["}", ""]
    for mode, kind in (("light", "LightThemeId"), ("dark", "DarkThemeId")):
        lines.append(f"export type {kind} = {' | '.join(json.dumps(k) for k in DATA[mode])};")
    lines.append("")
    for mode, kind in (("light", "LightThemeId"), ("dark", "DarkThemeId")):
        name = mode.upper()
        lines.append(f"export const {name}_THEME_IDS: {kind}[] = [{', '.join(json.dumps(k) for k in DATA[mode])}];")
        lines.append(f"export const {name}_THEMES: Record<{kind}, Palette> = {{")
        for key, palette in DATA[mode].items():
            colors = ", ".join(f"{n}: {json.dumps(palette[n])}" for n in COLORS)
            lines.append(f"  {key}: {{ dark: {'true' if mode == 'dark' else 'false'}, {colors} }},")
        lines.append("};")
        lines.append("")
    lines.append("/** Свой акцентный цвет: правила подстройки (см. tools/themes/themes.json). */")
    lines.append("export const ACCENT = {")
    for key in ("minContrast", "step", "maxSteps", "soft"):
        lines.append(f"  {key}: {json.dumps(A[key])},")
    lines.append(f"  onDark: {json.dumps(A['onDark'])},")
    lines.append(f"  onLight: {json.dumps(A['onLight'])},")
    lines.append("} as const;")
    lines.append("")
    lines.append(f"export const ACCENT_PRESETS: string[] = [{', '.join(json.dumps(p) for p in A['presets'])}];")
    lines.append("")
    lines.append("/** Примеры для проверок: свой цвет на теме — что из него получается. */")
    lines.append("export const ACCENT_VECTORS: { theme: string; accent: string; readable: string; soft: string; on: string }[] = [")
    for v in vectors():
        fields = ", ".join(f"{k}: {json.dumps(v[k])}" for k in ("theme", "accent", "readable", "soft", "on"))
        lines.append(f"  {{ {fields} }},")
    lines.append("];")
    return "\n".join(lines) + "\n"


# ------------------------------------------------------------ Kotlin

def kt_color(value: str) -> str:
    return f"Color(0xFF{value[1:]})"


def kt_int(value: str) -> str:
    return f"0x{value[1:]}"


def kt() -> str:
    lines = [f"// {NOTE}", "", "package com.programulsky.forgetmenot.ui.theme", "",
             "import androidx.compose.ui.graphics.Color",
             "import com.programulsky.forgetmenot.data.DarkThemeId",
             "import com.programulsky.forgetmenot.data.LightThemeId", ""]
    for mode, kind, fun in (("light", "LightThemeId", "lightPalette"), ("dark", "DarkThemeId", "darkPalette")):
        lines.append(f"fun {fun}(id: {kind}): Palette = when (id) {{")
        for key, palette in DATA[mode].items():
            lines.append(f"    {kind}.{key.upper()} -> Palette(")
            lines.append(f"        dark = {'true' if mode == 'dark' else 'false'},")
            for n in COLORS:
                lines.append(f"        {n} = {kt_color(palette[n])},")
            lines.append("    )")
        lines.append("}")
        lines.append("")
    lines.append("/** Свой акцентный цвет: правила подстройки (см. tools/themes/themes.json). */")
    lines.append("object AccentRules {")
    lines.append(f"    const val MIN_CONTRAST = {A['minContrast']!r}")
    lines.append(f"    const val STEP = {A['step']!r}")
    lines.append(f"    const val MAX_STEPS = {A['maxSteps']}")
    lines.append(f"    const val SOFT = {A['soft']!r}")
    lines.append(f"    const val ON_DARK = {kt_int(A['onDark'])}")
    lines.append(f"    const val ON_LIGHT = {kt_int(A['onLight'])}")
    lines.append("}")
    lines.append("")
    lines.append("/** Готовые цвета для своего акцента — RGB без прозрачности. */")
    lines.append(f"val ACCENT_PRESETS: List<Int> = listOf({', '.join(kt_int(p) for p in A['presets'])})")
    lines.append("")
    lines.append("/** Пример для проверок: свой цвет на теме — что из него получается. */")
    lines.append("data class AccentVector(")
    lines.append("    val theme: String,")
    lines.append("    val dark: Boolean,")
    lines.append("    val paper: Int,")
    lines.append("    val surface: Int,")
    lines.append("    val accent: Int,")
    lines.append("    val readable: Int,")
    lines.append("    val soft: Int,")
    lines.append("    val on: Int,")
    lines.append(")")
    lines.append("")
    lines.append("val ACCENT_VECTORS: List<AccentVector> = listOf(")
    themes = {**DATA["light"], **DATA["dark"]}
    for v in vectors():
        p = themes[v["theme"]]
        dark = "true" if v["theme"] in DATA["dark"] else "false"
        lines.append(f"    AccentVector(\"{v['theme']}\", {dark}, {kt_int(p['paper'])}, {kt_int(p['surface'])}, "
                     f"{kt_int(v['accent'])}, {kt_int(v['readable'])}, {kt_int(v['soft'])}, {kt_int(v['on'])}),")
    lines.append(")")
    return "\n".join(lines) + "\n"


def main() -> None:
    check_source()
    outputs = {TS: ts(), KT: kt()}
    if "--check" in sys.argv:
        same = all(path.exists() and path.read_text(encoding="utf-8") == text for path, text in outputs.items())
        print("совпадают" if same else "РАСХОДЯТСЯ — запустите без --check")
        sys.exit(0 if same else 1)
    for path, text in outputs.items():
        path.write_text(text, encoding="utf-8")
        print(f"записано: {path.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
