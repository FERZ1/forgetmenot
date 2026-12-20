// Платежи и траты (этап 6) — то же, что умел платёжный бот: что платить в
// ближайшие 30 дней и сколько это, просроченное, «регулярно в месяц ≈», итоги
// месяца по статьям и история трат. Платёж — запись с суммой и сроком, поэтому
// он открывается обычной карточкой, а «Оплачено» — это её «Готово».

import { useEffect, useMemo, useState } from "react";
import { call } from "../../lib/backend";
import * as F from "../../lib/format";
import { locale, t } from "../../lib/i18n";
import * as M from "../../lib/money";
import { atLocal, dayAsDate, dayOf } from "../../lib/time";
import type { Currency, Item, RepeatTime, SpendCategory } from "../../lib/types";
import { CURRENCIES, SPEND_CATEGORIES } from "../../lib/types";
import { useApp } from "../App";
import { Chip, ItemRow, SectionHeader, TopBar } from "../components";
import { PickDateTime } from "./ItemCard";

const SIGN: Record<Currency, string> = { RUB: "₽", USD: "$", EUR: "€" };
const HISTORY = 30;

/** Следующие разы повторяющихся записей до конца месяца — для «осталось оплатить». */
function useMonthRepeats(now: number, key: string): RepeatTime[] {
  const [repeats, setRepeats] = useState<RepeatTime[]>([]);
  useEffect(() => {
    let alive = true;
    const { end } = M.monthOf(now);
    call<RepeatTime[]>("calendar_repeats", { from: now, to: atLocal(end, 0, 0) - 1 })
      .then((r) => alive && setRepeats(r ?? []))
      .catch(() => alive && setRepeats([]));
    return () => {
      alive = false;
    };
  }, [dayOf(now), key]);
  return repeats;
}

/** Подпись строки итогов без «: …» — сумма стоит справа. */
const label = (key: "stats_spent" | "stats_left" | "stats_overdue" | "stats_previous") => t(key, "").replace(/[:\s]+$/, "");

function monthName(now: number): string {
  return new Intl.DateTimeFormat(locale(), { month: "long", year: "numeric", timeZone: "UTC" }).format(dayAsDate(dayOf(now)));
}

function CategoryLines({ rows }: { rows: [SpendCategory, M.Totals][] }) {
  return (
    <>
      {rows.map(([category, totals]) => (
        <div key={category} className="stats-line sub">
          <span>
            {M.CATEGORY_EMOJI[category]} {t(`spend_${category}` as const)}
          </span>
          <span>{M.formatTotals(totals)}</span>
        </div>
      ))}
    </>
  );
}

/** Содержимое раздела — и в панели, и в средней колонке главного окна. */
export function PaymentsBody() {
  const { snap, now, push } = useApp();
  const overview = useMemo(() => M.overview(snap.items, now), [snap.items, now]);
  const repeatKey = snap.items.filter(M.isPayment).map((p) => `${p.id}:${p.deadlineAt}`).join(",");
  const repeats = useMonthRepeats(now, repeatKey);
  const stats = useMemo(() => M.monthStats(snap.items, now, repeats), [snap.items, now, repeats]);
  const history = useMemo(() => M.expenses(snap.items).slice(0, HISTORY), [snap.items]);
  const nothing = overview.overdue.length + overview.soon.length + overview.later.length === 0;

  return (
    <div className="payments">
      <div className="buttons payments-actions">
        <button className="btn primary" onClick={() => push({ name: "edit", payment: true })}>
          {t("payments_new")}
        </button>
        <button className="btn" onClick={() => push({ name: "expense" })}>
          {t("expense_new")}
        </button>
      </div>

      {Object.keys(overview.monthly).length > 0 && <div className="payments-monthly">{t("payments_monthly", M.formatTotals(overview.monthly))}</div>}
      {nothing && <div className="empty small">{t("payments_empty")}</div>}

      {overview.overdue.length > 0 && (
        <>
          <SectionHeader title={t("payments_overdue")} count={overview.overdue.length} />
          {overview.overdue.map((i) => (
            <ItemRow key={i.id} item={i} />
          ))}
          <div className="payments-total overdue">{t("payments_total", M.formatTotals(overview.overdueTotal))}</div>
        </>
      )}
      {overview.soon.length > 0 && (
        <>
          <SectionHeader title={t("payments_soon")} count={overview.soon.length} />
          {overview.soon.map((i) => (
            <ItemRow key={i.id} item={i} />
          ))}
          <div className="payments-total">{t("payments_total", M.formatTotals(overview.soonTotal))}</div>
        </>
      )}
      {overview.later.length > 0 && (
        <>
          <SectionHeader title={t("payments_later")} count={overview.later.length} />
          {overview.later.map((i) => (
            <ItemRow key={i.id} item={i} />
          ))}
        </>
      )}

      <SectionHeader title={t("stats_title", monthName(now))} />
      <div className="stats">
        <div className="stats-line">
          <span>{label("stats_spent")}</span>
          <b>{M.formatTotals(stats.spent)}</b>
        </div>
        <CategoryLines rows={stats.byCategory} />
        <div className="stats-line">
          <span>{label("stats_left")}</span>
          <b>{M.formatTotals(stats.left)}</b>
        </div>
        {Object.keys(overview.overdueTotal).length > 0 && (
          <div className="stats-line overdue">
            <span>{label("stats_overdue")}</span>
            <b>{M.formatTotals(overview.overdueTotal)}</b>
          </div>
        )}
        <div className="stats-line sub">
          <span>{label("stats_previous")}</span>
          <span>{M.formatTotals(stats.previous)}</span>
        </div>
      </div>

      <SectionHeader title={t("expenses_title")} count={history.length || undefined} />
      {history.length === 0 ? (
        <div className="empty small">{t("expenses_empty")}</div>
      ) : (
        history.map((i) => <ItemRow key={i.id} item={i} />)
      )}
    </div>
  );
}

/** Раздел в панели. */
export function PaymentsScreen() {
  return (
    <>
      <TopBar title={t("payments_title")} />
      <div className="content">
        <PaymentsBody />
      </div>
    </>
  );
}

/** «Записать трату»: на что, сколько, статья и когда — как «💸 Трата» в боте. */
export function ExpenseScreen() {
  const { now, back, run, snack } = useApp();
  const [title, setTitle] = useState("");
  const [amountText, setAmountText] = useState("");
  const [currency, setCurrency] = useState<Currency>("RUB");
  const [category, setCategory] = useState<SpendCategory>("other");
  const [day, setDay] = useState(dayOf(now));
  const [picking, setPicking] = useState(false);
  const parsed = M.parseAmount(amountText);
  const today = dayOf(now);
  const canSave = title.trim().length > 0 && parsed !== null;

  const onAmount = (text: string) => {
    setAmountText(text);
    const p = M.parseAmount(text);
    if (p && /[$€]|usd|eur|долл|евро/i.test(text)) setCurrency(p.currency);
  };

  const save = async () => {
    if (!canSave || !parsed) return;
    const spentAt = day === today ? Date.now() : atLocal(day, 12, 0);
    const created = await run<Item>("record_expense", {
      title,
      money: { amount: parsed.amount, currency, category, of: null },
      spentAt,
      categoryIds: [],
    });
    if (created) {
      snack(t("snack_expense"), () => run("delete_forever", { id: created.id }));
      back();
    }
  };

  return (
    <>
      <TopBar title={t("expense_title")}>
        <button className="btn primary" disabled={!canSave} onClick={save}>
          {t("expense_save")}
        </button>
      </TopBar>
      <div
        className="content padded"
        onKeyDown={(e) => {
          if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) save();
        }}
      >
        <label className="field-label" htmlFor="expense-title">
          {t("expense_what")}
        </label>
        <input id="expense-title" className="field" autoFocus maxLength={500} value={title} onChange={(e) => setTitle(e.target.value)} />

        <label className="field-label" htmlFor="expense-amount">
          {t("expense_amount")}
        </label>
        <div className="amount-row">
          <input
            id="expense-amount"
            className="field"
            inputMode="decimal"
            value={amountText}
            placeholder="450"
            onChange={(e) => onAmount(e.target.value)}
          />
          <div className="chips">
            {CURRENCIES.map((c) => (
              <Chip key={c} label={SIGN[c]} on={currency === c} onClick={() => setCurrency(c)} />
            ))}
          </div>
        </div>
        {amountText.trim() !== "" && parsed === null && <div className="hint error">{t("amount_bad")}</div>}

        <div className="label">{t("field_spend_category")}</div>
        <div className="chips">
          {SPEND_CATEGORIES.map((c) => (
            <Chip key={c} label={`${M.CATEGORY_EMOJI[c]} ${t(`spend_${c}` as const)}`} on={category === c} onClick={() => setCategory(c)} />
          ))}
        </div>

        <div className="label">{t("expense_when")}</div>
        <div className="chips">
          <Chip label={t("day_today")} on={day === today} onClick={() => setDay(today)} />
          <Chip label={t("day_yesterday")} on={day === today - 1} onClick={() => setDay(today - 1)} />
          <Chip
            label={day < today - 1 ? F.longDate(day) : t("expense_other_day")}
            on={day < today - 1}
            onClick={() => setPicking(true)}
          />
        </div>
      </div>
      {picking && (
        <PickDateTime
          initial={atLocal(day, 12, 0)}
          onCancel={() => setPicking(false)}
          onPick={(ms) => {
            setPicking(false);
            setDay(Math.min(dayOf(ms), today));
          }}
        />
      )}
    </>
  );
}
