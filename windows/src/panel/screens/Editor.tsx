// Создание и правка. Обязательное поле одно — заголовок; остальное
// предзаполнено: главное — успеть записать, пока не забыл.

import { useEffect, useMemo, useRef, useState } from "react";
import * as D from "../../lib/domain";
import * as F from "../../lib/format";
import { t } from "../../lib/i18n";
import { defaultOnDay } from "../../lib/calendar";
import { dayAsDate, dayOf } from "../../lib/time";
import * as M from "../../lib/money";
import type { AiProviderId, AiRequest, Alert, Currency, Freq, Item, Money, Priority, Repeat, SpendCategory } from "../../lib/types";
import { CURRENCIES, MAX_BODY, PRIORITIES, SPEND_CATEGORIES } from "../../lib/types";
import { knownTags } from "../../lib/search";
import { useApp } from "../App";
import { AiFields, useAiState } from "../ai";
import * as A from "../../lib/ai";
import { Chip, TopBar } from "../components";
import { CategoryPicker, TagInput } from "../content";
import { PickDateTime } from "./ItemCard";

const MAX_TITLE = 500;
const WEEKDAYS = [1, 2, 3, 4, 5];
const SIGN: Record<Currency, string> = { RUB: "₽", USD: "$", EUR: "€" };

/** Сумма (этап 6): поле, валюта и статья. Пустое поле — записи без суммы. */
function MoneyFields({
  text,
  currency,
  category,
  onText,
  onCurrency,
  onCategory,
}: {
  text: string;
  currency: Currency;
  category: SpendCategory;
  onText: (v: string) => void;
  onCurrency: (c: Currency) => void;
  onCategory: (c: SpendCategory) => void;
}) {
  const bad = text.trim() !== "" && M.parseAmount(text) === null;
  return (
    <>
      <label className="field-label" htmlFor="amount">
        {t("field_amount")}
      </label>
      <div className="amount-row">
        <input id="amount" className="field" inputMode="decimal" value={text} placeholder="590" onChange={(e) => onText(e.target.value)} />
        <div className="chips">
          {CURRENCIES.map((c) => (
            <Chip key={c} label={SIGN[c]} on={currency === c} onClick={() => onCurrency(c)} />
          ))}
        </div>
      </div>
      <div className={bad ? "hint error" : "hint"}>{bad ? t("amount_bad") : t("amount_hint")}</div>
      {text.trim() !== "" && !bad && (
        <>
          <div className="label">{t("field_spend_category")}</div>
          <div className="chips">
            {SPEND_CATEGORIES.map((c) => (
              <Chip key={c} label={`${M.CATEGORY_EMOJI[c]} ${t(`spend_${c}` as const)}`} on={category === c} onClick={() => onCategory(c)} />
            ))}
          </div>
        </>
      )}
    </>
  );
}

/** Правило без якоря — то, что выбирают в редакторе; якорь — срок при записи. */
type RuleDraft = Pick<Repeat, "freq" | "every" | "days">;
type RepeatKind = "none" | Freq | "weekdays";

function kindOf(rule: RuleDraft | null): RepeatKind {
  if (rule === null) return "none";
  if (rule.freq === "week" && rule.every === 1 && rule.days.join() === WEEKDAYS.join()) return "weekdays";
  return rule.freq;
}

const sameRule = (a: RuleDraft | null, b: RuleDraft | null) =>
  a === b || (a !== null && b !== null && a.freq === b.freq && a.every === b.every && a.days.join() === b.days.join());

/** День недели срока: 1 — понедельник … 7 — воскресенье. */
const weekdayOf = (ms: number) => ((dayAsDate(dayOf(ms)).getUTCDay() + 6) % 7) + 1;

/** Повтор: вид, дни недели и шаг «раз в N». */
function RepeatPicker({ rule, deadline, onChange }: { rule: RuleDraft | null; deadline: number; onChange: (r: RuleDraft | null) => void }) {
  const kind = kindOf(rule);
  const pick = (k: RepeatKind) => {
    if (k === "none") return onChange(null);
    if (k === "weekdays") return onChange({ freq: "week", every: 1, days: WEEKDAYS });
    onChange({ freq: k, every: 1, days: k === "week" ? [weekdayOf(deadline)] : [] });
  };
  const choices: [RepeatKind, string][] = [
    ["none", t("repeat_none")],
    ["day", t("repeat_daily")],
    ["weekdays", t("repeat_weekdays")],
    ["week", t("repeat_weekly")],
    ["month", t("repeat_monthly")],
    ["year", t("repeat_yearly")],
  ];
  const names = F.weekdayShort();
  return (
    <>
      <div className="chips">
        {choices.map(([k, label]) => (
          <Chip key={k} label={label} on={kind === k} onClick={() => pick(k)} />
        ))}
      </div>
      {rule !== null && rule.freq === "week" && (
        <div className="weekday-toggles" role="group" aria-label={t("field_repeat")}>
          {names.map((name, i) => {
            const day = i + 1;
            const on = rule.days.includes(day);
            return (
              <button
                key={day}
                className={on ? "wd on" : "wd"}
                aria-pressed={on}
                // Хотя бы один день остаётся всегда.
                onClick={() => (!on || rule.days.length > 1) && onChange({ ...rule, days: on ? rule.days.filter((d) => d !== day) : [...rule.days, day].sort() })}
              >
                {name}
              </button>
            );
          })}
        </div>
      )}
      {rule !== null && (
        <div className="repeat-step">
          <button className="icon-btn small" disabled={rule.every <= 1} onClick={() => onChange({ ...rule, every: rule.every - 1 })} title={t("repeat_step_more")} aria-label={t("repeat_step_more")}>
            −
          </button>
          <span className="grow">{F.repeatText({ ...rule, anchor: deadline })}</span>
          <button className="icon-btn small" disabled={rule.every >= 99} onClick={() => onChange({ ...rule, every: rule.every + 1 })} title={t("repeat_step_less")} aria-label={t("repeat_step_less")}>
            +
          </button>
        </div>
      )}
      {rule !== null && rule.freq === "month" && dayAsDate(dayOf(deadline)).getUTCDate() > 28 && <div className="hint">{t("repeat_short_month_hint")}</div>}
      {rule !== null && <div className="hint">{t("repeat_done_hint")}</div>}
    </>
  );
}

export function Editor({
  id,
  title: initialTitle,
  categoryId,
  day,
  payment,
}: {
  id?: string;
  title?: string;
  categoryId?: string;
  day?: number;
  /** Новый платёж (из раздела «Платежи»): завтра в 10:00, напоминания как в боте, тихо. */
  payment?: boolean;
}) {
  const { snap, back, run, afterCreate, setDirty } = useApp();
  const existing = id ? snap.items.find((i) => i.id === id) : undefined;
  const openedAt = useMemo(() => Date.now(), []);
  const newPayment = !existing && Boolean(payment);

  const [title, setTitle] = useState(existing?.title ?? initialTitle ?? "");
  const [body, setBody] = useState(existing?.body ?? "");
  const [deadline, setDeadline] = useState<number | null>(
    existing
      ? existing.deadlineAt
      : newPayment
        ? D.tomorrowMorning(openedAt)
        : day !== undefined
          ? defaultOnDay(day, openedAt, D.defaultWhen(openedAt))
          : D.defaultWhen(openedAt),
  );
  const [rule, setRule] = useState<RuleDraft | null>(
    existing?.repeat ? { freq: existing.repeat.freq, every: existing.repeat.every, days: existing.repeat.days } : null,
  );
  const [priority, setPriority] = useState<Priority>(existing?.priority ?? "normal");
  const [offsets, setOffsets] = useState<number[]>(
    existing && existing.reminders.length > 0 ? existing.reminders : newPayment ? M.PAYMENT_OFFSETS : D.DEFAULT_OFFSETS,
  );
  const [amountText, setAmountText] = useState(existing?.money ? M.amountInput(existing.money.amount) : "");
  const [currency, setCurrency] = useState<Currency>(existing?.money?.currency ?? "RUB");
  const [spendCategory, setSpendCategory] = useState<SpendCategory>(existing?.money?.category ?? "other");
  const [alert, setAlert] = useState<Alert>(existing?.alert ?? (newPayment ? "quiet" : "ring"));
  const amount = M.parseAmount(amountText);
  const amountBad = amountText.trim() !== "" && amount === null;
  const [categoryIds, setCategoryIds] = useState<string[]>(existing?.categoryIds ?? (categoryId ? [categoryId] : []));
  const [tags, setTags] = useState<string[]>(existing?.tags ?? []);
  const [aiPrompt, setAiPrompt] = useState(existing?.ai?.prompt ?? "");
  const [aiProvider, setAiProvider] = useState<AiProviderId | null>(existing?.ai?.provider ?? null);
  const [aiDeep, setAiDeep] = useState(existing?.ai?.mode === "deep");
  const aiState = useAiState();
  const suggestions = useMemo(() => knownTags(snap.items), [snap.items]);
  const [picking, setPicking] = useState(false);
  const [silentHint, setSilentHint] = useState(false);
  const titleRef = useRef<HTMLTextAreaElement>(null);

  // Есть ли несохранённое: главное окно спросит, прежде чем открыть другую запись.
  const signature = JSON.stringify([
    title,
    body,
    deadline,
    priority,
    offsets,
    categoryIds,
    tags,
    rule,
    amountText,
    currency,
    spendCategory,
    alert,
    aiPrompt.trim(),
    aiPrompt.trim() ? aiProvider : null,
    aiPrompt.trim() ? A.modeToSave(aiDeep, aiProvider, aiState, existing?.ai ?? null, aiPrompt) : null,
  ]);
  const initial = useRef(signature);
  const dirty = signature !== initial.current;
  useEffect(() => {
    setDirty?.(dirty);
  }, [dirty, setDirty]);
  useEffect(() => () => setDirty?.(false), [setDirty]);

  useEffect(() => {
    const el = titleRef.current;
    if (el) {
      el.focus();
      el.setSelectionRange(el.value.length, el.value.length);
    }
  }, []);

  useEffect(() => {
    if (deadline === null) return setSilentHint(false);
    run<boolean>("any_silent", { deadlineAt: deadline, reminders: offsets, priority }).then((v) => setSilentHint(Boolean(v)));
  }, [deadline, offsets.join(","), priority, snap.settings.quiet]);

  const evening = D.todayEvening(openedAt);
  const morning = D.tomorrowMorning(openedAt);
  const custom = deadline !== null && deadline !== evening && deadline !== morning;
  const canSave = title.trim().length > 0 && !amountBad;

  /** Сумма впервые появилась у новой записи — это платёж: тихо и напоминания как в боте. */
  const onAmountText = (text: string) => {
    const was = M.parseAmount(amountText) !== null;
    const parsed = M.parseAmount(text);
    setAmountText(text);
    if (parsed && /[$€]|usd|eur|долл|евро/i.test(text)) setCurrency(parsed.currency);
    if (!existing && !was && parsed) {
      if (D.cleanOffsets(offsets).join(",") === D.DEFAULT_OFFSETS.join(",")) setOffsets(M.PAYMENT_OFFSETS);
      setAlert("quiet");
    }
  };

  const moneyToSave = (): Money | null =>
    amount === null ? null : { amount: amount.amount, currency, category: spendCategory, of: existing?.money?.of ?? null };

  /** Правило с якорем: новое правило или новый срок — расписание начинается от срока,
   *  а без правок оно остаётся прежним (с перенесённым разом — тоже). */
  const repeatToSave = (): Repeat | null => {
    if (deadline === null || rule === null) return null;
    const before = existing?.repeat ?? null;
    if (before !== null && sameRule(before, rule) && deadline === existing?.deadlineAt) return before;
    return { ...rule, anchor: deadline };
  };

  /** Запрос к ИИ: пустой текст — запроса нет. id и время даёт ядро: тот же текст и
   *  та же модель — прежний запрос, иначе — новый, и ИИ ответит заново. */
  const aiToSave = (): AiRequest | null => {
    const prompt = aiPrompt.trim();
    if (!prompt) return null;
    return {
      prompt,
      provider: aiProvider,
      id: existing?.ai?.id ?? "",
      at: existing?.ai?.at ?? 0,
      mode: A.modeToSave(aiDeep, aiProvider, aiState, existing?.ai ?? null, prompt),
    };
  };

  const save = async () => {
    if (!canSave) return;
    const reminders = deadline === null ? [] : D.cleanOffsets(offsets);
    const repeat = repeatToSave();
    if (!existing) {
      const created = await run<Item>("create_item", {
        title,
        body,
        deadlineAt: deadline,
        priority,
        reminders,
        content: { categoryIds, tags, checklist: [], attachments: [], repeat, history: [], money: moneyToSave(), alert, ai: aiToSave() },
      });
      if (created) {
        if (afterCreate) afterCreate(created.id);
        else back();
      }
      return;
    }
    const next: Item = {
      ...existing,
      title: title.trim().slice(0, MAX_TITLE),
      body: body.slice(0, MAX_BODY),
      deadlineAt: deadline,
      priority,
      reminders,
      categoryIds,
      tags,
      repeat,
      money: moneyToSave(),
      alert,
      ai: aiToSave(),
      // Новый срок — новый отсчёт: прежний повтор звонка больше не к месту.
      snoozeAt: deadline === existing.deadlineAt ? existing.snoozeAt : null,
      updatedAt: Date.now(),
    };
    // Ошибку покажет run; закрыть редактор можно только после записи.
    const saved = await run<null>("put_item", { item: next });
    if (saved !== undefined) back();
  };

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
      e.preventDefault();
      save();
    }
  };

  if (id && !existing) {
    return (
      <>
        <TopBar title={t("editor_edit")} />
        <div className="empty">{t("item_missing")}</div>
      </>
    );
  }

  return (
    <>
      <TopBar title={newPayment ? t("payments_new") : t(existing ? "editor_edit" : "editor_new")}>
        <button className="btn primary" disabled={!canSave} onClick={save}>
          {t(existing ? "action_save" : "action_create")}
        </button>
      </TopBar>
      <div className="content padded" onKeyDown={onKeyDown}>
        <label className="field-label" htmlFor="title">
          {t("field_title")}
        </label>
        <textarea
          id="title"
          ref={titleRef}
          className="field"
          style={{ minHeight: 0, resize: "none" }}
          rows={2}
          value={title}
          maxLength={MAX_TITLE}
          onChange={(e) => setTitle(e.target.value.replace(/\n/g, " "))}
          onKeyDown={(e) => {
            if (e.key === "Enter" && !e.ctrlKey) e.preventDefault();
          }}
        />

        <div className="label">{t("field_when")}</div>
        <div className="chips">
          {evening !== null && <Chip label={t("when_today_at", F.time(evening))} on={deadline === evening} onClick={() => setDeadline(evening)} />}
          <Chip label={t("when_tomorrow_at", F.time(morning))} on={deadline === morning} onClick={() => setDeadline(morning)} />
          <Chip
            label={custom && deadline !== null ? F.deadline(deadline, openedAt) : t("when_pick")}
            on={custom}
            onClick={() => setPicking(true)}
          />
          <Chip label={t("when_none")} on={deadline === null} onClick={() => setDeadline(null)} />
        </div>

        <MoneyFields
          text={amountText}
          currency={currency}
          category={spendCategory}
          onText={onAmountText}
          onCurrency={setCurrency}
          onCategory={setSpendCategory}
        />

        {deadline !== null ? (
          <>
            <div className="label">{t("field_repeat")}</div>
            <RepeatPicker rule={rule} deadline={deadline} onChange={setRule} />
          </>
        ) : (
          rule !== null && <div className="hint">{t("repeat_needs_deadline")}</div>
        )}

        <div className="label">{t("editor_categories")}</div>
        <CategoryPicker selected={categoryIds} onChange={setCategoryIds} />

        <div className="label">{t("field_priority")}</div>
        <div className="chips">
          {PRIORITIES.map((p) => (
            <Chip key={p} label={F.priority(p)} on={p === priority} onClick={() => setPriority(p)} />
          ))}
        </div>

        {deadline !== null && (
          <>
            <div className="label">{t("field_reminders")}</div>
            <div className="chips">
              {(amount !== null ? M.PAYMENT_CHOICES : D.EDITOR_CHOICES).map((offset) => {
                const on = offsets.includes(offset);
                return (
                  <Chip
                    key={offset}
                    label={F.reminder(offset)}
                    on={on}
                    onClick={() => setOffsets(D.cleanOffsets(on ? offsets.filter((o) => o !== offset) : [...offsets, offset]))}
                  />
                );
              })}
              <Chip
                label={t("reminders_default")}
                on={D.cleanOffsets(offsets).join(",") === (amount !== null ? M.PAYMENT_OFFSETS : D.DEFAULT_OFFSETS).join(",")}
                onClick={() => setOffsets(amount !== null ? M.PAYMENT_OFFSETS : D.DEFAULT_OFFSETS)}
              />
            </div>
            <div className="label">{t("field_alert")}</div>
            <div className="chips">
              <Chip label={t("alert_ring")} on={alert === "ring"} onClick={() => setAlert("ring")} />
              <Chip label={t("alert_quiet")} on={alert === "quiet"} onClick={() => setAlert("quiet")} />
            </div>
            {alert === "quiet" && <div className="hint">{t("alert_quiet_hint")}</div>}
            {silentHint && <div className="hint">{t("hint_quiet_hours", snap.settings.quiet.from, snap.settings.quiet.to)}</div>}
            {offsets.length === 0 && <div className="hint">{t("hint_no_reminders")}</div>}
          </>
        )}

        <div className="label">{t("field_body")}</div>
        <textarea
          className="field"
          rows={6}
          value={body}
          maxLength={MAX_BODY}
          placeholder={t("field_body_hint")}
          onChange={(e) => setBody(e.target.value)}
        />
        <div className="hint">{t("markdown_hint")}</div>

        <AiFields
          prompt={aiPrompt}
          provider={aiProvider}
          deep={aiDeep}
          had={Boolean(existing?.ai)}
          onPrompt={setAiPrompt}
          onProvider={setAiProvider}
          onDeep={setAiDeep}
        />

        <div className="label">{t("tags")}</div>
        <TagInput tags={tags} onChange={setTags} suggestions={suggestions} />
        <div className="hint">{t("keyboard_hint")}</div>
      </div>

      {picking && (
        <PickDateTime
          initial={deadline ?? D.defaultWhen(Date.now())}
          onCancel={() => setPicking(false)}
          onPick={(ms) => {
            setPicking(false);
            setDeadline(ms);
          }}
        />
      )}
    </>
  );
}
