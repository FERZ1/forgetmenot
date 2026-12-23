// Календарь: месяц, неделя и день. Цвет у дня — срочность задачи; кольцо —
// будущий раз повторяющейся задачи. Срок переносится перетаскиванием задачи на
// другой день — мышью (lib/drag.ts): время суток остаётся прежним. У
// повторяющейся задачи переносится только этот раз — расписание идёт дальше.
//
// 0.10.0: в главном окне в клетках месяца — короткие названия со временем,
// «+ ещё N», выходные оттенком, сегодняшнее число — кружком; список выбранного
// дня — справа, вместо сводки. В узкой панели — точки и список под сеткой.

import { useEffect, useMemo, useState } from "react";
import { call } from "../../lib/backend";
import { urgencyOf } from "../../lib/domain";
import { startDrag } from "../../lib/drag";
import * as F from "../../lib/format";
import { plural, t } from "../../lib/i18n";
import { mondayOf, monthStart, shiftMonth, visibleRange, weekTitle } from "../../lib/calendar";
import { atLocal, dayAsDate, dayOf, timeOf } from "../../lib/time";
import { isOpen, type Item, type RepeatTime } from "../../lib/types";
import { useApp, type Ctx } from "../App";
import { ItemRow, Segmented, TopBar, urgencyColor } from "../components";
import { IconPlus, IconRepeat } from "../icons";
import { monthTitle } from "../picker";

import type { CalendarView as View } from "../../lib/calendar";
const VIEWS: View[] = ["day", "week", "month"];

/** Сколько названий помещается в клетку месяца в главном окне. */
const CELL_LINES = 3;

// Вид и выбранный день переживают уход на карточку и обратно и общие у сетки
// и списка дня справа (главное окно).
let remembered: { view: View; day: number | null } = { view: "month", day: null };
const listeners = new Set<() => void>();

function useRemembered(today: number): [View, number, (patch: Partial<typeof remembered>) => void] {
  const [, redraw] = useState(0);
  useEffect(() => {
    const listener = () => redraw((n) => n + 1);
    listeners.add(listener);
    return () => {
      listeners.delete(listener);
    };
  }, []);
  const set = (patch: Partial<typeof remembered>) => {
    remembered = { ...remembered, ...patch };
    for (const listener of listeners) listener();
  };
  return [remembered.view, remembered.day ?? today, set];
}

interface Entry {
  item: Item;
  at: number;
  /** Будущий раз повторяющейся задачи — не срок, а то, что им станет. */
  future: boolean;
}

/** Записи по дням с from по to: сроки и будущие разы повторов (их считает ядро). */
function useEntries(from: number, to: number): Map<number, Entry[]> {
  const { snap } = useApp();
  const repeatKey = snap.items
    .filter((i) => i.repeat !== null && isOpen(i))
    .map((i) => `${i.id}:${i.deadlineAt}:${JSON.stringify(i.repeat)}`)
    .join("|");
  const [repeats, setRepeats] = useState<RepeatTime[]>([]);
  useEffect(() => {
    let alive = true;
    if (!repeatKey) {
      setRepeats([]);
      return;
    }
    call<RepeatTime[]>("calendar_repeats", { from: atLocal(from, 0, 0), to: atLocal(to + 1, 0, 0) - 1 })
      .then((r) => alive && setRepeats(r))
      .catch(() => alive && setRepeats([]));
    return () => {
      alive = false;
    };
  }, [from, to, repeatKey]);

  return useMemo(() => {
    const map = new Map<number, Entry[]>();
    const add = (entry: Entry) => {
      const day = dayOf(entry.at);
      if (day < from || day > to) return;
      const list = map.get(day) ?? [];
      list.push(entry);
      map.set(day, list);
    };
    const byId = new Map(snap.items.map((i) => [i.id, i]));
    for (const item of snap.items) {
      if (isOpen(item) && item.deadlineAt !== null) add({ item, at: item.deadlineAt, future: false });
    }
    for (const r of repeats) {
      const item = byId.get(r.itemId);
      if (item && isOpen(item)) add({ item, at: r.at, future: true });
    }
    for (const list of map.values()) list.sort((a, b) => a.at - b.at || a.item.title.localeCompare(b.item.title));
    return map;
  }, [snap.items, repeats, from, to]);
}

/** Перенести срок задачи на другой день — время суток то же. */
async function moveTo({ snap, run, snack }: Ctx, id: string, day: number) {
  const item = snap.items.find((i) => i.id === id);
  if (!item || item.deadlineAt === null) return;
  const { h, m } = timeOf(item.deadlineAt);
  const next = atLocal(day, h, m);
  if (next === item.deadlineAt) return;
  const done = await run<null>("set_deadline", { id, deadlineAt: next });
  if (done !== undefined) snack(t("snack_postponed", F.deadline(next, Date.now())), () => run("put_item", { item }));
}

export function CalendarScreen() {
  return (
    <>
      <TopBar title={t("calendar")} />
      <div className="content padded">
        <CalendarBody />
      </div>
    </>
  );
}

/** wide — главное окно: названия в клетках, список дня — справа. */
export function CalendarBody({ wide }: { wide?: boolean }) {
  const ctx = useApp();
  const { now, push } = ctx;
  const today = dayOf(now);
  const [view, selected, remember] = useRemembered(today);
  const setView = (v: View) => remember({ view: v });
  const setSelected = (d: number) => remember({ day: d });
  const { from, to } = visibleRange(view, selected);
  const byDay = useEntries(from, to);
  const onMove = (id: string, day: number) => moveTo(ctx, id, day);

  const go = (delta: number) => {
    if (view === "month") setSelected(shiftMonth(selected, delta));
    else setSelected(selected + delta * (view === "week" ? 7 : 1));
  };
  const showsToday = today >= from && today <= to && (view !== "month" || selected === today);

  const title =
    view === "month" ? monthTitle(dayAsDate(selected).getUTCFullYear(), dayAsDate(selected).getUTCMonth())
    : view === "week" ? weekTitle(mondayOf(selected))
    : F.dayTitle(selected, today);
  const monthCount =
    view === "month"
      ? [...byDay.entries()].filter(([d]) => monthStart(d) === monthStart(selected)).reduce((n, [, l]) => n + l.filter((e) => !e.future).length, 0)
      : 0;
  const [prevLabel, nextLabel] =
    view === "month" ? [t("month_previous"), t("month_next")] : view === "week" ? [t("week_previous"), t("week_next")] : [t("day_previous"), t("day_next")];

  const newOnDay = (day: number) => push({ name: "edit", day });

  return (
    <div className={wide ? "cal wide" : "cal"}>
      <div className="cal-head">
        <button className="icon-btn" onClick={() => go(-1)} title={prevLabel} aria-label={prevLabel}>
          ‹
        </button>
        <div className="cal-title">
          <span>{title}</span>
          {monthCount > 0 && <span className="cal-count">{plural("calendar_tasks", monthCount)}</span>}
        </div>
        <button className="icon-btn" onClick={() => go(1)} title={nextLabel} aria-label={nextLabel}>
          ›
        </button>
        {!showsToday && (
          <button className="btn small" onClick={() => setSelected(today)}>
            {t("calendar_today")}
          </button>
        )}
      </div>
      <Segmented options={VIEWS.map((v) => t(`calendar_${v}` as const))} selected={VIEWS.indexOf(view)} onSelect={(i) => setView(VIEWS[i])} />

      {view === "month" && (
        <>
          <MonthGrid
            from={from}
            to={to}
            selected={selected}
            today={today}
            byDay={byDay}
            wide={Boolean(wide)}
            onPick={setSelected}
            onOpenDay={(d) => remember({ day: d, view: "day" })}
            onMove={onMove}
          />
          {!wide && <DayEntries day={selected} today={today} entries={byDay.get(selected) ?? []} draggable onMove={onMove} onNew={newOnDay} />}
        </>
      )}
      {view === "week" &&
        Array.from({ length: 7 }, (_, i) => from + i).map((day) => (
          <div key={day} className="cal-week-day" data-drop={day}>
            <DayEntries
              day={day}
              today={today}
              entries={byDay.get(day) ?? []}
              draggable
              compact
              onMove={onMove}
              onTitle={() => remember({ day, view: "day" })}
            />
          </div>
        ))}
      {view === "day" && <DayEntries day={selected} today={today} entries={byDay.get(selected) ?? []} onMove={onMove} onNew={newOnDay} />}

      {view !== "day" && <div className="hint">{t("calendar_drag_hint")}</div>}
    </div>
  );
}

/** Список выбранного дня справа от сетки (главное окно, 0.10.0). */
export function CalendarDayPane() {
  const ctx = useApp();
  const today = dayOf(ctx.now);
  const [view, selected] = useRemembered(today);
  const entries = useEntries(selected, selected).get(selected) ?? [];
  if (view !== "month") return <div className="pane-empty">{t("summary_hint")}</div>;
  return (
    <div className="cal-day-pane">
      <DayEntries
        day={selected}
        today={today}
        entries={entries}
        draggable
        onMove={(id, day) => moveTo(ctx, id, day)}
        onNew={(day) => ctx.push({ name: "edit", day })}
      />
    </div>
  );
}

const isWeekend = (day: number) => {
  const wd = dayAsDate(day).getUTCDay();
  return wd === 0 || wd === 6;
};

function MonthGrid({
  from,
  to,
  selected,
  today,
  byDay,
  wide,
  onPick,
  onOpenDay,
  onMove,
}: {
  from: number;
  to: number;
  selected: number;
  today: number;
  byDay: Map<number, Entry[]>;
  wide: boolean;
  onPick: (day: number) => void;
  onOpenDay: (day: number) => void;
  onMove: (id: string, day: number) => void;
}) {
  const { now, push } = useApp();
  const month = dayAsDate(selected).getUTCMonth();
  const days = Array.from({ length: to - from + 1 }, (_, i) => from + i);
  const color = (e: Entry) => (e.future ? urgencyColor.calm : urgencyColor[urgencyOf(e.item, now)]);
  return (
    <div className={wide ? "cal-grid wide" : "cal-grid"}>
      {F.weekdayShort().map((name, i) => (
        <span key={name} className={i >= 5 ? "cal-wd weekend" : "cal-wd"}>
          {name}
        </span>
      ))}
      {days.map((day) => {
        const entries = byDay.get(day) ?? [];
        const classes = [
          "cal-day",
          dayAsDate(day).getUTCMonth() !== month ? "out" : "",
          isWeekend(day) ? "weekend" : "",
          day === today ? "today" : "",
          day === selected ? "on" : "",
          day < today ? "past" : "",
        ]
          .filter(Boolean)
          .join(" ");
        const shown = wide ? entries.slice(0, entries.length > CELL_LINES ? CELL_LINES - 1 : CELL_LINES) : entries.slice(0, 3);
        const hidden = entries.length - shown.length;
        return (
          <div
            key={day}
            className={classes}
            data-drop={day}
            role="button"
            tabIndex={0}
            aria-pressed={day === selected}
            aria-label={F.weekdayDate(day)}
            onClick={() => onPick(day)}
            onDoubleClick={() => onOpenDay(day)}
            onKeyDown={(e) => {
              if (e.key === "Enter" || e.key === " ") {
                e.preventDefault();
                onPick(day);
              }
            }}
          >
            <span className="num">{dayAsDate(day).getUTCDate()}</span>
            {wide ? (
              <span className="cal-entries">
                {shown.map((e) => (
                  <span
                    key={`${e.item.id}:${e.at}`}
                    className={e.future ? "cal-entry future" : "cal-entry"}
                    title={`${F.time(e.at)} ${e.item.title}`}
                    onPointerDown={
                      e.future
                        ? undefined
                        : (ev) => startDrag(ev, { payload: e.item.id, label: e.item.title, onDrop: (id, target) => onMove(id, Number(target.dataset.drop)) })
                    }
                    onClick={(ev) => {
                      ev.stopPropagation();
                      onPick(day);
                      push({ name: "item", id: e.item.id });
                    }}
                  >
                    <i className={e.future ? "future" : ""} style={e.future ? { borderColor: color(e) } : { background: color(e) }} />
                    <span className="at">{F.time(e.at)}</span>
                    <span className="what">{e.item.title}</span>
                  </span>
                ))}
                {hidden > 0 && <span className="cal-more">{t("calendar_more", hidden)}</span>}
              </span>
            ) : (
              <span className="cal-dots">
                {shown.map((e, i) => (
                  <i key={i} className={e.future ? "future" : ""} style={e.future ? { borderColor: color(e) } : { background: color(e) }} />
                ))}
                {hidden > 0 && <b>+{hidden}</b>}
              </span>
            )}
          </div>
        );
      })}
    </div>
  );
}

function DayEntries({
  day,
  today,
  entries,
  draggable,
  compact,
  onMove,
  onNew,
  onTitle,
}: {
  day: number;
  today: number;
  entries: Entry[];
  draggable?: boolean;
  compact?: boolean;
  onMove: (id: string, day: number) => void;
  onNew?: (day: number) => void;
  onTitle?: () => void;
}) {
  return (
    <div className={compact ? "cal-list compact" : "cal-list"}>
      <div className="cal-list-head">
        {onTitle ? (
          <button className="cal-list-title link" onClick={onTitle}>
            {F.dayTitle(day, today)}
          </button>
        ) : (
          <span className="cal-list-title">{F.dayTitle(day, today)}</span>
        )}
        {onNew && day >= today && (
          <button className="icon-btn small" onClick={() => onNew(day)} title={t("new_entry")} aria-label={t("new_entry")}>
            <IconPlus />
          </button>
        )}
      </div>
      {entries.length === 0 && !compact && <div className="hint">{t("calendar_empty_day")}</div>}
      {entries.map((e) =>
        e.future ? (
          <FutureRow key={`${e.item.id}:${e.at}`} entry={e} />
        ) : (
          <div
            key={e.item.id}
            className="cal-drag"
            onPointerDown={
              draggable
                ? (ev) => startDrag(ev, { payload: e.item.id, label: e.item.title, onDrop: (id, target) => onMove(id, Number(target.dataset.drop)) })
                : undefined
            }
          >
            <ItemRow item={e.item} />
          </div>
        ),
      )}
    </div>
  );
}

/** Будущий раз повторяющейся задачи: не срок, поэтому без действий; щелчок — карточка самой задачи. */
function FutureRow({ entry }: { entry: Entry }) {
  const { push } = useApp();
  return (
    <div className="row future" role="button" title={t("calendar_repeat_hint")} onClick={() => push({ name: "item", id: entry.item.id })}>
      <div className="stripe" />
      <span className="row-check-space" />
      <div className="body">
        <div className="title">{entry.item.title}</div>
        <div className="meta">
          <span>{F.time(entry.at)}</span>
          <span className="repeat-mark">
            <IconRepeat />
            {t("repeat_mark")}
          </span>
        </div>
      </div>
    </div>
  );
}
