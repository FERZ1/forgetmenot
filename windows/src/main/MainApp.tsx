// Главное окно: виды и категории слева, список в центре, карточка справа.
// Карточка, редактор, настройки и категории — те же экраны, что в панели:
// правая колонка для них — та же стопка, только список всегда рядом.
// Полосу заголовка окно рисует само, в цветах темы (0.5.1).

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { call, on } from "../lib/backend";
import * as D from "../lib/domain";
import * as F from "../lib/format";
import { t } from "../lib/i18n";
import { categoryCounts } from "../lib/search";
import { dayOf } from "../lib/time";
import { isOpen, startView } from "../lib/types";
import { AppContext, routeItem, Screen, screenKey, useApp, useLook, useNow, useSnack, useSnapshot, useZoomKeys, type Ctx, type Route } from "../panel/App";
import { Confirm, ConflictsBanner, StorageBanner, SyncIndicator, UpdateBanner } from "../panel/components";
import { DropOverlay, useFileDrop } from "../panel/content";
import { IconEdit, IconFlower, IconGear, IconPlus, IconSearch, IconWinClose, IconWinMaximize, IconWinMinimize, IconWinRestore } from "../panel/icons";
import { CategoryBody, sortedCategories } from "../panel/screens/Categories";
import { DaysList, QuickAdd, TodayList } from "../panel/screens/Home";
import { ArchiveBody, EmptyTrashButton, NotesBody, TrashBody } from "../panel/screens/Lists";
import { CalendarBody, CalendarDayPane } from "../panel/screens/Calendar";
import { PaymentsBody } from "../panel/screens/Payments";
import { ServersBody } from "../panel/screens/Servers";
import { isActiveServer, serversVisible } from "../lib/servers";
import { overview } from "../lib/money";
import { SearchResults } from "../panel/screens/Search";
import { Welcome } from "../panel/screens/Welcome";
import { Summary } from "./Summary";

type View =
  | { kind: "today" }
  | { kind: "week" }
  | { kind: "calendar" }
  | { kind: "all" }
  | { kind: "notes" }
  | { kind: "payments" }
  | { kind: "servers" }
  | { kind: "archive" }
  | { kind: "trash" }
  | { kind: "category"; id: string };

const NO_ROUTE: Route = { name: "home" };

const sameView = (a: View, b: View) => a.kind === b.kind && (a.kind !== "category" || (b.kind === "category" && a.id === b.id));

interface Counts {
  today: number;
  week: number;
  all: number;
  notes: number;
  /** Платежи: просроченные и ближайшие 30 дней. */
  payments: number;
  /** Серверы в работе. */
  servers: number;
  trash: number;
  categories: Map<string, number>;
}

function countViews(items: Parameters<typeof D.today>[0], now: number): Counts {
  const today = D.today(items, now);
  const week = D.byDays(items, now, D.WEEK_DAYS);
  return {
    today: today.overdue.length + today.today.length,
    week: week.overdue.length + week.days.reduce((n, d) => n + d.items.length, 0),
    all: items.filter(isOpen).length,
    notes: today.notesTotal,
    payments: (() => {
      const o = overview(items, now);
      return o.overdue.length + o.soon.length;
    })(),
    servers: items.filter(isActiveServer).length,
    trash: items.filter((i) => i.deletedAt !== null).length,
    categories: categoryCounts(items),
  };
}

// ------------------------------------------------------------------ полоса заголовка

/**
 * Своя полоса заголовка вместо белой системной: знак программы над левой
 * колонкой, место для перетаскивания и кнопки окна. Двойной щелчок — развернуть
 * или вернуть, как у системной. Края окна, тень и прилипание к краям — системные.
 */
function TitleBar({ plain }: { plain: boolean }) {
  const [maximized, setMaximized] = useState(false);
  useEffect(() => {
    call<boolean>("window_maximized").then((v) => setMaximized(Boolean(v)));
    const off = on<boolean>("window-maximized", (v) => setMaximized(Boolean(v)));
    return () => {
      off.then((f) => f());
    };
  }, []);
  const onDown = (e: React.MouseEvent) => {
    if (e.button !== 0 || (e.target as HTMLElement).closest("button")) return;
    e.preventDefault();
    call(e.detail === 2 ? "window_toggle_maximize" : "window_start_drag");
  };
  const restoreLabel = maximized ? t("window_restore") : t("window_maximize");
  return (
    <header className={plain ? "titlebar plain" : "titlebar"} onMouseDown={onDown}>
      <div className="titlebar-brand">
        <IconFlower size={15} />
        <span>forgetmenot</span>
      </div>
      <div className="titlebar-space" />
      <div className="titlebar-buttons">
        <button className="win-btn" onClick={() => call("window_minimize")} title={t("window_minimize")} aria-label={t("window_minimize")}>
          <IconWinMinimize />
        </button>
        <button className="win-btn" onClick={() => call("window_toggle_maximize")} title={restoreLabel} aria-label={restoreLabel}>
          {maximized ? <IconWinRestore /> : <IconWinMaximize />}
        </button>
        <button className="win-btn close" onClick={() => call("window_close")} title={t("window_close")} aria-label={t("window_close")}>
          <IconWinClose />
        </button>
      </div>
    </header>
  );
}

// ------------------------------------------------------------------ левая колонка

function Sidebar({
  view,
  counts,
  onView,
  onNew,
}: {
  view: View;
  counts: Counts;
  onView: (v: View) => void;
  onNew: () => void;
}) {
  const { snap, push, run } = useApp();
  const categories = sortedCategories(snap.categories);

  const onSync = () => {
    if (snap.sync.state === "needsLogin" || snap.sync.state === "failed") push({ name: "account" });
    else run("sync_now");
  };

  const nav = (v: View, label: string, count?: number, color?: string) => {
    const on = sameView(view, v);
    return (
      <button
        key={v.kind === "category" ? `cat:${v.id}` : v.kind}
        className={on ? "nav on" : "nav"}
        aria-current={on ? "page" : undefined}
        onClick={() => onView(v)}
      >
        {color && <i className="nav-dot" style={{ background: color }} />}
        <span className="nav-label">{label}</span>
        {count ? <span className="nav-count">{count}</span> : null}
      </button>
    );
  };

  return (
    <aside className="sidebar">
      <button className="btn primary new-entry" onClick={onNew} title="Ctrl+N">
        <IconPlus />
        {t("new_entry")}
      </button>
      <div className="side-scroll">
        <nav className="nav-group">
          {nav({ kind: "today" }, t("tab_today"), counts.today)}
          {nav({ kind: "week" }, t("tab_week"), counts.week)}
          {nav({ kind: "calendar" }, t("calendar"))}
          {nav({ kind: "all" }, t("nav_all"), counts.all)}
          {nav({ kind: "notes" }, t("nav_notes"), counts.notes)}
          {nav({ kind: "payments" }, t("payments_title"), counts.payments)}
          {serversVisible(snap.settings.servers, snap.items) && nav({ kind: "servers" }, t("servers_title"), counts.servers)}
        </nav>
        <div className="side-title">
          <span>{t("categories")}</span>
          <button
            className="icon-btn small"
            onClick={() => push({ name: "categories" })}
            title={t("categories_manage")}
            aria-label={t("categories_manage")}
          >
            <IconEdit />
          </button>
        </div>
        <nav className="nav-group">
          {categories.map((c) => nav({ kind: "category", id: c.id }, c.name, counts.categories.get(c.id), c.color))}
          {categories.length === 0 && (
            <button className="nav ghost" onClick={() => push({ name: "categories" })}>
              + {t("category_new")}
            </button>
          )}
        </nav>
        <div className="side-title">
          <span>{t("storage_section")}</span>
        </div>
        <nav className="nav-group">
          {nav({ kind: "archive" }, t("nav_archive"))}
          {nav({ kind: "trash" }, t("nav_trash"), counts.trash)}
        </nav>
      </div>
      <div className="side-foot">
        <SyncIndicator status={snap.sync} unsent={snap.unsent} onClick={onSync} />
        <span className="grow" />
        <button className="icon-btn" onClick={() => push({ name: "settings" })} title={t("nav_settings")} aria-label={t("nav_settings")}>
          <IconGear />
        </button>
      </div>
    </aside>
  );
}

// ------------------------------------------------------------------ средняя колонка

function ViewBody({ view }: { view: View }) {
  const { snap } = useApp();
  switch (view.kind) {
    case "today":
      return <TodayList items={snap.items} />;
    case "week":
      return <DaysList items={snap.items} days={D.WEEK_DAYS} showNotes={false} />;
    case "calendar":
      return (
        <div className="main-calendar">
          <CalendarBody wide />
        </div>
      );
    case "all":
      return <DaysList items={snap.items} showNotes />;
    case "notes":
      return <NotesBody />;
    case "payments":
      return <PaymentsBody />;
    case "servers":
      return <ServersBody />;
    case "archive":
      return <ArchiveBody />;
    case "trash":
      return <TrashBody />;
    case "category":
      return <CategoryBody id={view.id} />;
  }
}

function viewTitle(view: View, ctx: Ctx): string {
  switch (view.kind) {
    case "today":
      return t("tab_today");
    case "week":
      return t("tab_week");
    case "calendar":
      return t("calendar");
    case "all":
      return t("nav_all");
    case "notes":
      return t("nav_notes");
    case "payments":
      return t("payments_title");
    case "servers":
      return t("servers_title");
    case "archive":
      return t("nav_archive");
    case "trash":
      return t("nav_trash");
    case "category":
      return ctx.snap.categories.find((c) => c.id === view.id)?.name ?? "";
  }
}

// ------------------------------------------------------------------ окно

export function MainApp() {
  const snap = useSnapshot();
  const [now, refreshNow] = useNow();
  const { snack, run, view: snackView } = useSnack();
  const [view, setView] = useState<View>({ kind: "today" });
  const [pane, setPane] = useState<Route[]>([]);
  const [query, setQuery] = useState("");
  const [pending, setPending] = useState<(() => void) | null>(null);
  const searchRef = useRef<HTMLInputElement>(null);
  const paneRef = useRef(pane);
  paneRef.current = pane;
  const dirty = useRef(false);
  const viewRef = useRef(view);
  viewRef.current = view;
  // Экран при запуске (0.10.2): из настроек, как только они пришли, — один раз за запуск.
  // Закрытое крестиком окно только прячется и при новом показе остаётся, где было.
  const started = useRef(false);
  useEffect(() => {
    if (!snap || started.current) return;
    started.current = true;
    const first = startView(snap.settings.startScreen, serversVisible(snap.settings.servers, snap.items));
    if (first !== "today") setView({ kind: first });
  }, [snap]);
  useLook(snap);
  useZoomKeys(snap);

  /** Открыть другое в правой колонке; несохранённую правку — только с согласия. */
  const guard = useCallback((action: () => void) => {
    if (dirty.current) setPending(() => action);
    else action();
  }, []);

  const showItem = useCallback(
    (id: string | null) => {
      if (id) guard(() => setPane([{ name: "item", id }]));
    },
    [guard],
  );

  // Какую запись показать — забирается при загрузке окна и при каждом его появлении.
  useEffect(() => {
    call<string | null>("main_intent").then(showItem);
    const off = on<string | null>("main-shown", (id) => {
      refreshNow();
      if (id) {
        call("main_intent");
        showItem(id);
      }
    });
    return () => {
      off.then((f) => f());
    };
  }, [showItem]);

  const push = useCallback(
    (r: Route) => {
      switch (r.name) {
        case "settings":
          // Раздел настроек открывается поверх их списка — «назад» ведёт к списку.
          if (r.section && paneRef.current[paneRef.current.length - 1]?.name === "settings") setPane((p) => [...p, r]);
          else guard(() => setPane([r]));
          break;
        case "item":
        case "categories":
        case "expense":
          guard(() => setPane([r]));
          break;
        case "edit":
        case "server-edit": {
          const top = paneRef.current[paneRef.current.length - 1];
          if (r.id && top?.name === "item" && top.id === r.id) setPane((p) => [...p, r]);
          else guard(() => setPane([r]));
          break;
        }
        case "account":
          setPane((p) => [...p, r]);
          break;
        case "notes":
        case "archive":
        case "trash":
        case "calendar":
        case "payments":
        case "servers":
          setQuery("");
          setView({ kind: r.name });
          break;
        case "category":
          setQuery("");
          setView({ kind: "category", id: r.id });
          break;
        case "search":
          searchRef.current?.focus();
          break;
        case "home":
          guard(() => setPane([]));
          break;
      }
    },
    [guard],
  );
  const back = useCallback(() => setPane((p) => p.slice(0, -1)), []);
  const home = useCallback(() => guard(() => setPane([])), [guard]);
  const afterCreate = useCallback((id: string) => setPane([{ name: "item", id }]), []);
  const setDirty = useCallback((value: boolean) => {
    dirty.current = value;
  }, []);

  const newEntry = useCallback(() => {
    const v = viewRef.current;
    if (v.kind === "servers") return push({ name: "server-edit" });
    push({
      name: "edit",
      categoryId: v.kind === "category" ? v.id : undefined,
      payment: v.kind === "payments" || undefined,
      note: v.kind === "notes" || undefined,
    });
  }, [push]);

  const selectView = useCallback((v: View) => {
    setQuery("");
    setView(v);
  }, []);

  // Клавиши окна: Ctrl+F — поиск, Ctrl+N — новая запись, Esc — закрыть карточку.
  // По расположению клавиш: Ctrl+А в русской раскладке — тоже поиск.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.defaultPrevented) return;
      const ctrl = (e.ctrlKey || e.metaKey) && !e.altKey && !e.shiftKey;
      if (ctrl && e.code === "KeyF") {
        e.preventDefault();
        searchRef.current?.focus();
        searchRef.current?.select();
      } else if (ctrl && e.code === "KeyN") {
        e.preventDefault();
        newEntry();
      } else if (e.key === "Escape" && paneRef.current.length > 0) {
        e.preventDefault();
        back();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [newEntry, back]);

  // Категорию удалили (здесь или на другом устройстве) — её вида больше нет.
  // Так же с серверами: раздел выключили, а серверов нет.
  useEffect(() => {
    if (snap && view.kind === "category" && !snap.categories.some((c) => c.id === view.id)) setView({ kind: "today" });
    if (snap && view.kind === "servers" && !serversVisible(snap.settings.servers, snap.items)) setView({ kind: "today" });
  }, [snap?.categories, snap?.settings.servers, snap?.items, view]);

  const route = useMemo(() => pane[pane.length - 1] ?? NO_ROUTE, [pane]);
  const dropHover = useFileDrop(() => routeItem(route, snap), snack);
  const counts = useMemo(() => countViews(snap?.items ?? [], now), [snap?.items, now]);

  const ctx = useMemo<Ctx | null>(
    () =>
      snap
        ? { snap, now, route, push, back, home, snack, run, quickFocus: 0, afterCreate, closeTop: pane.length === 1, setDirty }
        : null,
    [snap, now, route, push, back, home, snack, run, afterCreate, pane.length, setDirty],
  );

  if (!ctx) return <div className="main-shell" />;

  // Ещё не вошли и не выбрали «пока без сервера» — сначала вход или регистрация.
  if (ctx.snap.showWelcome) {
    return (
      <AppContext.Provider value={ctx}>
        <div className="main-shell">
          <TitleBar plain />
          <div className="main-welcome">
            <Welcome />
          </div>
          {snackView}
        </div>
      </AppContext.Provider>
    );
  }

  const searching = query.trim() !== "";
  const top = pane[pane.length - 1];
  const quickAdd =
    !searching && view.kind !== "archive" && view.kind !== "trash" && view.kind !== "calendar" && view.kind !== "payments" && view.kind !== "servers";

  return (
    <AppContext.Provider value={ctx}>
      <div className="main-shell">
        <TitleBar plain={false} />
        <div className={view.kind === "calendar" && !searching ? "main-window calendar" : "main-window"}>
          <Sidebar view={view} counts={counts} onView={selectView} onNew={newEntry} />

          <section className="center">
            <header className="center-top">
              <div className="titles">
                <h1>{searching ? t("search") : viewTitle(view, ctx)}</h1>
                {!searching && view.kind === "today" && <div className="sub">{F.weekdayDate(dayOf(now))}</div>}
              </div>
              {!searching && view.kind === "trash" && <EmptyTrashButton />}
              <label className="search-box" title={t("search_hint")}>
                <IconSearch />
                <input
                  ref={searchRef}
                  type="search"
                  value={query}
                  maxLength={200}
                  placeholder={`${t("search")} · Ctrl+F`}
                  aria-label={t("search_placeholder")}
                  onChange={(e) => setQuery(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Escape" && query) {
                      e.preventDefault();
                      setQuery("");
                    }
                  }}
                />
              </label>
            </header>
            {quickAdd && <QuickAdd categoryId={view.kind === "category" ? view.id : undefined} />}
            <UpdateBanner />
            <ConflictsBanner />
            <StorageBanner />
            <div className="content">{searching ? <SearchResults query={query} /> : <ViewBody view={view} />}</div>
            <div className="center-foot">{t("main_hint")}</div>
          </section>

          <section className="pane">
            {top ? (
              <div className="pane-screen" key={screenKey(top)}>
                <Screen route={top} />
              </div>
            ) : view.kind === "calendar" && !searching ? (
              <CalendarDayPane />
            ) : (
              <Summary onOverdue={() => selectView({ kind: "today" })} />
            )}
          </section>

          <DropOverlay show={dropHover} />
          {snackView}
          {pending && (
            <Confirm
              title={t("discard_title")}
              text={t("discard_text")}
              confirm={t("discard_confirm")}
              danger
              onCancel={() => setPending(null)}
              onConfirm={() => {
                const action = pending;
                setPending(null);
                dirty.current = false;
                action();
              }}
            />
          )}
        </div>
      </div>
    </AppContext.Provider>
  );
}
