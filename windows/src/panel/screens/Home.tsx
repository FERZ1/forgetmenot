// Главный экран: быстрая запись, «Сегодня | 7 дней | Все».

import { useEffect, useRef, useState } from "react";
import * as D from "../../lib/domain";
import * as F from "../../lib/format";
import { plural, t } from "../../lib/i18n";
import { dayOf } from "../../lib/time";
import { serversVisible } from "../../lib/servers";
import type { Item } from "../../lib/types";
import { useApp } from "../App";
import { call } from "../../lib/backend";
import {
  ConflictsBanner,
  ItemRow,
  Menu,
  Section,
  SectionHeader,
  Segmented,
  StorageBanner,
  SyncIndicator,
  UpdateBanner,
} from "../components";
import { IconCalendar, IconMore, IconPin, IconSearch } from "../icons";

type When = "evening" | "morning" | "none";

/**
 * Записать за два движения: горячая клавиша — и печатать. Enter записывает.
 * В категории главного окна запись сразу попадает в эту категорию.
 */
export function QuickAdd({ categoryId }: { categoryId?: string }) {
  const { now, run, snack, push, quickFocus } = useApp();
  const [title, setTitle] = useState("");
  const evening = D.todayEvening(now);
  const [when, setWhen] = useState<When>(evening ? "evening" : "morning");
  const input = useRef<HTMLInputElement>(null);

  useEffect(() => {
    input.current?.focus();
  }, [quickFocus]);

  // Вечер прошёл, пока панель была открыта, — «сегодня 18:00» больше не предлагается.
  useEffect(() => {
    if (when === "evening" && !evening) setWhen("morning");
  }, [when, evening]);

  const deadlineFor = (w: When): number | null =>
    w === "none" ? null : w === "evening" && evening ? evening : D.tomorrowMorning(Date.now());

  const submit = async () => {
    const text = title.trim();
    if (!text) return;
    const deadlineAt = deadlineFor(when);
    const created = await run<Item>("create_item", {
      title: text,
      body: "",
      deadlineAt,
      priority: "normal",
      reminders: deadlineAt === null ? [] : D.DEFAULT_OFFSETS,
      content: categoryId ? { categoryIds: [categoryId], tags: [], checklist: [], attachments: [] } : null,
    });
    if (!created) return;
    setTitle("");
    snack(t("quick_added", created.deadlineAt === null ? t("when_none") : F.deadline(created.deadlineAt, Date.now())), () =>
      run("delete_forever", { id: created.id }),
    );
  };

  return (
    <div className="quick">
      <input
        ref={input}
        value={title}
        maxLength={500}
        placeholder={t("quick_placeholder")}
        onChange={(e) => setTitle(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === "Enter" && !e.shiftKey && !e.ctrlKey) {
            e.preventDefault();
            submit();
          } else if (e.key === "Enter") {
            e.preventDefault();
            push({ name: "edit", title, categoryId });
            setTitle("");
          } else if (e.key === "Escape" && title) {
            e.preventDefault();
            setTitle("");
          }
        }}
      />
      {title.trim() && (
        <div className="when">
          {evening && (
            <button className={when === "evening" ? "chip on" : "chip"} onClick={() => setWhen("evening")}>
              {t("when_today_at", F.time(evening))}
            </button>
          )}
          <button className={when === "morning" ? "chip on" : "chip"} onClick={() => setWhen("morning")}>
            {t("when_tomorrow_at", F.time(D.tomorrowMorning(now)))}
          </button>
          <button className={when === "none" ? "chip on" : "chip"} onClick={() => setWhen("none")}>
            {t("when_none")}
          </button>
          <button
            className="chip"
            onClick={() => {
              push({ name: "edit", title, categoryId });
              setTitle("");
            }}
          >
            {t("quick_more")}
          </button>
        </div>
      )}
    </div>
  );
}

export function TodayList({ items }: { items: Item[] }) {
  const { now, push } = useApp();
  // Закреплённые (0.10.0) — наверху, со сроком или без; в остальных разделах их нет.
  const pinned = D.pinnedOpen(items);
  const state = D.today(D.unpinned(items), now);
  const more = state.notesTotal - state.latestNotes.length;
  return (
    <>
      <Section title={t("section_pinned")} items={pinned} />
      <Section title={t("section_overdue")} items={state.overdue} />
      <Section title={t("section_today")} items={state.today} />
      {D.today(items, now).isEmptyDay && (
        <>
          <div className="empty">
            <h3>{t("empty_day_title")}</h3>
            <div>{t("empty_day_subtitle")}</div>
          </div>
          <Section title={t("section_upcoming")} items={state.upcoming} count={false} />
        </>
      )}
      {state.notesTotal > 0 && (
        <>
          <SectionHeader title={t("section_notes")} count={state.notesTotal} />
          {state.latestNotes.map((i) => (
            <ItemRow key={i.id} item={i} />
          ))}
          {more > 0 && (
            <button className="link" onClick={() => push({ name: "notes" })}>
              {plural("more_notes", more)} →
            </button>
          )}
        </>
      )}
    </>
  );
}

export function DaysList({ items, days, showNotes }: { items: Item[]; days?: number; showNotes: boolean }) {
  const { now } = useApp();
  // «Все» — с закреплёнными наверху; «7 дней» — по дням, как календарь.
  const pinned = days === undefined ? D.pinnedOpen(items) : [];
  const state = D.byDays(days === undefined ? D.unpinned(items) : items, now, days);
  const today = dayOf(now);
  const empty = pinned.length === 0 && state.overdue.length === 0 && state.days.length === 0 && (!showNotes || state.notes.length === 0);
  return (
    <>
      <Section title={t("section_pinned")} items={pinned} />
      <Section title={t("section_overdue")} items={state.overdue} />
      {state.days.map((d) => (
        <Section key={d.day} title={F.dayTitle(d.day, today)} items={d.items} />
      ))}
      {showNotes && <Section title={t("section_notes")} items={state.notes} />}
      {empty && <div className="empty">{t("empty_list")}</div>}
    </>
  );
}

export function Home() {
  const { snap, now, push, run } = useApp();
  const [tab, setTab] = useState(0);

  const onSync = () => {
    if (snap.sync.state === "needsLogin" || snap.sync.state === "failed") push({ name: "account" });
    else run("sync_now");
  };

  return (
    <>
      <div className="topbar">
        <div className="titles">
          <h1>forgetmenot</h1>
          <div className="sub">{F.weekdayDate(dayOf(now))}</div>
        </div>
        <SyncIndicator status={snap.sync} unsent={snap.unsent} onClick={onSync} />
        <button className="icon-btn" title={t("calendar")} aria-label={t("calendar")} onClick={() => push({ name: "calendar" })}>
          <IconCalendar />
        </button>
        <button className="icon-btn" title={t("search")} aria-label={t("search")} onClick={() => push({ name: "search" })}>
          <IconSearch />
        </button>
        <button
          className={snap.pinned ? "icon-btn on" : "icon-btn"}
          title={t(snap.pinned ? "unpin" : "pin")}
          aria-label={t(snap.pinned ? "unpin" : "pin")}
          aria-pressed={snap.pinned}
          onClick={() => run("panel_pin", { pinned: !snap.pinned })}
        >
          <IconPin />
        </button>
        <Menu
          button={(toggle) => (
            <button className="icon-btn" onClick={toggle} title={t("menu")} aria-label={t("menu")}>
              <IconMore />
            </button>
          )}
        >
          {(close) => (
            <>
              <button onClick={() => (close(), call("main_open", { item: null }))}>{t("main_window")}</button>
              <hr />
              <button onClick={() => (close(), push({ name: "calendar" }))}>{t("calendar")}</button>
              <button onClick={() => (close(), push({ name: "payments" }))}>{t("payments_title")}</button>
              {serversVisible(snap.settings.servers, snap.items) && (
                <button onClick={() => (close(), push({ name: "servers" }))}>{t("servers_title")}</button>
              )}
              <button onClick={() => (close(), push({ name: "categories" }))}>{t("categories")}</button>
              <button onClick={() => (close(), push({ name: "notes" }))}>{t("nav_notes")}</button>
              <button onClick={() => (close(), push({ name: "archive" }))}>{t("nav_archive")}</button>
              <button onClick={() => (close(), push({ name: "trash" }))}>{t("nav_trash")}</button>
              <button onClick={() => (close(), push({ name: "settings" }))}>{t("nav_settings")}</button>
              <hr />
              <button onClick={() => (close(), run("panel_hide"))}>{t("hide_panel")}</button>
              <button onClick={() => run("quit")}>{t("quit_app")}</button>
            </>
          )}
        </Menu>
      </div>
      <QuickAdd />
      <UpdateBanner />
      <ConflictsBanner />
      <StorageBanner />
      <Segmented options={[t("tab_today"), t("tab_week"), t("tab_all")]} selected={tab} onSelect={setTab} />
      <div className="content">
        {tab === 0 && <TodayList items={snap.items} />}
        {tab === 1 && <DaysList items={snap.items} days={D.WEEK_DAYS} showNotes={false} />}
        {tab === 2 && <DaysList items={snap.items} showNotes />}
      </div>
    </>
  );
}
