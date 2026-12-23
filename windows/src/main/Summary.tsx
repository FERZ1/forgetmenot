// Сводка справа в главном окне (0.10.0), пока запись не выбрана: сегодняшний
// день, ближайшие сроки, платежи и завтра. Щелчок по строке — карточка записи.

import type { ReactNode } from "react";
import { urgencyOf } from "../lib/domain";
import * as F from "../lib/format";
import { plural, t } from "../lib/i18n";
import { formatMoney, formatTotals } from "../lib/money";
import { summary } from "../lib/summary";
import { dayOf } from "../lib/time";
import type { Item } from "../lib/types";
import { useApp } from "../panel/App";
import { urgencyColor } from "../panel/components";
import { IconPinItem } from "../panel/icons";

function Line({ item, when, right }: { item: Item; when: string; right?: ReactNode }) {
  const { now, push } = useApp();
  const urgency = urgencyOf(item, now);
  return (
    <button className="summary-line" onClick={() => push({ name: "item", id: item.id })}>
      <i className="dot" style={{ background: urgencyColor[urgency] }} />
      <span className={urgency === "overdue" ? "when overdue" : "when"}>{when}</span>
      <span className="what">
        {item.pinned && (
          <span className="pin-mark">
            <IconPinItem filled />
          </span>
        )}
        {item.title}
      </span>
      {right && <span className="right">{right}</span>}
    </button>
  );
}

const capitalized = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);

export function Summary({ onOverdue }: { onOverdue: () => void }) {
  const { snap, now } = useApp();
  const s = summary(snap.items, now);
  const share = s.totalToday > 0 ? s.doneToday / s.totalToday : 0;
  const tomorrowCounts = [
    s.tomorrowTasks > 0 ? plural("summary_tasks", s.tomorrowTasks) : null,
    s.tomorrowPayments > 0 ? plural("summary_payments", s.tomorrowPayments) : null,
  ].filter(Boolean);

  return (
    <div className="summary">
      <div className="summary-date">{capitalized(F.weekdayDate(dayOf(now)))}</div>
      <div className="summary-day">
        <span>{s.totalToday > 0 ? t("summary_done_today", s.doneToday, s.totalToday) : t("summary_nothing_today")}</span>
        {s.totalToday > 0 && (
          <span className={share === 1 ? "summary-bar full" : "summary-bar"} aria-hidden>
            <i style={{ width: `${Math.round(share * 100)}%` }} />
          </span>
        )}
      </div>
      {s.overdue > 0 && (
        <button className="summary-overdue" onClick={onOverdue}>
          {plural("summary_overdue", s.overdue)} →
        </button>
      )}

      <div className="summary-title">{t("section_upcoming")}</div>
      {s.next.length === 0 ? (
        <div className="summary-empty">{t("summary_next_none")}</div>
      ) : (
        s.next.map((i) => <Line key={i.id} item={i} when={F.deadline(i.deadlineAt!, now)} />)
      )}

      <div className="summary-title">
        <span>{t("payments_title")}</span>
        {s.paymentsCount > 0 && <span className="aside">{t("summary_payments_total", formatTotals(s.paymentsTotal))}</span>}
      </div>
      {s.paymentsCount === 0 ? (
        <div className="summary-empty">{t("summary_payments_none")}</div>
      ) : (
        s.payments.map((i) => (
          <Line key={i.id} item={i} when={F.shortDate(dayOf(i.deadlineAt!))} right={formatMoney(i.money!.amount, i.money!.currency)} />
        ))
      )}

      <div className="summary-title">
        <span>{t("day_tomorrow")}</span>
        {tomorrowCounts.length > 0 && <span className="aside">{tomorrowCounts.join(" · ")}</span>}
      </div>
      {s.tomorrow.length === 0 ? (
        <div className="summary-empty">{t("summary_tomorrow_none")}</div>
      ) : (
        s.tomorrow.map((i) => <Line key={i.id} item={i} when={F.time(i.deadlineAt!)} />)
      )}

      <div className="summary-hint">{t("summary_hint")}</div>
    </div>
  );
}
