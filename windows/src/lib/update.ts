// Обновление по кнопке (0.9.0): что показать на экране. Проверку и установку
// ведёт программа (src-tauri/src/update.rs) — здесь только слова.

import { currentLang, t } from "./i18n";
import type { StringKey } from "./strings";
import type { UpdateState } from "./types";

/** Плашка над списками — пока обновление можно поставить или оно ставится. */
export const bannerVisible = (u: UpdateState): boolean =>
  u.stage === "available" ||
  u.stage === "downloading" ||
  u.stage === "installing" ||
  (u.stage === "error" && u.version !== null);

/** Сколько скачано: «45 %», а если размер неизвестен — «12,3 МБ». */
export function progress(u: UpdateState): string {
  if (u.total && u.total > 0) return `${Math.min(100, Math.floor((u.received * 100) / u.total))} %`;
  const en = currentLang() === "en";
  const mb = (u.received / 1024 / 1024).toLocaleString(en ? "en-GB" : "ru-RU", {
    maximumFractionDigits: 1,
    minimumFractionDigits: 1,
  });
  return `${mb} ${en ? "MB" : "МБ"}`;
}

/** Доля скачанного для полоски, 0…1; размер неизвестен — null. */
export const fraction = (u: UpdateState): number | null =>
  u.total && u.total > 0 ? Math.min(1, u.received / u.total) : null;

const REASONS: Record<string, StringKey> = {
  notSignedIn: "update_err_signed_out",
  needsLogin: "update_err_needs_login",
  offline: "update_err_offline",
  notConfigured: "update_err_server_old",
  server: "update_err_server",
  foreign: "update_err_foreign",
  signature: "update_err_signature",
  download: "update_err_download",
  install: "update_err_install",
};

/** Почему не вышло — словами. */
export const reason = (code: string | null): string => t(REASONS[code ?? ""] ?? "update_err_unknown");

/** Строка о состоянии — для настроек и плашки. */
export function statusText(u: UpdateState): string {
  switch (u.stage) {
    case "off":
      return t("update_off");
    case "checking":
      return t("update_checking");
    case "latest":
      return t("update_latest");
    case "available":
      return t("update_available", u.version ?? "");
    case "downloading":
      return t("update_downloading", progress(u));
    case "installing":
      return t("update_installing");
    case "error":
      // Ошибка установки (версия известна) — «не поставилось», иначе — «не удалось проверить».
      return u.version !== null ? t("update_failed", reason(u.error)) : t("update_check_failed", reason(u.error));
    default:
      return "";
  }
}
