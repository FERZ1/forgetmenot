// Дата и время без оглядки на язык Windows: поле «18:00» всегда в 24 часа,
// календарь всегда с понедельника. Встроенные поля браузера в английской
// Windows показывают AM/PM, а весь остальной интерфейс — 24 часа.

import { useState } from "react";
import { locale, t } from "../lib/i18n";
import { atLocal, dayAsDate, dayOf, MINUTE, pad2, timeOf } from "../lib/time";

/** «18:00», «1800», «18.00», «9:5» не принимаем, «9» — это 09:00. */
export function parseTime(text: string): number | null {
  const match = /^\s*(\d{1,2})(?:\s*[:.\-\s]?\s*(\d{2}))?\s*$/.exec(text);
  if (!match) return null;
  const h = Number(match[1]);
  const m = match[2] === undefined ? 0 : Number(match[2]);
  return h < 24 && m < 60 ? h * 60 + m : null;
}

export function formatTime(minutes: number): string {
  return `${pad2(Math.floor(minutes / 60))}:${pad2(minutes % 60)}`;
}

const STEP = 15;

/** Время суток в минутах от полуночи. Стрелки вверх и вниз — по 15 минут. */
export function TimeField({ value, onChange, label, autoFocus }: { value: number; onChange: (minutes: number) => void; label: string; autoFocus?: boolean }) {
  const [text, setText] = useState(formatTime(value));
  const [bad, setBad] = useState(false);
  const [shown, setShown] = useState(value);
  if (shown !== value) {
    // Значение поменяли снаружи — поле показывает его.
    setShown(value);
    setText(formatTime(value));
    setBad(false);
  }

  const commit = () => {
    const parsed = parseTime(text);
    if (parsed === null) {
      setBad(true);
      return;
    }
    setBad(false);
    setText(formatTime(parsed));
    if (parsed !== value) onChange(parsed);
  };

  const step = (delta: number) => {
    const base = parseTime(text) ?? value;
    const next = (((Math.round(base / STEP) * STEP + delta) % (24 * 60)) + 24 * 60) % (24 * 60);
    setText(formatTime(next));
    setBad(false);
    onChange(next);
  };

  return (
    <input
      className={bad ? "field time error" : "field time"}
      value={text}
      inputMode="numeric"
      maxLength={5}
      placeholder="18:00"
      aria-label={label}
      autoFocus={autoFocus}
      onChange={(e) => {
        setText(e.target.value);
        const parsed = parseTime(e.target.value);
        // Готовое время применяется сразу — кнопке «Применить» не нужно ждать ухода из поля.
        if (parsed !== null && e.target.value.trim().length >= 4) {
          setBad(false);
          if (parsed !== value) onChange(parsed);
        }
      }}
      onBlur={commit}
      onKeyDown={(e) => {
        if (e.key === "Enter") commit();
        else if (e.key === "ArrowUp") {
          e.preventDefault();
          step(STEP);
        } else if (e.key === "ArrowDown") {
          e.preventDefault();
          step(-STEP);
        }
      }}
    />
  );
}

export function monthTitle(year: number, month: number): string {
  const text = new Intl.DateTimeFormat(locale(), { month: "long", year: "numeric", timeZone: "UTC" }).format(new Date(Date.UTC(year, month, 1)));
  const clean = text.replace(/\s*г\.$/, "");
  return clean.charAt(0).toUpperCase() + clean.slice(1);
}

function weekdayNames(): string[] {
  // 5 января 1970 — понедельник.
  const format = new Intl.DateTimeFormat(locale(), { weekday: "short", timeZone: "UTC" });
  return Array.from({ length: 7 }, (_, i) => format.format(new Date(Date.UTC(1970, 0, 5 + i))).replace(/\.$/, ""));
}

/** День из календаря на месяц; неделя с понедельника. */
export function Calendar({ day, today, onPick }: { day: number; today: number; onPick: (day: number) => void }) {
  const selected = dayAsDate(day);
  const [view, setView] = useState({ year: selected.getUTCFullYear(), month: selected.getUTCMonth() });
  const first = Date.UTC(view.year, view.month, 1) / (24 * 60 * MINUTE);
  const length = new Date(Date.UTC(view.year, view.month + 1, 0)).getUTCDate();
  // 1970-01-01 — четверг: номер дня недели с понедельника.
  const lead = (first + 3) % 7;
  const cells: (number | null)[] = [...Array<null>(lead).fill(null), ...Array.from({ length }, (_, i) => first + i)];
  const shift = (delta: number) =>
    setView((v) => {
      const m = v.month + delta;
      return { year: v.year + Math.floor(m / 12), month: ((m % 12) + 12) % 12 };
    });

  return (
    <div className="calendar">
      <div className="calendar-head">
        <button className="icon-btn" onClick={() => shift(-1)} aria-label={t("month_previous")}>
          ‹
        </button>
        <span className="grow">{monthTitle(view.year, view.month)}</span>
        <button className="icon-btn" onClick={() => shift(1)} aria-label={t("month_next")}>
          ›
        </button>
      </div>
      <div className="calendar-grid">
        {weekdayNames().map((name) => (
          <span key={name} className="weekday">
            {name}
          </span>
        ))}
        {cells.map((d, i) =>
          d === null ? (
            <span key={`e${i}`} />
          ) : (
            <button
              key={d}
              className={["day", d === day ? "on" : "", d === today ? "today" : "", d < today ? "past" : ""].join(" ").trim()}
              onClick={() => onPick(d)}
            >
              {dayAsDate(d).getUTCDate()}
            </button>
          ),
        )}
      </div>
    </div>
  );
}

/** Срок целиком: день в календаре и время полем. Всё — по Москве. */
export function DateTimeFields({ value, now, onChange }: { value: number; now: number; onChange: (ms: number) => void }) {
  const day = dayOf(value);
  const { h, m } = timeOf(value);
  const minutes = h * 60 + m;
  return (
    <>
      <Calendar day={day} today={dayOf(now)} onPick={(d) => onChange(atLocal(d, h, m))} />
      <div className="time-row">
        <span className="muted">{t("pick_time")}</span>
        <TimeField value={minutes} label={t("pick_time")} onChange={(mins) => onChange(atLocal(day, Math.floor(mins / 60), mins % 60))} />
      </div>
    </>
  );
}
