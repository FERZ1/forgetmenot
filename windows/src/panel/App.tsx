// Выдвижная панель: данные приходят снимком от приложения, экраны — стопкой.

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react";
import { call, errorText, on } from "../lib/backend";
import { setLanguage, t } from "../lib/i18n";
import type { Intent, Snapshot } from "../lib/types";
import { Account } from "./screens/Account";
import { Editor } from "./screens/Editor";
import { Home } from "./screens/Home";
import { ItemCard } from "./screens/ItemCard";
import { ArchiveList, NotesList, TrashList } from "./screens/Lists";
import { SettingsScreen } from "./screens/Settings";

export type Route =
  | { name: "home" }
  | { name: "item"; id: string }
  | { name: "edit"; id?: string; title?: string }
  | { name: "notes" }
  | { name: "archive" }
  | { name: "trash" }
  | { name: "settings" }
  | { name: "account" };

interface Snack {
  message: string;
  undo?: () => void;
  key: number;
}

export interface Ctx {
  snap: Snapshot;
  now: number;
  route: Route;
  push: (r: Route) => void;
  back: () => void;
  home: () => void;
  /** Подтверждение внизу на пять секунд; с «Отменить», если передать действие. */
  snack: (message: string, undo?: () => void) => void;
  /** Выполнить команду; ошибка — в подтверждение внизу. */
  run: <T>(cmd: string, args?: Record<string, unknown>) => Promise<T | undefined>;
  /** Счётчик «панель снова открыта для быстрой записи» — поле ввода берёт фокус. */
  quickFocus: number;
}

const Context = createContext<Ctx | null>(null);

export function useApp(): Ctx {
  const ctx = useContext(Context);
  if (!ctx) throw new Error("нет контекста панели");
  return ctx;
}

/** «Сейчас», обновляемое в начале каждой минуты: цвета срочности и «осталось» живые. */
function useNow(): [number, () => void] {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    let timer: ReturnType<typeof setTimeout>;
    const tick = () => {
      setNow(Date.now());
      timer = setTimeout(tick, 60_000 - (Date.now() % 60_000) + 50);
    };
    timer = setTimeout(tick, 60_000 - (Date.now() % 60_000) + 50);
    return () => clearTimeout(timer);
  }, []);
  return [now, () => setNow(Date.now())];
}

function applyTheme(theme: Snapshot["settings"]["theme"]) {
  const dark = theme === "dark" || (theme === "system" && window.matchMedia("(prefers-color-scheme: dark)").matches);
  document.documentElement.dataset.theme = dark ? "dark" : "light";
}

export function App() {
  const [snap, setSnap] = useState<Snapshot | null>(null);
  const [stack, setStack] = useState<Route[]>([{ name: "home" }]);
  const [snackState, setSnackState] = useState<Snack | null>(null);
  const [quickFocus, setQuickFocus] = useState(0);
  const [entering, setEntering] = useState(false);
  const [now, refreshNow] = useNow();
  const snackTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const touchedSent = useRef(false);

  useEffect(() => {
    call<Snapshot>("snapshot").then(setSnap);
    const offState = on<Snapshot>("state", setSnap);
    const offShown = on<Intent>("panel-shown", (intent) => {
      touchedSent.current = false;
      refreshNow();
      setEntering(true);
      setTimeout(() => setEntering(false), 200);
      switch (intent.kind) {
        case "quickAdd":
          setStack([{ name: "home" }]);
          setQuickFocus((n) => n + 1);
          break;
        case "item":
          setStack([{ name: "home" }, { name: "item", id: intent.id }]);
          break;
        case "settings":
          setStack([{ name: "home" }, { name: "settings" }]);
          break;
        default:
          break;
      }
    });
    return () => {
      offState.then((f) => f());
      offShown.then((f) => f());
    };
  }, []);

  // Тема и язык — по настройкам; «как в системе» следит за Windows.
  const theme = snap?.settings.theme;
  const language = snap?.settings.language;
  useEffect(() => {
    if (!theme) return;
    applyTheme(theme);
    const media = window.matchMedia("(prefers-color-scheme: dark)");
    const listener = () => applyTheme(theme);
    media.addEventListener("change", listener);
    return () => media.removeEventListener("change", listener);
  }, [theme]);
  const [, setLangTick] = useState(0);
  useEffect(() => {
    if (!language) return;
    const resolved = setLanguage(language);
    setLangTick((n) => n + 1);
    call("ui_language", { lang: resolved });
  }, [language]);

  const snack = useCallback((message: string, undo?: () => void) => {
    clearTimeout(snackTimer.current);
    setSnackState({ message, undo, key: Date.now() });
    snackTimer.current = setTimeout(() => setSnackState(null), 5_000);
  }, []);

  const run = useCallback(
    async <T,>(cmd: string, args?: Record<string, unknown>): Promise<T | undefined> => {
      try {
        return await call<T>(cmd, args);
      } catch (e) {
        snack(t("save_failed", errorText(e)));
        return undefined;
      }
    },
    [snack],
  );

  const route = stack[stack.length - 1];
  const push = useCallback((r: Route) => setStack((s) => [...s, r]), []);
  const back = useCallback(() => setStack((s) => (s.length > 1 ? s.slice(0, -1) : s)), []);
  const home = useCallback(() => setStack([{ name: "home" }]), []);

  // Esc: назад, а с главного экрана — спрятать панель.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape" || e.defaultPrevented) return;
      if (stack.length > 1) back();
      else call("panel_hide");
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [stack.length, back]);

  // Щелчок или ввод в панели — она больше не прячется, когда мышь уходит.
  // Сообщается один раз за каждое открытие панели.
  useEffect(() => {
    const touched = () => {
      if (touchedSent.current) return;
      touchedSent.current = true;
      call("panel_touched");
    };
    window.addEventListener("pointerdown", touched);
    window.addEventListener("keydown", touched);
    return () => {
      window.removeEventListener("pointerdown", touched);
      window.removeEventListener("keydown", touched);
    };
  }, []);

  const ctx = useMemo<Ctx | null>(
    () => (snap ? { snap, now, route, push, back, home, snack, run, quickFocus } : null),
    [snap, now, route, push, back, home, snack, run, quickFocus],
  );

  if (!ctx) return <div className="app" />;

  return (
    <Context.Provider value={ctx}>
      <div className={entering ? "app entering" : "app"}>
        <Screen route={route} key={screenKey(route)} />
        {snackState && (
          <div className="snackbar" key={snackState.key} role="status">
            <span className="grow">{snackState.message}</span>
            {snackState.undo && (
              <button
                onClick={() => {
                  snackState.undo?.();
                  setSnackState(null);
                }}
              >
                {t("undo")}
              </button>
            )}
          </div>
        )}
      </div>
    </Context.Provider>
  );
}

function screenKey(route: Route): string {
  return route.name + ("id" in route && route.id ? `:${route.id}` : "");
}

function Screen({ route }: { route: Route }) {
  switch (route.name) {
    case "home":
      return <Home />;
    case "item":
      return <ItemCard id={route.id} />;
    case "edit":
      return <Editor id={route.id} title={route.title} />;
    case "notes":
      return <NotesList />;
    case "archive":
      return <ArchiveList />;
    case "trash":
      return <TrashList />;
    case "settings":
      return <SettingsScreen />;
    case "account":
      return <Account />;
  }
}
