// Календарь: месяц, неделя и день. Точка на дне — задача, её цвет —
// срочность; кольцо — будущий раз повторяющейся задачи. Срок переносится
// перетаскиванием задачи на другой день — мышью (lib/drag.ts): время суток
// остаётся прежним. У повторяющейся задачи переносится только этот раз —
// расписание идёт дальше как было.

import { useEffect, useMemo, useState } from "react";
import { call } from "../../lib/backend";
import { urgencyOf } from "../../lib/domain";
import { startDrag } from "../../lib/drag";
import * as F from "../../lib/format";
import { plural, t } from "../../lib/i18n";
import { mondayOf, monthStart, shiftMonth, visibleRange, weekTitle } from "../../lib/calendar";
import { atLocal, dayAsDate, dayOf, timeOf } from "../../lib/time";
import { isOpen, type Item, type RepeatTime } from "../../lib/types";
import { useApp } from "../App";
import { ItemRow, Segmented, TopBar, urgencyColor } from "../components";
import { IconPlus, IconRepeat } from "../icons";
import { monthTitle } from "../picker";

import type { CalendarView as View } from "../../lib/calendar";
const VIEWS: View[] = ["day", "week", "month"];

// Вид и выбранный день переживают уход на карточку и обратно.
let remembered: { view: View; day: number | null } = { view: "month", day: null };

interface Entry {
  item: Item;
  at: number;
  /** Будущий раз повторяющейся задачи — не срок, а то, что им станет. */
  future: boolean;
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

export function CalendarBody() {
  const { snap, now, push, run, snack } = useApp();
  const today = dayOf(now);
  const [view, setView] = useState<View>(remembered.view);
  const [selected, setSelected] = useState<number>(remembered.day ?? today);
  remembered = { view, day: selected };
  const { from, to } = visibleRange(view, selected);

  // Следующие разы повторяющихся задач считает ядро — тем же расписанием, что и звонки.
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

  const byDay = useMemo(() => {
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

  const moveTo = async (id: string, day: number) => {
    const item = snap.items.find((i) => i.id === id);
    if (!item || item.deadlineAt === null) return;
    const { h, m } = timeOf(item.deadlineAt);
    const next = atLocal(day, h, m);
    if (next === item.deadlineAt) return;
    const done = await run<null>("set_deadline", { id, deadlineAt: next });
    if (done !== undefined) snack(t("snack_postponed", F.deadline(next, Date.now())), () => run("put_item", { item }));
  };

  const go = (delta: number) => {
    if (view === "month") setSelected((d) => shiftMonth(d, delta));
    else setSelected((d) => d + delta * (view === "week" ? 7 : 1));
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
    <div className="cal">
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
          <MonthGrid from={from} to={to} selected={selected} today={today} byDay={byDay} now={now} onPick={setSelected} onOpenDay={(d) => (setSelected(d), setView("day"))} />
          <DayEntries day={selected} today={today} entries={byDay.get(selected) ?? []} draggable onMove={moveTo} onNew={newOnDay} />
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
              onMove={moveTo}
              onTitle={() => (setSelected(day), setView("day"))}
            />
          </div>
        ))}
      {view === "day" && <DayEntries day={selected} today={today} entries={byDay.get(selected) ?? []} onMove={moveTo} onNew={newOnDay} />}

      {view !== "day" && <div className="hint">{t("calendar_drag_hint")}</div>}
    </div>
  );
}

function MonthGrid({
  from,
  to,
  selected,
  today,
  byDay,
  now,
  onPick,
  onOpenDay,
}: {
  from: number;
  to: number;
  selected: number;
  today: number;
  byDay: Map<number, Entry[]>;
  now: number;
  onPick: (day: number) => void;
  onOpenDay: (day: number) => void;
}) {
  const month = dayAsDate(selected).getUTCMonth();
  const days = Array.from({ length: to - from + 1 }, (_, i) => from + i);
  return (
    <div className="cal-grid">
      {F.weekdayShort().map((name) => (
        <span key={name} className="cal-wd">
          {name}
        </span>
      ))}
      {days.map((day) => {
        const entries = byDay.get(day) ?? [];
        const classes = [
          "cal-day",
          dayAsDate(day).getUTCMonth() !== month ? "out" : "",
          day === today ? "today" : "",
          day === selected ? "on" : "",
          day < today ? "past" : "",
        ];
        return (
          <button
            key={day}
            className={classes.join(" ").trim()}
            data-drop={day}
            aria-pressed={day === selected}
            aria-label={F.weekdayDate(day)}
            onClick={() => onPick(day)}
            onDoubleClick={() => onOpenDay(day)}
          >
            <span className="num">{dayAsDate(day).getUTCDate()}</span>
            <span className="cal-dots">
              {entries.slice(0, 3).map((e, i) => {
                const color = e.future ? urgencyColor.calm : urgencyColor[urgencyOf(e.item, now)];
                return <i key={i} className={e.future ? "future" : ""} style={e.future ? { borderColor: color } : { background: color }} />;
              })}
              {entries.length > 3 && <b>+{entries.length - 3}</b>}
            </span>
          </button>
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
