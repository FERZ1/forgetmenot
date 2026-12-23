// Выдвижная панель: данные приходят снимком от приложения, экраны — стопкой.
// Отсюда же общие части окон: контекст, снимок, тема, язык, подтверждение внизу —
// главное окно показывает те же экраны в своей правой колонке.

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react";
import { call, errorText, on } from "../lib/backend";
import { setLanguage, t } from "../lib/i18n";
import type { Intent, Item, Snapshot } from "../lib/types";
import { applyPalette, paletteFor } from "../lib/themes";
import { nextZoom } from "../lib/zoom";
import { DropOverlay, useFileDrop } from "./content";
import { Account } from "./screens/Account";
import { CategoriesScreen, CategoryScreen } from "./screens/Categories";
import { Editor } from "./screens/Editor";
import { Home } from "./screens/Home";
import { ItemCard } from "./screens/ItemCard";
import { ArchiveList, NotesList, TrashList } from "./screens/Lists";
import { ExpenseScreen, PaymentsScreen } from "./screens/Payments";
import { ServerEditor, ServersScreen } from "./screens/Servers";
import { CalendarScreen } from "./screens/Calendar";
import { SearchScreen } from "./screens/Search";
import { SettingsScreen, type SettingsSection } from "./screens/Settings";
import { Welcome } from "./screens/Welcome";

export type Route =
  | { name: "home" }
  | { name: "item"; id: string }
  | { name: "edit"; id?: string; title?: string; categoryId?: string; day?: number; payment?: boolean; note?: boolean }
  | { name: "payments" }
  | { name: "expense" }
  | { name: "servers" }
  /** Сервер (этап 8): новый, правка или платёж, который делают сервером. */
  | { name: "server-edit"; id?: string }
  | { name: "calendar" }
  | { name: "notes" }
  | { name: "archive" }
  | { name: "trash" }
  /** Настройки: без раздела — список разделов (0.10.0). */
  | { name: "settings"; section?: SettingsSection }
  | { name: "account" }
  | { name: "search" }
  | { name: "categories" }
  | { name: "category"; id: string };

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
  /** Запись создана в редакторе. Панель просто возвращается назад, главное окно показывает запись. */
  afterCreate?: (id: string) => void;
  /** Кнопка слева вверху закрывает колонку, а не ведёт назад (главное окно). */
  closeTop?: boolean;
  /** Редактор сообщает, есть ли в нём несохранённое (главное окно). */
  setDirty?: (dirty: boolean) => void;
}

export const AppContext = createContext<Ctx | null>(null);

export function useApp(): Ctx {
  const ctx = useContext(AppContext);
  if (!ctx) throw new Error("нет контекста панели");
  return ctx;
}

/** Запись, к которой относятся брошенные файлы: открытая карточка или правка. */
export function routeItem(route: Route, snap: Snapshot | null): Item | null {
  if (!snap || (route.name !== "item" && route.name !== "edit" && route.name !== "server-edit") || !route.id) return null;
  return snap.items.find((i) => i.id === route.id) ?? null;
}

/** Снимок данных от приложения: сразу при открытии и при каждом изменении. */
export function useSnapshot(): Snapshot | null {
  const [snap, setSnap] = useState<Snapshot | null>(null);
  useEffect(() => {
    call<Snapshot>("snapshot").then(setSnap);
    const off = on<Snapshot>("state", setSnap);
    return () => {
      off.then((f) => f());
    };
  }, []);
  return snap;
}

/** Тема и язык — по настройкам; «как в системе» следит за Windows. Тёмная и
 *  светлая тема и свой акцентный цвет (0.10.0) — палитрой из tools/themes. */
export function useLook(snap: Snapshot | null) {
  const s = snap?.settings;
  const theme = s?.theme;
  const darkTheme = s?.darkTheme;
  const lightTheme = s?.lightTheme;
  const accent = s?.accent ?? null;
  const language = s?.language;
  useEffect(() => {
    if (!theme || !darkTheme || !lightTheme) return;
    const media = window.matchMedia("(prefers-color-scheme: dark)");
    const apply = () => applyPalette(paletteFor({ theme, darkTheme, lightTheme, accent }, media.matches));
    apply();
    media.addEventListener("change", apply);
    return () => media.removeEventListener("change", apply);
  }, [theme, darkTheme, lightTheme, accent]);
  const [, setLangTick] = useState(0);
  useEffect(() => {
    if (!language) return;
    const resolved = setLanguage(language);
    setLangTick((n) => n + 1);
    call("ui_language", { lang: resolved });
  }, [language]);
}

/**
 * Масштаб программы с клавиатуры и колеса: Ctrl+плюс / Ctrl+минус, Ctrl+0 —
 * снова 100 %, Ctrl+колесо. Меняет масштаб всех окон сразу — его применяет ядро.
 */
export function useZoomKeys(snap: Snapshot | null) {
  const zoom = snap?.settings.zoom ?? 100;
  const zoomRef = useRef(zoom);
  zoomRef.current = zoom;
  useEffect(() => {
    const set = (value: number) => {
      if (value !== zoomRef.current) call("set_zoom", { zoom: value });
    };
    const onKey = (e: KeyboardEvent) => {
      if (!(e.ctrlKey || e.metaKey) || e.altKey) return;
      if (e.code === "Equal" || e.code === "NumpadAdd") {
        e.preventDefault();
        set(nextZoom(zoomRef.current, 1));
      } else if (e.code === "Minus" || e.code === "NumpadSubtract") {
        e.preventDefault();
        set(nextZoom(zoomRef.current, -1));
      } else if (e.code === "Digit0" || e.code === "Numpad0") {
        e.preventDefault();
        set(100);
      }
    };
    let last = 0;
    const onWheel = (e: WheelEvent) => {
      if (!e.ctrlKey) return;
      e.preventDefault();
      // Колесо и тачпад шлют много событий подряд — один шаг за 150 мс.
      const now = Date.now();
      if (now - last < 150 || e.deltaY === 0) return;
      last = now;
      set(nextZoom(zoomRef.current, e.deltaY < 0 ? 1 : -1));
    };
    window.addEventListener("keydown", onKey);
    window.addEventListener("wheel", onWheel, { passive: false });
    return () => {
      window.removeEventListener("keydown", onKey);
      window.removeEventListener("wheel", onWheel);
    };
  }, []);
}

/** Подтверждение внизу и выполнение команд с ошибкой в него. */
export function useSnack() {
  const [snackState, setSnackState] = useState<Snack | null>(null);
  const snackTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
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
  const view = snackState && (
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
  );
  return { snack, run, view };
}

/** «Сейчас», обновляемое в начале каждой минуты: цвета срочности и «осталось» живые. */
export function useNow(): [number, () => void] {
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

export function App() {
  const snap = useSnapshot();
  const [stack, setStack] = useState<Route[]>([{ name: "home" }]);
  const [quickFocus, setQuickFocus] = useState(0);
  const [entering, setEntering] = useState(false);
  const [now, refreshNow] = useNow();
  const { snack, run, view: snackView } = useSnack();
  const touchedSent = useRef(false);
  useLook(snap);
  useZoomKeys(snap);

  useEffect(() => {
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
      offShown.then((f) => f());
    };
  }, []);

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

  // Файлы, брошенные в панель, — к открытой записи.
  const dropHover = useFileDrop(() => routeItem(route, snap), snack);

  const ctx = useMemo<Ctx | null>(
    () => (snap ? { snap, now, route, push, back, home, snack, run, quickFocus } : null),
    [snap, now, route, push, back, home, snack, run, quickFocus],
  );

  if (!ctx) return <div className="app" />;

  return (
    <AppContext.Provider value={ctx}>
      <div className={entering ? "app entering" : "app"}>
        {snap?.showWelcome ? <Welcome /> : <Screen route={route} key={screenKey(route)} />}
        <DropOverlay show={dropHover} />
        {snackView}
      </div>
    </AppContext.Provider>
  );
}

export function screenKey(route: Route): string {
  return route.name + ("id" in route && route.id ? `:${route.id}` : "") + ("section" in route && route.section ? `:${route.section}` : "");
}

export function Screen({ route }: { route: Route }) {
  switch (route.name) {
    case "home":
      return <Home />;
    case "item":
      return <ItemCard id={route.id} />;
    case "edit":
      return <Editor id={route.id} title={route.title} categoryId={route.categoryId} day={route.day} payment={route.payment} note={route.note} />;
    case "payments":
      return <PaymentsScreen />;
    case "expense":
      return <ExpenseScreen />;
    case "servers":
      return <ServersScreen />;
    case "server-edit":
      return <ServerEditor id={route.id} />;
    case "calendar":
      return <CalendarScreen />;
    case "notes":
      return <NotesList />;
    case "archive":
      return <ArchiveList />;
    case "trash":
      return <TrashList />;
    case "settings":
      return <SettingsScreen section={route.section} />;
    case "account":
      return <Account />;
    case "search":
      return <SearchScreen />;
    case "categories":
      return <CategoriesScreen />;
    case "category":
      return <CategoryScreen id={route.id} />;
  }
}
