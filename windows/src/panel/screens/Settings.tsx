// Настройки: сервер, звонок, тихие часы, панель, оформление.

import { useEffect, useState } from "react";
import { call, errorText } from "../../lib/backend";
import { t } from "../../lib/i18n";
import type { Corner, Settings } from "../../lib/types";
import { CORNERS, RING_CHOICES } from "../../lib/types";
import { useApp } from "../App";
import { Chip, Switch, TopBar, serverHost, syncStatusText } from "../components";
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

/** Горячая клавиша: «Изменить» — и нажать новое сочетание. */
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

        {/* ——— О приложении */}
        <Section title={t("settings_about")} />
        <div className="muted">{t("about_version_pc", snap.version)}</div>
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
