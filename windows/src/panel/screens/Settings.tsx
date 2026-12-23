// Настройки: сервер, звонок, тихие часы, панель, оформление.

import { useEffect, useRef, useState } from "react";
import { call, errorText } from "../../lib/backend";
import * as F from "../../lib/format";
import { t } from "../../lib/i18n";
import { dayOf } from "../../lib/time";
import type { Corner, FeedState, ImportResult, Settings, TelegramSettings, TelegramState } from "../../lib/types";
import { CORNERS, RING_CHOICES } from "../../lib/types";
import * as U from "../../lib/update";
import { nextZoom } from "../../lib/zoom";
import { useApp } from "../App";
import { AiSettingsSection, useAiState } from "../ai";
import { Chip, Confirm, Switch, TopBar, installUpdate, serverHost, syncStatusText } from "../components";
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

export function SettingsScreen() {
  const { snap, now, push, run } = useApp();
  const s = snap.settings;

  const update = (patch: Partial<Settings>) => run<Settings>("update_settings", { settings: { ...s, ...patch } });

  const saveHotkey = async (hotkey: string): Promise<string | null> => {
    try {
      await call<Settings>("update_settings", { settings: { ...s, hotkey } });
      return null;
    } catch (e) {
      return errorText(e).startsWith("hotkey:") ? t("hotkey_taken") : errorText(e);
    }
  };

  return (
    <>
      <TopBar title={t("nav_settings")} />
      <div className="content padded">
        {/* ——— Синхронизация */}
        <Section title={t("settings_sync")} />
        <div className="panel-row" onClick={() => push({ name: "account" })} role="button">
          <div className="grow">
            <div>{snap.account ? t("account_connected", snap.account.login, serverHost(snap.account.server)) : t("sync_not_connected")}</div>
            <div className="small" style={{ color: snap.sync.state === "needsLogin" ? "var(--burning)" : "var(--ink2)" }}>
              {syncStatusText(snap.sync, now)}
            </div>
          </div>
          <button className="btn text">{snap.account ? t("action_open") : t("sync_connect")}</button>
        </div>

        {snap.account && (
          <>
            <Section title={t("ai_settings")} />
            <AiSettingsSection />
            <Section title={t("tg_title")} />
            <TelegramSection />
            <Section title={t("feed_title")} />
            <FeedSection />
            <Section title={t("import_title")} />
            <ImportSection />
          </>
        )}

        {/* ——— Разделы: серверы (этап 8) — кому не нужно, тот их не видит */}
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

        {/* ——— Звонок */}

        <Section title={t("settings_ring")} />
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

        {/* ——— Тихие часы */}
        <Section title={t("settings_quiet")} />
        <div className="settings-row">
          <span className="grow">{t("quiet_enabled")}</span>
          <Switch label={t("quiet_enabled")} on={s.quiet.enabled} onChange={(v) => update({ quiet: { ...s.quiet, enabled: v } })} />
        </div>
        {s.quiet.enabled && (
          <div className="settings-row">
            <span className="muted">{t("quiet_from")}</span>
            <TimeField
              label={t("quiet_from")}
              value={parseTime(s.quiet.from) ?? 23 * 60}
              onChange={(m) => update({ quiet: { ...s.quiet, from: formatTime(m) } })}
            />
            <span className="muted">{t("quiet_to")}</span>
            <TimeField
              label={t("quiet_to")}
              value={parseTime(s.quiet.to) ?? 8 * 60}
              onChange={(m) => update({ quiet: { ...s.quiet, to: formatTime(m) } })}
            />
          </div>
        )}
        <div className="hint">{t("quiet_hint")}</div>
        {snap.account && <div className="hint">{t("quiet_shared")}</div>}

        {/* ——— Панель */}
        <Section title={t("settings_panel")} />
        <HotkeyRow value={s.hotkey} onSave={saveHotkey} />
        <div className="settings-row" style={{ marginTop: 10 }}>
          <span className="grow">{t("hot_edge")}</span>
          <Switch label={t("hot_edge")} on={s.hotEdge} onChange={(v) => update({ hotEdge: v })} />
        </div>
        <div className="hint">{t("hot_edge_hint")}</div>
        <div className="label">{t("reminder_corner")}</div>
        <div className="chips">
          {CORNERS.map((c: Corner) => (
            <Chip key={c} label={t(`corner_${c}` as const)} on={s.reminderCorner === c} onClick={() => update({ reminderCorner: c })} />
          ))}
        </div>
        <div className="settings-row" style={{ marginTop: 12 }}>
          <span className="grow">{t("autostart")}</span>
          <Switch label={t("autostart")} on={s.autostart} onChange={(v) => update({ autostart: v })} />
        </div>
        <div className="hint">{t("autostart_hint")}</div>

        {/* ——— Оформление */}
        <Section title={t("settings_appearance")} />
        <div className="label" style={{ marginTop: 0 }}>
          {t("theme")}
        </div>
        <div className="chips">
          {(["system", "light", "dark"] as const).map((theme) => (
            <Chip key={theme} label={t(`theme_${theme}` as const)} on={s.theme === theme} onClick={() => update({ theme })} />
          ))}
        </div>
        <div className="label">{t("language")}</div>
        <div className="chips">
          {(["system", "ru", "en"] as const).map((language) => (
            <Chip key={language} label={t(`language_${language}` as const)} on={s.language === language} onClick={() => update({ language })} />
          ))}
        </div>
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

        {/* ——— О приложении */}
        <Section title={t("settings_about")} />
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
      </div>
    </>
  );
}
