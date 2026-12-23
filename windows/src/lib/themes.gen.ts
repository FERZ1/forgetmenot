// Сгенерировано tools/themes/gen.py из tools/themes/themes.json — руками не править.

export interface Palette {
  dark: boolean;
  paper: string;
  surface: string;
  surface2: string;
  ink: string;
  ink2: string;
  ink3: string;
  line: string;
  accent: string;
  accentSoft: string;
  onAccent: string;
  calm: string;
  soon: string;
  pressing: string;
  burning: string;
  overdue: string;
  ok: string;
}

export type LightThemeId = "classic" | "ivory";
export type DarkThemeId = "blue" | "mint" | "lavender" | "oled" | "coffee";

export const LIGHT_THEME_IDS: LightThemeId[] = ["classic", "ivory"];
export const LIGHT_THEMES: Record<LightThemeId, Palette> = {
  classic: { dark: false, paper: "#F2F5FA", surface: "#FFFFFF", surface2: "#E9EEF6", ink: "#121926", ink2: "#4A5869", ink3: "#7E8B9D", line: "#DCE3ED", accent: "#2F5FC4", accentSoft: "#DEE8FA", onAccent: "#FFFFFF", calm: "#8FB4E8", soon: "#D9A422", pressing: "#D97A1E", burning: "#C63B33", overdue: "#8E2B25", ok: "#2A8A5F" },
  ivory: { dark: false, paper: "#F8F6F0", surface: "#FFFDF8", surface2: "#F0EDE4", ink: "#1F1E1A", ink2: "#57534A", ink3: "#8A857B", line: "#E4DFD3", accent: "#17654F", accentSoft: "#DDEBE4", onAccent: "#FFFFFF", calm: "#86A9C7", soon: "#C9971E", pressing: "#CF7420", burning: "#C0392F", overdue: "#8A2C25", ok: "#2A8A5F" },
};

export const DARK_THEME_IDS: DarkThemeId[] = ["blue", "mint", "lavender", "oled", "coffee"];
export const DARK_THEMES: Record<DarkThemeId, Palette> = {
  blue: { dark: true, paper: "#0B1018", surface: "#131B26", surface2: "#1A2431", ink: "#E3E9F2", ink2: "#A0AEC2", ink3: "#74839A", line: "#242F3D", accent: "#77A6F2", accentSoft: "#1A2943", onAccent: "#0B1018", calm: "#5C86C9", soon: "#E3B848", pressing: "#E8923E", burning: "#E4675C", overdue: "#B4514A", ok: "#4FB585" },
  mint: { dark: true, paper: "#16181B", surface: "#1E2124", surface2: "#262A2E", ink: "#E7E9EB", ink2: "#A8AFB5", ink3: "#7B838A", line: "#30353A", accent: "#80DEC0", accentSoft: "#1E3832", onAccent: "#16181B", calm: "#5B9BC4", soon: "#E3B848", pressing: "#E8923E", burning: "#E4675C", overdue: "#B4514A", ok: "#4FB585" },
  lavender: { dark: true, paper: "#1B1722", surface: "#231E2C", surface2: "#2B2536", ink: "#EDE8F5", ink2: "#B4ABC6", ink3: "#877D99", line: "#352E42", accent: "#C6ABFF", accentSoft: "#372D4F", onAccent: "#1B1722", calm: "#7F8FD6", soon: "#E3B848", pressing: "#E8923E", burning: "#E4675C", overdue: "#B4514A", ok: "#4FB585" },
  oled: { dark: true, paper: "#000000", surface: "#0B0C0F", surface2: "#15171C", ink: "#E6E9EE", ink2: "#A2A8B3", ink3: "#717885", line: "#1E2128", accent: "#82AAFF", accentSoft: "#142138", onAccent: "#000000", calm: "#5C86C9", soon: "#E3B848", pressing: "#E8923E", burning: "#E4675C", overdue: "#B4514A", ok: "#4FB585" },
  coffee: { dark: true, paper: "#1C1917", surface: "#25211E", surface2: "#2E2925", ink: "#F1EAE3", ink2: "#BFB2A6", ink3: "#8F8278", line: "#39322C", accent: "#E5B98C", accentSoft: "#3D3023", onAccent: "#1C1917", calm: "#7E9CC4", soon: "#E3B848", pressing: "#E8923E", burning: "#E4675C", overdue: "#B4514A", ok: "#4FB585" },
};

/** Свой акцентный цвет: правила подстройки (см. tools/themes/themes.json). */
export const ACCENT = {
  minContrast: 3.0,
  step: 0.02,
  maxSteps: 50,
  soft: 0.14,
  onDark: "#0B1018",
  onLight: "#FFFFFF",
} as const;

export const ACCENT_PRESETS: string[] = ["#77A6F2", "#80DEC0", "#C6ABFF", "#E5B98C", "#17654F", "#2F5FC4", "#F2A65A", "#F07178", "#E879B9", "#5FC3E4", "#9BCB6A", "#FFD166"];

/** Примеры для проверок: свой цвет на теме — что из него получается. */
export const ACCENT_VECTORS: { theme: string; accent: string; readable: string; soft: string; on: string }[] = [
  { theme: "classic", accent: "#77A6F2", readable: "#4888EE", soft: "#E5EEFD", on: "#0B1018" },
  { theme: "classic", accent: "#80DEC0", readable: "#299C77", soft: "#E1F1EC", on: "#0B1018" },
  { theme: "classic", accent: "#C6ABFF", readable: "#9C6EFF", soft: "#F1EBFF", on: "#0B1018" },
  { theme: "classic", accent: "#E5B98C", readable: "#C97C2D", soft: "#F7EDE2", on: "#0B1018" },
  { theme: "classic", accent: "#17654F", readable: "#17654F", soft: "#DFE9E6", on: "#FFFFFF" },
  { theme: "classic", accent: "#2F5FC4", readable: "#2F5FC4", soft: "#E2E9F7", on: "#FFFFFF" },
  { theme: "classic", accent: "#F2A65A", readable: "#D57311", soft: "#F9EBDE", on: "#0B1018" },
  { theme: "classic", accent: "#F07178", readable: "#ED555E", soft: "#FCE7E8", on: "#0B1018" },
  { theme: "classic", accent: "#E879B9", readable: "#E256A7", soft: "#FBE7F3", on: "#0B1018" },
  { theme: "classic", accent: "#5FC3E4", readable: "#2096BD", soft: "#E0F0F6", on: "#0B1018" },
  { theme: "classic", accent: "#9BCB6A", readable: "#689936", soft: "#EAF1E3", on: "#0B1018" },
  { theme: "classic", accent: "#FFD166", readable: "#B88000", soft: "#F5EDDB", on: "#0B1018" },
  { theme: "classic", accent: "#000000", readable: "#000000", soft: "#DBDBDB", on: "#FFFFFF" },
  { theme: "classic", accent: "#FFFFFF", readable: "#8A8A8A", soft: "#EFEFEF", on: "#0B1018" },
  { theme: "classic", accent: "#123456", readable: "#123456", soft: "#DEE3E7", on: "#FFFFFF" },
  { theme: "classic", accent: "#808080", readable: "#808080", soft: "#EDEDED", on: "#0B1018" },
  { theme: "classic", accent: "#FF0000", readable: "#FF0000", soft: "#FFDBDB", on: "#0B1018" },
  { theme: "classic", accent: "#0000FF", readable: "#0000FF", soft: "#DBDBFF", on: "#FFFFFF" },
  { theme: "ivory", accent: "#77A6F2", readable: "#528EEE", soft: "#E7EDF7", on: "#0B1018" },
  { theme: "ivory", accent: "#80DEC0", readable: "#299C77", soft: "#E1EFE6", on: "#0B1018" },
  { theme: "ivory", accent: "#C6ABFF", readable: "#9C6EFF", soft: "#F1E9F9", on: "#0B1018" },
  { theme: "ivory", accent: "#E5B98C", readable: "#C97C2D", soft: "#F7EBDC", on: "#0B1018" },
  { theme: "ivory", accent: "#17654F", readable: "#17654F", soft: "#DFE8E0", on: "#FFFFFF" },
  { theme: "ivory", accent: "#2F5FC4", readable: "#2F5FC4", soft: "#E2E7F1", on: "#FFFFFF" },
  { theme: "ivory", accent: "#F2A65A", readable: "#D57311", soft: "#F9EAD8", on: "#0B1018" },
  { theme: "ivory", accent: "#F07178", readable: "#EE5F66", soft: "#FDE7E4", on: "#0B1018" },
  { theme: "ivory", accent: "#E879B9", readable: "#E256A7", soft: "#FBE6ED", on: "#0B1018" },
  { theme: "ivory", accent: "#5FC3E4", readable: "#2096BD", soft: "#E0EFF0", on: "#0B1018" },
  { theme: "ivory", accent: "#9BCB6A", readable: "#689936", soft: "#EAEFDD", on: "#0B1018" },
  { theme: "ivory", accent: "#FFD166", readable: "#B88000", soft: "#F5ECD5", on: "#0B1018" },
  { theme: "ivory", accent: "#000000", readable: "#000000", soft: "#DBDAD5", on: "#FFFFFF" },
  { theme: "ivory", accent: "#FFFFFF", readable: "#8A8A8A", soft: "#EFEDE9", on: "#0B1018" },
  { theme: "ivory", accent: "#123456", readable: "#123456", soft: "#DEE1E1", on: "#FFFFFF" },
  { theme: "ivory", accent: "#808080", readable: "#808080", soft: "#EDECE7", on: "#0B1018" },
  { theme: "ivory", accent: "#FF0000", readable: "#FF0000", soft: "#FFDAD5", on: "#0B1018" },
  { theme: "ivory", accent: "#0000FF", readable: "#0000FF", soft: "#DBDAF9", on: "#FFFFFF" },
  { theme: "blue", accent: "#77A6F2", readable: "#77A6F2", soft: "#212E43", on: "#0B1018" },
  { theme: "blue", accent: "#80DEC0", readable: "#80DEC0", soft: "#22363C", on: "#0B1018" },
  { theme: "blue", accent: "#C6ABFF", readable: "#C6ABFF", soft: "#2C2F44", on: "#0B1018" },
  { theme: "blue", accent: "#E5B98C", readable: "#E5B98C", soft: "#303134", on: "#0B1018" },
  { theme: "blue", accent: "#17654F", readable: "#196D55", soft: "#14262D", on: "#FFFFFF" },
  { theme: "blue", accent: "#2F5FC4", readable: "#2F5FC4", soft: "#17253C", on: "#FFFFFF" },
  { theme: "blue", accent: "#F2A65A", readable: "#F2A65A", soft: "#322E2D", on: "#0B1018" },
  { theme: "blue", accent: "#F07178", readable: "#F07178", soft: "#322731", on: "#0B1018" },
  { theme: "blue", accent: "#E879B9", readable: "#E879B9", soft: "#31283B", on: "#0B1018" },
  { theme: "blue", accent: "#5FC3E4", readable: "#5FC3E4", soft: "#1E3341", on: "#0B1018" },
  { theme: "blue", accent: "#9BCB6A", readable: "#9BCB6A", soft: "#263430", on: "#0B1018" },
  { theme: "blue", accent: "#FFD166", readable: "#FFD166", soft: "#34342F", on: "#0B1018" },
  { theme: "blue", accent: "#000000", readable: "#616161", soft: "#1E252E", on: "#FFFFFF" },
  { theme: "blue", accent: "#FFFFFF", readable: "#FFFFFF", soft: "#343B44", on: "#0B1018" },
  { theme: "blue", accent: "#123456", readable: "#2262A2", soft: "#152537", on: "#FFFFFF" },
  { theme: "blue", accent: "#808080", readable: "#808080", soft: "#222933", on: "#0B1018" },
  { theme: "blue", accent: "#FF0000", readable: "#FF0000", soft: "#341721", on: "#0B1018" },
  { theme: "blue", accent: "#0000FF", readable: "#3D3DFF", soft: "#192044", on: "#FFFFFF" },
  { theme: "mint", accent: "#77A6F2", readable: "#77A6F2", soft: "#2A3441", on: "#0B1018" },
  { theme: "mint", accent: "#80DEC0", readable: "#80DEC0", soft: "#2C3B3A", on: "#0B1018" },
  { theme: "mint", accent: "#C6ABFF", readable: "#C6ABFF", soft: "#363443", on: "#0B1018" },
  { theme: "mint", accent: "#E5B98C", readable: "#E5B98C", soft: "#3A3633", on: "#0B1018" },
  { theme: "mint", accent: "#17654F", readable: "#1B765C", soft: "#1E2D2C", on: "#FFFFFF" },
  { theme: "mint", accent: "#2F5FC4", readable: "#2F5FC4", soft: "#202A3A", on: "#FFFFFF" },
  { theme: "mint", accent: "#F2A65A", readable: "#F2A65A", soft: "#3C342C", on: "#0B1018" },
  { theme: "mint", accent: "#F07178", readable: "#F07178", soft: "#3B2C30", on: "#0B1018" },
  { theme: "mint", accent: "#E879B9", readable: "#E879B9", soft: "#3A2D39", on: "#0B1018" },
  { theme: "mint", accent: "#5FC3E4", readable: "#5FC3E4", soft: "#27383F", on: "#0B1018" },
  { theme: "mint", accent: "#9BCB6A", readable: "#9BCB6A", soft: "#30392E", on: "#0B1018" },
  { theme: "mint", accent: "#FFD166", readable: "#FFD166", soft: "#3E3A2D", on: "#0B1018" },
  { theme: "mint", accent: "#000000", readable: "#666666", soft: "#282B2D", on: "#FFFFFF" },
  { theme: "mint", accent: "#FFFFFF", readable: "#FFFFFF", soft: "#3E4043", on: "#0B1018" },
  { theme: "mint", accent: "#123456", readable: "#2467AA", soft: "#1F2B37", on: "#FFFFFF" },
  { theme: "mint", accent: "#808080", readable: "#808080", soft: "#2C2E31", on: "#0B1018" },
  { theme: "mint", accent: "#FF0000", readable: "#FF0000", soft: "#3E1C1F", on: "#0B1018" },
  { theme: "mint", accent: "#0000FF", readable: "#4747FF", soft: "#242643", on: "#FFFFFF" },
  { theme: "lavender", accent: "#77A6F2", readable: "#77A6F2", soft: "#2F3148", on: "#0B1018" },
  { theme: "lavender", accent: "#80DEC0", readable: "#80DEC0", soft: "#303941", on: "#0B1018" },
  { theme: "lavender", accent: "#C6ABFF", readable: "#C6ABFF", soft: "#3A324A", on: "#0B1018" },
  { theme: "lavender", accent: "#E5B98C", readable: "#E5B98C", soft: "#3E3439", on: "#0B1018" },
  { theme: "lavender", accent: "#17654F", readable: "#1B765C", soft: "#222A33", on: "#FFFFFF" },
  { theme: "lavender", accent: "#2F5FC4", readable: "#3163CC", soft: "#252842", on: "#FFFFFF" },
  { theme: "lavender", accent: "#F2A65A", readable: "#F2A65A", soft: "#403132", on: "#0B1018" },
  { theme: "lavender", accent: "#F07178", readable: "#F07178", soft: "#402A37", on: "#0B1018" },
  { theme: "lavender", accent: "#E879B9", readable: "#E879B9", soft: "#3F2B40", on: "#0B1018" },
  { theme: "lavender", accent: "#5FC3E4", readable: "#5FC3E4", soft: "#2B3546", on: "#0B1018" },
  { theme: "lavender", accent: "#9BCB6A", readable: "#9BCB6A", soft: "#343635", on: "#0B1018" },
  { theme: "lavender", accent: "#FFD166", readable: "#FFD166", soft: "#423734", on: "#0B1018" },
  { theme: "lavender", accent: "#000000", readable: "#666666", soft: "#2C2834", on: "#FFFFFF" },
  { theme: "lavender", accent: "#FFFFFF", readable: "#FFFFFF", soft: "#423E4A", on: "#0B1018" },
  { theme: "lavender", accent: "#123456", readable: "#2467AA", soft: "#23283E", on: "#FFFFFF" },
  { theme: "lavender", accent: "#808080", readable: "#808080", soft: "#302C38", on: "#0B1018" },
  { theme: "lavender", accent: "#FF0000", readable: "#FF0000", soft: "#421A26", on: "#0B1018" },
  { theme: "lavender", accent: "#0000FF", readable: "#4747FF", soft: "#28244A", on: "#FFFFFF" },
  { theme: "oled", accent: "#77A6F2", readable: "#77A6F2", soft: "#1A222F", on: "#0B1018" },
  { theme: "oled", accent: "#80DEC0", readable: "#80DEC0", soft: "#1B2928", on: "#0B1018" },
  { theme: "oled", accent: "#C6ABFF", readable: "#C6ABFF", soft: "#252231", on: "#0B1018" },
  { theme: "oled", accent: "#E5B98C", readable: "#E5B98C", soft: "#2A2421", on: "#0B1018" },
  { theme: "oled", accent: "#17654F", readable: "#17654F", soft: "#0D1818", on: "#FFFFFF" },
  { theme: "oled", accent: "#2F5FC4", readable: "#2F5FC4", soft: "#101828", on: "#FFFFFF" },
  { theme: "oled", accent: "#F2A65A", readable: "#F2A65A", soft: "#2B221A", on: "#0B1018" },
  { theme: "oled", accent: "#F07178", readable: "#F07178", soft: "#2B1A1E", on: "#0B1018" },
  { theme: "oled", accent: "#E879B9", readable: "#E879B9", soft: "#2A1B27", on: "#0B1018" },
  { theme: "oled", accent: "#5FC3E4", readable: "#5FC3E4", soft: "#17262D", on: "#0B1018" },
  { theme: "oled", accent: "#9BCB6A", readable: "#9BCB6A", soft: "#1F271C", on: "#0B1018" },
  { theme: "oled", accent: "#FFD166", readable: "#FFD166", soft: "#2D281B", on: "#0B1018" },
  { theme: "oled", accent: "#000000", readable: "#5C5C5C", soft: "#16171A", on: "#FFFFFF" },
  { theme: "oled", accent: "#FFFFFF", readable: "#FFFFFF", soft: "#2D2E31", on: "#0B1018" },
  { theme: "oled", accent: "#123456", readable: "#205D99", soft: "#0E1722", on: "#FFFFFF" },
  { theme: "oled", accent: "#808080", readable: "#808080", soft: "#1B1C1F", on: "#0B1018" },
  { theme: "oled", accent: "#FF0000", readable: "#FF0000", soft: "#2D0A0D", on: "#0B1018" },
  { theme: "oled", accent: "#0000FF", readable: "#3333FF", soft: "#111131", on: "#FFFFFF" },
  { theme: "coffee", accent: "#77A6F2", readable: "#77A6F2", soft: "#30343C", on: "#0B1018" },
  { theme: "coffee", accent: "#80DEC0", readable: "#80DEC0", soft: "#323B35", on: "#0B1018" },
  { theme: "coffee", accent: "#C6ABFF", readable: "#C6ABFF", soft: "#3C343E", on: "#0B1018" },
  { theme: "coffee", accent: "#E5B98C", readable: "#E5B98C", soft: "#40362D", on: "#0B1018" },
  { theme: "coffee", accent: "#17654F", readable: "#1B765C", soft: "#242D27", on: "#FFFFFF" },
  { theme: "coffee", accent: "#2F5FC4", readable: "#3163CC", soft: "#272A36", on: "#FFFFFF" },
  { theme: "coffee", accent: "#F2A65A", readable: "#F2A65A", soft: "#423426", on: "#0B1018" },
  { theme: "coffee", accent: "#F07178", readable: "#F07178", soft: "#412C2B", on: "#0B1018" },
  { theme: "coffee", accent: "#E879B9", readable: "#E879B9", soft: "#402D34", on: "#0B1018" },
  { theme: "coffee", accent: "#5FC3E4", readable: "#5FC3E4", soft: "#2D383A", on: "#0B1018" },
  { theme: "coffee", accent: "#9BCB6A", readable: "#9BCB6A", soft: "#363929", on: "#0B1018" },
  { theme: "coffee", accent: "#FFD166", readable: "#FFD166", soft: "#443A28", on: "#0B1018" },
  { theme: "coffee", accent: "#000000", readable: "#666666", soft: "#2E2B28", on: "#FFFFFF" },
  { theme: "coffee", accent: "#FFFFFF", readable: "#FFFFFF", soft: "#44403E", on: "#0B1018" },
  { theme: "coffee", accent: "#123456", readable: "#256CB3", soft: "#252C33", on: "#FFFFFF" },
  { theme: "coffee", accent: "#808080", readable: "#808080", soft: "#322E2C", on: "#0B1018" },
  { theme: "coffee", accent: "#FF0000", readable: "#FF0000", soft: "#441C1A", on: "#0B1018" },
  { theme: "coffee", accent: "#0000FF", readable: "#4747FF", soft: "#2A263E", on: "#FFFFFF" },
];
