// Настройки (0.10.0 — по разделам): общие, оформление, уведомления, ИИ, Telegram,
// синхронизация, интеграции, горячие клавиши, о приложении.

import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from "react";
import { call, errorText } from "../../lib/backend";
import * as F from "../../lib/format";
import { t } from "../../lib/i18n";
import type { StringKey } from "../../lib/strings";
import { normalizeHex, paletteFor, pickTheme, themeCardState, withAccent, type DarkThemeId, type LightThemeId, type Palette } from "../../lib/themes";
import { ACCENT_PRESETS, DARK_THEME_IDS, DARK_THEMES, LIGHT_THEME_IDS, LIGHT_THEMES } from "../../lib/themes.gen";
import { dayOf } from "../../lib/time";
import type { Corner, FeedState, ImportResult, Settings, Snapshot, StartScreen, TelegramSettings, TelegramState } from "../../lib/types";
import { CORNERS, RING_CHOICES, START_SCREENS, startView } from "../../lib/types";
import * as U from "../../lib/update";
import { nextZoom } from "../../lib/zoom";
import { useApp } from "../App";
import { AiSettingsSection, useAiState } from "../ai";
import { Chip, Confirm, Switch, TopBar, installUpdate, serverHost, syncStatusText } from "../components";
import { IconBell, IconChevron, IconCloud, IconGear, IconInfo, IconKeyboard, IconLink, IconPalette, IconSend, IconSparkle } from "../icons";
import { isServer, serversVisible } from "../../lib/servers";
import { formatTime, parseTime, TimeField } from "../picker";

function Section({ title }: { title: string }) {
  return <div className="settings-section">{title}</div>;
}

function durationLabel(seconds: number): string {
  return seconds < 60 ? t("unit_seconds", seconds) : t("unit_minutes", seconds / 60);
}

/** Имя клавиши для горячей клавиши — так, как его понимает приложение. */
function keyName(e: KeyboardEvent): string | null {
  const code = e.code;
  if (/^Key[A-Z]$/.test(code)) return code.slice(3);
  if (/^Digit[0-9]$/.test(code)) return code.slice(5);
  if (/^F([1-9]|1[0-2])$/.test(code)) return code;
  const named: Record<string, string> = {
    Space: "Space",
    Backquote: "`",
    Minus: "-",
    Equal: "=",
    BracketLeft: "[",
    BracketRight: "]",
    Backslash: "\\",
    Semicolon: ";",
    Quote: "'",
    Comma: ",",
    Period: ".",
    Slash: "/",
    Insert: "Insert",
    Home: "Home",
    End: "End",
    PageUp: "PageUp",
    PageDown: "PageDown",
  };
  return named[code] ?? null;
}

function feedError(e: unknown): string {
  switch (errorText(e)) {
    case "notSignedIn":
    case "needsLogin":
      return t("feed_needs_server");
    case "offline":
      return t("feed_offline");
    default:
      return t("feed_failed");
  }
}

const moment = (ms: number) => `${F.shortDate(dayOf(ms))}, ${F.time(ms)}`;

/** Ссылка для календаря (.ics): выключена, пока не включат; ссылка видна один раз. */
function FeedSection() {
  const [state, setState] = useState<FeedState | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [link, setLink] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);
  const [busy, setBusy] = useState(false);
  const [confirm, setConfirm] = useState<"new" | "off" | null>(null);
  const linkRef = useRef<HTMLInputElement>(null);

  const load = () =>
    call<FeedState>("feed_state")
      .then((s) => (setState(s), setProblem(null)))
      .catch((e) => setProblem(feedError(e)));
  useEffect(() => {
    load();
  }, []);

  const create = async () => {
    setBusy(true);
    try {
      setLink(await call<string>("feed_create"));
      setCopied(false);
      await load();
    } catch (e) {
      setProblem(feedError(e));
    } finally {
      setBusy(false);
    }
  };
  const disable = async () => {
    setBusy(true);
    try {
      await call("feed_delete");
      setLink(null);
      await load();
    } catch (e) {
      setProblem(feedError(e));
    } finally {
      setBusy(false);
    }
  };
  const copy = async () => {
    if (!link) return;
    try {
      await navigator.clipboard.writeText(link);
    } catch {
      linkRef.current?.select();
      document.execCommand("copy");
    }
    setCopied(true);
  };

  return (
    <>
      <div className="hint first">{t("feed_intro")}</div>
      {problem && <div className="hint warn">{problem}</div>}
      {link && (
        <>
          <div className="feed-link">
            <input ref={linkRef} className="field" readOnly value={link} onFocus={(e) => e.target.select()} aria-label={t("feed_title")} />
            <button className="btn primary" onClick={copy}>
              {copied ? t("feed_copied") : t("feed_copy")}
            </button>
          </div>
          <div className="hint">{t("feed_link_once")}</div>
        </>
      )}
      {state && !state.enabled && !link && (
        <div className="settings-row">
          <span className="grow muted">{t("feed_off")}</span>
          <button className="btn" disabled={busy} onClick={create}>
            {t("feed_enable")}
          </button>
        </div>
      )}
      {state?.enabled && (
        <>
          {state.createdAt !== null && <div className="muted small">{t("feed_on_since", moment(state.createdAt))}</div>}
          <div className="muted small">
            {state.lastFetchedAt !== null
              ? t("feed_last_fetch", moment(state.lastFetchedAt), state.lastFetchedFrom ?? "—")
              : t("feed_never_fetched")}
          </div>
          <div className="buttons" style={{ marginTop: 8 }}>
            <button className="btn" disabled={busy} onClick={() => setConfirm("new")}>
              {t("feed_new_link")}
            </button>
            <button className="btn text danger" disabled={busy} onClick={() => setConfirm("off")}>
              {t("feed_disable")}
            </button>
          </div>
        </>
      )}
      <div className="hint">{t("feed_google_note")}</div>
      {confirm && (
        <Confirm
          title={confirm === "new" ? t("feed_new_link_title") : t("feed_disable_title")}
          text={confirm === "new" ? t("feed_new_link_text") : t("feed_disable_text")}
          confirm={confirm === "new" ? t("feed_new_link") : t("feed_disable")}
          danger={confirm === "off"}
          onCancel={() => setConfirm(null)}
          onConfirm={() => {
            const what = confirm;
            setConfirm(null);
            if (what === "new") create();
            else disable();
          }}
        />
      )}
    </>
  );
}

/** Горячая клавиша: «Изменить» — и нажать новое сочетание. */
function serviceError(e: unknown): string {
  const text = errorText(e);
  switch (text) {
    case "notSignedIn":
    case "needsLogin":
      return t("tg_needs_server");
    case "notConfigured":
      return t("tg_not_available");
    case "offline":
      return t("feed_offline");
    case "importNeedBoth":
      return t("import_need_both");
    case "importTooBig":
      return t("import_too_big");
    case "importUnreadable":
      return t("import_unreadable");
    default:
      return text.startsWith("rejected:") ? text.slice("rejected:".length) : t("feed_failed");
  }
}

/** Telegram (этап 6): привязка одноразовой ссылкой и что присылать. */
function TelegramSection() {
  const ai = useAiState();
  const [state, setState] = useState<TelegramState | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [link, setLink] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = () =>
    call<TelegramState>("telegram_state")
      .then((s) => (setState(s), setProblem(null), s.linked && setLink(null)))
      .catch((e) => setProblem(serviceError(e)));
  useEffect(() => {
    load();
  }, []);
  // Пока ждём «Запустить» в Telegram — заглядываем на сервер раз в три секунды,
  // но не дольше 15 минут: дальше ссылка всё равно не сработает.
  useEffect(() => {
    if (!link) return;
    const timer = setInterval(load, 3000);
    const expire = setTimeout(() => setLink(null), 15 * 60_000);
    return () => (clearInterval(timer), clearTimeout(expire));
  }, [link]);

  const act = async (action: () => Promise<void>) => {
    setBusy(true);
    try {
      await action();
    } catch (e) {
      setProblem(serviceError(e));
    } finally {
      setBusy(false);
    }
  };
  const connect = () => act(async () => setLink(await call<string>("telegram_connect")));
  const disconnect = () =>
    act(async () => {
      await call("telegram_disconnect");
      await load();
    });
  const save = (patch: Partial<TelegramSettings>) =>
    state &&
    act(async () => {
      setState(await call<TelegramState>("telegram_settings", { settings: { ...state.settings, ...patch } }));
    });

  if (problem && !state) return <div className="hint first">{problem}</div>;
  if (!state) return null;
  if (!state.available) return <div className="hint first">{t("tg_not_available")}</div>;

  return (
    <>
      <div className="hint first">{t("tg_intro")}</div>
      {state.linked ? (
        <>
          <div className="settings-row">
            <span className="grow">{t("tg_linked", state.bot ?? "Telegram")}</span>
            <button className="btn text danger" disabled={busy} onClick={disconnect}>
              {t("tg_disconnect")}
            </button>
          </div>
          <div className="settings-row">
            <span className="grow">{t("tg_payments")}</span>
            <Switch label={t("tg_payments")} on={state.settings.payments} onChange={(v) => save({ payments: v })} />
          </div>
          <div className="settings-row">
            <span className="grow">{t("tg_tasks")}</span>
            <Switch label={t("tg_tasks")} on={state.settings.tasks} onChange={(v) => save({ tasks: v })} />
          </div>
          <div className="settings-row">
            <span className="grow">{t("tg_summary")}</span>
            <Switch label={t("tg_summary")} on={state.settings.summary} onChange={(v) => save({ summary: v })} />
          </div>
          {state.settings.summary && (
            <div className="settings-row">
              <span className="muted">{t("tg_summary_at")}</span>
              <TimeField
                label={t("tg_summary_at")}
                value={parseTime(state.settings.summaryAt) ?? 9 * 60}
                onChange={(m) => save({ summaryAt: formatTime(m) })}
              />
            </div>
          )}
          {(ai?.enabled || !state.settings.ai) && (
            <div className="settings-row">
              <span className="grow">{t("tg_ai")}</span>
              <Switch label={t("tg_ai")} on={state.settings.ai} onChange={(v) => save({ ai: v })} />
            </div>
          )}
          <div className="hint">{t("tg_privacy")}</div>
        </>
      ) : (
        <>
          <div className="settings-row">
            <button className="btn primary" disabled={busy} onClick={connect}>
              {t("tg_connect")}
            </button>
          </div>
          {link && (
            <>
              <div className="hint">{t("tg_connect_hint")}</div>
              <button className="link" onClick={() => call("open_url", { url: link })}>
                {t("tg_open_again")}
              </button>
            </>
          )}
        </>
      )}
      {problem && <div className="hint error">{problem}</div>}
    </>
  );
}

/** Перенос из платёжного бота: оба CSV из его /export. */
function ImportSection() {
  const [result, setResult] = useState<ImportResult | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const pick = async () => {
    setBusy(true);
    setProblem(null);
    try {
      const r = await call<ImportResult | null>("import_payments_bot");
      if (r) setResult(r);
    } catch (e) {
      setProblem(serviceError(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <>
      <div className="hint first">{t("import_hint")}</div>
      <div className="settings-row">
        <button className="btn" disabled={busy} onClick={pick}>
          {t("import_pick")}
        </button>
      </div>
      {result && (
        <div className="hint">
          {t("import_done", result.payments, result.expenses, result.skipped)}
          {result.problems.length > 0 && (
            <>
              <br />
              {t("import_problems", result.problems.length)}
              {result.problems.slice(0, 5).map((line) => (
                <div key={line} className="small muted">
                  {line}
                </div>
              ))}
            </>
          )}
        </div>
      )}
      {problem && <div className="hint error">{problem}</div>}
    </>
  );
}

function HotkeyRow({ value, onSave }: { value: string; onSave: (hotkey: string) => Promise<string | null> }) {
  const [recording, setRecording] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);

  useEffect(() => {
    if (!recording) return;
    const onKey = async (e: KeyboardEvent) => {
      e.preventDefault();
      e.stopPropagation();
      if (e.key === "Escape") return setRecording(false);
      const key = keyName(e);
      if (!key) return; // пока нажаты только Ctrl/Alt/Shift — ждём основную клавишу
      const mods = [e.ctrlKey && "Ctrl", e.altKey && "Alt", e.shiftKey && "Shift", e.metaKey && "Super"].filter(Boolean) as string[];
      if (!e.ctrlKey && !e.altKey && !e.metaKey && !/^F\d+$/.test(key)) {
        setProblem(t("hotkey_need_modifier"));
        return;
      }
      setRecording(false);
      setProblem(await onSave([...mods, key].join("+")));
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [recording, onSave]);

  return (
    <>
      <div className="settings-row">
        <span className="grow">{t("hotkey")}</span>
        <span className={recording ? "kbd recording" : "kbd"}>{recording ? t("hotkey_record") : value || t("hotkey_none")}</span>
        <button className="btn text" onClick={() => (setProblem(null), setRecording(!recording))}>
          {recording ? t("cancel") : t("hotkey_change")}
        </button>
        {value && !recording && (
          <button className="btn text" onClick={async () => setProblem(await onSave(""))}>
            {t("hotkey_clear")}
          </button>
        )}
      </div>
      {problem ? <div className="hint error">{problem}</div> : <div className="hint">{t("hotkey_hint")}</div>}
    </>
  );
}

/** Обновление по кнопке (0.9.0): проверить, поставить, что не вышло. */
function UpdateSection() {
  const { snap } = useApp();
  const u = snap.update;
  if (u.stage === "off") {
    return <div className="hint">{t("update_off")}</div>;
  }
  const busy = u.stage === "checking" || u.stage === "downloading" || u.stage === "installing";
  const failedInstall = u.stage === "error" && u.version !== null;
  return (
    <div className="update-section">
      {u.stage !== "idle" && (
        <div className={u.stage === "error" ? "hint error" : "small"}>{U.statusText(u)}</div>
      )}
      {u.notes && (u.stage === "available" || failedInstall) && <div className="hint">{t("update_notes", u.notes)}</div>}
      {u.stage === "latest" && u.checkedAt !== null && (
        <div className="hint">{t("update_checked_at", moment(u.checkedAt))}</div>
      )}
      <div className="spacer" />
      {u.stage === "available" || failedInstall ? (
        <button className="btn primary" onClick={installUpdate}>
          {t("update_install")}
        </button>
      ) : (
        <button className="btn" disabled={busy} onClick={() => call("update_check").catch(() => undefined)}>
          {t("update_check")}
        </button>
      )}
      <div className="hint">{t("update_hint")}</div>
    </div>
  );
}

// ------------------------------------------------------------------ разделы (0.10.0)

export type SettingsSection = "general" | "look" | "notify" | "ai" | "telegram" | "sync" | "integrations" | "hotkeys" | "about";

interface Entry {
  id: SettingsSection;
  title: string;
  hint: string;
  icon: ReactNode;
  /** Раздел работает только с сервером — без него ведёт в «Синхронизацию». */
  needsAccount?: boolean;
}

const DARK_NAMES: Record<DarkThemeId, StringKey> = {
  blue: "theme_blue",
  mint: "theme_mint",
  lavender: "theme_lavender",
  oled: "theme_oled",
  coffee: "theme_coffee",
};
const LIGHT_NAMES: Record<LightThemeId, StringKey> = { classic: "theme_classic", ivory: "theme_ivory" };

/** «Как в системе · Graphite Mint / Ivory · свой цвет». */
function lookHint(s: Settings): string {
  const themes =
    s.theme === "dark" ? t(DARK_NAMES[s.darkTheme]) : s.theme === "light" ? t(LIGHT_NAMES[s.lightTheme]) : `${t(DARK_NAMES[s.darkTheme])} / ${t(LIGHT_NAMES[s.lightTheme])}`;
  return [t(`theme_${s.theme}` as const), themes, s.accent ? t("accent_own").toLowerCase() : null].filter(Boolean).join(" · ");
}

function entries(snap: Snapshot): Entry[] {
  const s = snap.settings;
  const about = [t("about_version_pc", snap.version), snap.update.stage === "available" ? t("update_available", snap.update.version ?? "") : null]
    .filter(Boolean)
    .join(" · ");
  return [
    { id: "general", title: t("settings_general"), hint: t("settings_general_hint"), icon: <IconGear /> },
    { id: "look", title: t("settings_appearance"), hint: lookHint(s), icon: <IconPalette /> },
    { id: "notify", title: t("settings_notifications"), hint: t("settings_notifications_hint"), icon: <IconBell /> },
    { id: "ai", title: t("ai_settings"), hint: t("settings_ai_hint"), icon: <IconSparkle />, needsAccount: true },
    { id: "telegram", title: t("tg_title"), hint: t("settings_tg_hint"), icon: <IconSend />, needsAccount: true },
    {
      id: "sync",
      title: t("settings_sync"),
      hint: snap.account ? t("account_connected", snap.account.login, serverHost(snap.account.server)) : t("sync_not_connected"),
      icon: <IconCloud />,
    },
    { id: "integrations", title: t("settings_integrations"), hint: t("settings_integrations_hint"), icon: <IconLink />, needsAccount: true },
    { id: "hotkeys", title: t("settings_hotkeys"), hint: s.hotkey ? `${s.hotkey} · ${t("settings_hotkeys_hint")}` : t("settings_hotkeys_hint"), icon: <IconKeyboard /> },
    { id: "about", title: t("settings_about"), hint: about, icon: <IconInfo /> },
  ];
}

/** Настройки: список разделов, у каждого — своя страница. */
export function SettingsScreen({ section }: { section?: SettingsSection }) {
  const { snap, push } = useApp();
  if (section) return <SectionPage section={section} />;
  return (
    <>
      <TopBar title={t("nav_settings")} />
      <div className="content padded">
        <nav className="settings-index">
          {entries(snap).map((e) => {
            const locked = e.needsAccount && !snap.account;
            return (
              <button
                key={e.id}
                className={locked ? "settings-entry locked" : "settings-entry"}
                onClick={() => push({ name: "settings", section: locked ? "sync" : e.id })}
              >
                <span className="settings-icon">{e.icon}</span>
                <span className="settings-entry-text">
                  <span className="settings-entry-title">{e.title}</span>
                  <span className="settings-entry-hint">{locked ? t("settings_needs_account") : e.hint}</span>
                </span>
                <span className="settings-chevron">
                  <IconChevron />
                </span>
              </button>
            );
          })}
        </nav>
      </div>
    </>
  );
}

function SectionPage({ section }: { section: SettingsSection }) {
  const { snap } = useApp();
  const entry = entries(snap).find((e) => e.id === section)!;
  const locked = entry.needsAccount && !snap.account;
  return (
    <>
      <TopBar title={entry.title} />
      <div className="content padded settings-page">
        {locked ? (
          <div className="hint">{t("settings_needs_account")}</div>
        ) : section === "general" ? (
          <GeneralSection />
        ) : section === "look" ? (
          <LookSection />
        ) : section === "notify" ? (
          <NotifySection />
        ) : section === "ai" ? (
          <AiSettingsSection />
        ) : section === "telegram" ? (
          <TelegramSection />
        ) : section === "sync" ? (
          <SyncSection />
        ) : section === "integrations" ? (
          <>
            <Section title={t("feed_title")} />
            <FeedSection />
            <Section title={t("import_title")} />
            <ImportSection />
          </>
        ) : section === "hotkeys" ? (
          <HotkeysSection />
        ) : (
          <AboutSection />
        )}
      </div>
    </>
  );
}

/** Сохранить правку настроек; ошибку покажет подтверждение внизу. */
function useUpdate() {
  const { snap, run } = useApp();
  return (patch: Partial<Settings>) => run<Settings>("update_settings", { settings: { ...snap.settings, ...patch } });
}

/** Подписи экранов при запуске — те же, что у разделов. */
const START_LABEL: Record<StartScreen, StringKey> = {
  today: "nav_today",
  calendar: "calendar",
  notes: "nav_notes",
  payments: "payments_title",
  servers: "servers_title",
};

function GeneralSection() {
  const { snap } = useApp();
  const s = snap.settings;
  const update = useUpdate();
  const serversShown = serversVisible(s.servers, snap.items);
  return (
    <>
      <div className="label" style={{ marginTop: 0 }}>
        {t("language")}
      </div>
      <div className="chips">
        {(["system", "ru", "en"] as const).map((language) => (
          <Chip key={language} label={t(`language_${language}` as const)} on={s.language === language} onClick={() => update({ language })} />
        ))}
      </div>

      {/* Экран при запуске (0.10.2): что откроет главное окно; панель — всегда «Сегодня». */}
      <Section title={t("start_screen")} />
      <div className="chips">
        {START_SCREENS.filter((screen) => screen !== "servers" || serversShown).map((screen) => (
          <Chip
            key={screen}
            label={t(START_LABEL[screen])}
            on={startView(s.startScreen, serversShown) === screen}
            onClick={() => update({ startScreen: screen })}
          />
        ))}
      </div>
      <div className="hint">{t("start_screen_hint")}</div>

      {/* Разделы: серверы (этап 8) — кому не нужно, тот их не видит */}
      <Section title={t("settings_sections")} />
      <div className="settings-row">
        <span className="grow">{t("servers_setting")}</span>
        <Switch
          label={t("servers_setting")}
          on={serversVisible(s.servers, snap.items)}
          onChange={(v) => (v || !snap.items.some(isServer)) && update({ servers: v })}
        />
      </div>
      <div className="hint">{snap.items.some(isServer) ? t("servers_setting_kept") : t("servers_setting_hint")}</div>

      <Section title={t("settings_panel")} />
      <div className="settings-row">
        <span className="grow">{t("hot_edge")}</span>
        <Switch label={t("hot_edge")} on={s.hotEdge} onChange={(v) => update({ hotEdge: v })} />
      </div>
      <div className="hint">{t("hot_edge_hint")}</div>
      <div className="settings-row" style={{ marginTop: 12 }}>
        <span className="grow">{t("autostart")}</span>
        <Switch label={t("autostart")} on={s.autostart} onChange={(v) => update({ autostart: v })} />
      </div>
      <div className="hint">{t("autostart_hint")}</div>
    </>
  );
}

/** Тёмное ли сейчас оформление Windows — и смена его на ходу. */
function useSystemDark(): boolean {
  const [dark, setDark] = useState(() => window.matchMedia("(prefers-color-scheme: dark)").matches);
  useEffect(() => {
    const media = window.matchMedia("(prefers-color-scheme: dark)");
    const changed = () => setDark(media.matches);
    media.addEventListener("change", changed);
    return () => media.removeEventListener("change", changed);
  }, []);
  return dark;
}

/**
 * Карточка темы: «active» — тема на экране (выделена цветом), «standby» — выбрана
 * для другого оформления Windows в режиме «Как в системе» (пунктир и подпись).
 */
function ThemeCard({
  palette,
  label,
  state,
  note,
  onClick,
}: {
  palette: Palette;
  label: string;
  state: "active" | "standby" | null;
  note?: string;
  onClick: () => void;
}) {
  const vars = {
    "--tc-paper": palette.paper,
    "--tc-surface": palette.surface,
    "--tc-line": palette.line,
    "--tc-ink": palette.ink,
    "--tc-ink3": palette.ink3,
    "--tc-accent": palette.accent,
  } as CSSProperties;
  return (
    <button
      className={state === "active" ? "theme-card on" : state === "standby" ? "theme-card standby" : "theme-card"}
      onClick={onClick}
      aria-pressed={state === "active"}
      title={note}
      style={vars}
    >
      <span className="theme-preview" aria-hidden>
        <span className="tp-card">
          <span className="tp-line" />
          <span className="tp-line short" />
        </span>
        <span className="tp-accent" />
      </span>
      <span className="theme-name">{label}</span>
      {note && <span className="theme-note">{note}</span>}
    </button>
  );
}

function LookSection() {
  const { snap } = useApp();
  const s = snap.settings;
  const update = useUpdate();
  const [own, setOwn] = useState(s.accent !== null);
  const [hex, setHex] = useState(s.accent ?? "");
  const [bad, setBad] = useState(false);
  useEffect(() => {
    setHex(s.accent ?? "");
    if (s.accent) setOwn(true);
  }, [s.accent]);

  const systemDark = useSystemDark();
  const current = paletteFor(s, systemDark);
  const adjusted = s.accent !== null && current.accent !== normalizeHex(s.accent);
  const setAccent = (value: string | null) => {
    setBad(false);
    update({ accent: value });
  };
  const commitHex = () => {
    const value = normalizeHex(hex);
    if (value) setAccent(value);
    else setBad(hex.trim() !== "");
  };

  return (
    <>
      <div className="label" style={{ marginTop: 0 }}>
        {t("look_mode")}
      </div>
      <div className="chips">
        {(["system", "light", "dark"] as const).map((theme) => (
          <Chip key={theme} label={t(`theme_${theme}` as const)} on={s.theme === theme} onClick={() => update({ theme })} />
        ))}
      </div>
      <div className="hint">{t("theme_mode_hint")}</div>

      <div className="label">{t("theme_dark_title")}</div>
      <div className="theme-grid">
        {/* Нажатие сразу включает тему (0.10.1): если на экране светлая — режим станет «Тёмная». */}
        {DARK_THEME_IDS.map((id) => {
          const state = themeCardState(s, "dark", id, systemDark);
          return (
            <ThemeCard
              key={id}
              palette={withAccent(DARK_THEMES[id], s.accent)}
              label={t(DARK_NAMES[id])}
              state={state}
              note={state === "standby" ? t("theme_standby_dark") : undefined}
              onClick={() => update(pickTheme(s, "dark", id, systemDark))}
            />
          );
        })}
      </div>

      <div className="label">{t("theme_light_title")}</div>
      <div className="theme-grid">
        {LIGHT_THEME_IDS.map((id) => {
          const state = themeCardState(s, "light", id, systemDark);
          return (
            <ThemeCard
              key={id}
              palette={withAccent(LIGHT_THEMES[id], s.accent)}
              label={t(LIGHT_NAMES[id])}
              state={state}
              note={state === "standby" ? t("theme_standby_light") : undefined}
              onClick={() => update(pickTheme(s, "light", id, systemDark))}
            />
          );
        })}
      </div>

      <div className="label">{t("accent_title")}</div>
      <div className="chips">
        <Chip
          label={t("accent_theme")}
          on={!own}
          onClick={() => {
            setOwn(false);
            setAccent(null);
          }}
        />
        <Chip
          label={t("accent_own")}
          on={own}
          onClick={() => {
            setOwn(true);
            if (!s.accent) setAccent(ACCENT_PRESETS[0]);
          }}
        />
      </div>
      {own && (
        <>
          <div className="swatches">
            {ACCENT_PRESETS.map((c) => (
              <button
                key={c}
                className={s.accent === c ? "swatch on" : "swatch"}
                style={{ background: c }}
                title={c}
                aria-label={c}
                aria-pressed={s.accent === c}
                onClick={() => setAccent(c)}
              />
            ))}
          </div>
          <div className="accent-row">
            <label className="muted" htmlFor="accent-hex">
              {t("accent_hex")}
            </label>
            <input
              id="accent-hex"
              className={bad ? "field accent-hex bad" : "field accent-hex"}
              value={hex}
              maxLength={9}
              placeholder="#17654F"
              spellCheck={false}
              onChange={(e) => {
                setHex(e.target.value);
                setBad(false);
              }}
              onBlur={commitHex}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  commitHex();
                }
              }}
            />
            <label className="btn small accent-pick">
              {t("accent_pick")}
              <input type="color" value={(s.accent ?? current.accent).toLowerCase()} onChange={(e) => setAccent(normalizeHex(e.target.value))} />
            </label>
          </div>
          <div className={bad ? "hint error" : "hint"}>{bad ? t("accent_hex_hint") : adjusted ? t("accent_adjusted") : t("accent_hex_hint")}</div>
        </>
      )}

      <div className="label">{t("zoom_title")}</div>
      <div className="zoom-row">
        <button className="icon-btn" disabled={s.zoom <= 80} onClick={() => call("set_zoom", { zoom: nextZoom(s.zoom, -1) })} title={t("zoom_out")} aria-label={t("zoom_out")}>
          −
        </button>
        <span className="zoom-value">{s.zoom} %</span>
        <button className="icon-btn" disabled={s.zoom >= 250} onClick={() => call("set_zoom", { zoom: nextZoom(s.zoom, 1) })} title={t("zoom_in")} aria-label={t("zoom_in")}>
          +
        </button>
        {s.zoom !== 100 && (
          <button className="btn small" onClick={() => call("set_zoom", { zoom: 100 })}>
            {t("zoom_reset")}
          </button>
        )}
      </div>
      <div className="hint">{t("zoom_hint")}</div>
      <div className="hint">{t("look_device_hint")}</div>
    </>
  );
}

function NotifySection() {
  const { snap, run } = useApp();
  const s = snap.settings;
  const update = useUpdate();
  return (
    <>
      <div className="label" style={{ marginTop: 0 }}>
        {t("settings_ring")}
      </div>
      <label className="radio">
        <input type="radio" checked={s.soundMode === "default"} onChange={() => update({ soundMode: "default" })} />
        {t("sound_windows")}
      </label>
      <label className="radio">
        <input type="radio" checked={s.soundMode === "custom"} onChange={() => run("pick_sound")} />
        <span onClick={(e) => (e.preventDefault(), run("pick_sound"))}>
          {s.soundMode === "custom" && s.soundTitle ? t("sound_file_named", s.soundTitle) : t("sound_file")}
        </span>
      </label>
      <label className="radio">
        <input type="radio" checked={s.soundMode === "silent"} onChange={() => update({ soundMode: "silent" })} />
        {t("sound_silent")}
      </label>
      <div className="hint">{t("sound_hint")}</div>

      <div className="label">{t("ring_duration")}</div>
      <div className="chips">
        {RING_CHOICES.map((sec) => (
          <Chip key={sec} label={durationLabel(sec)} on={s.ringSeconds === sec} onClick={() => update({ ringSeconds: sec })} />
        ))}
      </div>
      <div className="hint">{t("ring_duration_hint", 20)}</div>
      <div className="spacer" />
      <button className="btn" onClick={() => run("test_ring")}>
        {t("ring_test")}
      </button>

      <div className="label">{t("reminder_corner")}</div>
      <div className="chips">
        {CORNERS.map((c: Corner) => (
          <Chip key={c} label={t(`corner_${c}` as const)} on={s.reminderCorner === c} onClick={() => update({ reminderCorner: c })} />
        ))}
      </div>

      <Section title={t("settings_quiet")} />
      <div className="settings-row">
        <span className="grow">{t("quiet_enabled")}</span>
        <Switch label={t("quiet_enabled")} on={s.quiet.enabled} onChange={(v) => update({ quiet: { ...s.quiet, enabled: v } })} />
      </div>
      {s.quiet.enabled && (
        <div className="settings-row">
          <span className="muted">{t("quiet_from")}</span>
          <TimeField label={t("quiet_from")} value={parseTime(s.quiet.from) ?? 23 * 60} onChange={(m) => update({ quiet: { ...s.quiet, from: formatTime(m) } })} />
          <span className="muted">{t("quiet_to")}</span>
          <TimeField label={t("quiet_to")} value={parseTime(s.quiet.to) ?? 8 * 60} onChange={(m) => update({ quiet: { ...s.quiet, to: formatTime(m) } })} />
        </div>
      )}
      <div className="hint">{t("quiet_hint")}</div>
      {snap.account && <div className="hint">{t("quiet_shared")}</div>}
    </>
  );
}

function SyncSection() {
  const { snap, now, push } = useApp();
  return (
    <div className="panel-row" onClick={() => push({ name: "account" })} role="button">
      <div className="grow">
        <div>{snap.account ? t("account_connected", snap.account.login, serverHost(snap.account.server)) : t("sync_not_connected")}</div>
        <div className="small" style={{ color: snap.sync.state === "needsLogin" ? "var(--burning)" : "var(--ink2)" }}>
          {syncStatusText(snap.sync, now)}
        </div>
      </div>
      <button className="btn text">{snap.account ? t("action_open") : t("sync_connect")}</button>
    </div>
  );
}

function HotkeysSection() {
  const { snap } = useApp();
  const s = snap.settings;
  const saveHotkey = async (hotkey: string): Promise<string | null> => {
    try {
      await call<Settings>("update_settings", { settings: { ...s, hotkey } });
      return null;
    } catch (e) {
      return errorText(e).startsWith("hotkey:") ? t("hotkey_taken") : errorText(e);
    }
  };
  const keys: [StringKey, string][] = [
    ["hotkey_new", "Ctrl+N"],
    ["hotkey_search", "Ctrl+F"],
    ["hotkey_close", "Esc"],
    ["hotkey_save", "Ctrl+Enter"],
    ["hotkey_zoom", t("hotkey_zoom_keys")],
  ];
  return (
    <>
      <HotkeyRow value={s.hotkey} onSave={saveHotkey} />
      <Section title={t("hotkeys_window")} />
      <div className="keys">
        {keys.map(([label, combo]) => (
          <div key={label} className="keys-row">
            <span className="grow">{t(label)}</span>
            <kbd>{combo}</kbd>
          </div>
        ))}
      </div>
    </>
  );
}

function AboutSection() {
  const { snap } = useApp();
  return (
    <>
      <div className="muted">
        {t("about_version_pc", snap.version)}
        {snap.build ? ` · ${t("about_build", snap.build)}` : ""}
      </div>
      <UpdateSection />
      <div className="muted small" style={{ marginTop: 4 }}>
        {t("about_timezone")}
      </div>
      <div className="muted small" style={{ marginTop: 4 }}>
        {t("about_offline")}
      </div>
      <div className="muted small" style={{ marginTop: 4 }}>
        {t("about_data_pc")}
      </div>
    </>
  );
}
