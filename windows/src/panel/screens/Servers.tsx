// Раздел «Серверы» (этап 8): группы как на карте в Obsidian — назначение →
// хостинг → серверы, у каждой группы сумма в месяц; можно разложить и по
// хостингу, и по стране. Сервер — запись-платёж с карточкой: напоминания,
// «Оплачено» и траты — те же, что у платежей. Раздел скрыт, пока его не
// включат в настройках или пока в учётной записи нет серверов.

import { useEffect, useMemo, useRef, useState } from "react";
import * as D from "../../lib/domain";
import * as F from "../../lib/format";
import { plural, t } from "../../lib/i18n";
import * as M from "../../lib/money";
import * as S from "../../lib/servers";
import type { Alert, Currency, Item, Repeat, ServerInfo } from "../../lib/types";
import { CURRENCIES, MAX_BODY, MAX_SERVER_LINE, MAX_SERVER_LINK, MAX_SERVER_NAME, isOpen } from "../../lib/types";
import { useApp } from "../App";
import { Chip, Segmented, TopBar, urgencyColor } from "../components";
import { IconCopy, IconExternal } from "../icons";
import { approxMonthly, copyIp, emptyTitle, openPanel, priceText } from "../servers";
import { PickDateTime } from "./ItemCard";

const MAX_TITLE = 500;
const SIGN: Record<Currency, string> = { RUB: "₽", USD: "$", EUR: "€" };

/** Как разложены серверы — помнится, пока открыто окно. */
let lastGrouping: S.ServerGrouping = "group";

function ServerRow({ item, by }: { item: Item; by: S.ServerGrouping }) {
  const { now, push, route, snack } = useApp();
  const s = item.server!;
  const open = isOpen(item);
  const urgency = D.urgencyOf(item, now);
  const selected = (route.name === "item" || route.name === "server-edit") && route.id === item.id;
  const meta = [s[S.ROW_FIELD[by]], s.ip, s.specs].map((v) => v.trim()).filter(Boolean);
  const due = open && item.money !== null && item.deadlineAt !== null;

  return (
    <div
      className={["row", "server-row", open ? "" : "closed", selected ? "selected" : ""].join(" ")}
      onClick={() => push({ name: "item", id: item.id })}
      role="button"
      aria-current={selected || undefined}
    >
      <div className="stripe" style={{ background: due ? urgencyColor[urgency] : "transparent" }} />
      <div className="body">
        <div className="server-row-top">
          <span className="title">{item.title}</span>
          <span className={item.money ? "price" : "price none"}>{priceText(item)}</span>
        </div>
        {meta.length > 0 && <div className="meta server-meta">{meta.join(" · ")}</div>}
        {due && (
          <div className="meta">
            <span className={urgency === "overdue" ? "overdue" : ""}>{`${t("server_next_payment")}: ${F.deadline(item.deadlineAt!, now)}`}</span>
          </div>
        )}
        {!open && (
          <div className="meta">
            <span>{t("server_off")}</span>
          </div>
        )}
      </div>
      <div className="actions">
        {s.ip.trim() !== "" && (
          <button
            className="icon-btn"
            onClick={(e) => (e.stopPropagation(), copyIp(s.ip, snack))}
            title={t("server_copy_ip")}
            aria-label={t("server_copy_ip")}
          >
            <IconCopy />
          </button>
        )}
        {S.validLink(s.panel) && (
          <button
            className="icon-btn"
            onClick={(e) => (e.stopPropagation(), openPanel(s.panel, snack))}
            title={t("server_open_panel")}
            aria-label={t("server_open_panel")}
          >
            <IconExternal />
          </button>
        )}
      </div>
    </div>
  );
}

/** Содержимое раздела — и в панели, и в средней колонке главного окна. */
export function ServersBody() {
  const { snap, push } = useApp();
  const [by, setBy] = useState<S.ServerGrouping>(lastGrouping);
  const view = useMemo(() => S.serversView(snap.items, by), [snap.items, by]);
  const [first, second] = S.LEVELS[by];
  const pick = (i: number) => {
    lastGrouping = S.GROUPINGS[i];
    setBy(S.GROUPINGS[i]);
  };

  return (
    <div className="servers">
      <div className="buttons servers-actions">
        <button className="btn primary" onClick={() => push({ name: "server-edit" })}>
          {t("servers_new")}
        </button>
      </div>

      {view.count + view.inactive.length === 0 ? (
        <div className="empty small">{t("servers_empty")}</div>
      ) : (
        <>
          <div className="servers-summary">
            <span>{plural("servers_count", view.count)}</span>
            {S.hasTotals(view.monthly) && <b>{t("servers_month_total", M.formatTotals(view.monthly))}</b>}
          </div>
          <Segmented options={S.GROUPINGS.map((g) => t(`servers_by_${g}` as const))} selected={S.GROUPINGS.indexOf(by)} onSelect={pick} />

          {view.groups.map((g) => (
            <section key={g.key} className="server-group">
              <div className="server-group-head">
                <span className="name">{g.title || emptyTitle(first)}</span>
                <span className="count">{g.servers.length}</span>
                <span className="grow" />
                {S.hasTotals(g.monthly) && <span className="sum">{t("servers_month_total", M.formatTotals(g.monthly))}</span>}
              </div>
              {g.subgroups.map((sub) => (
                <div key={sub.key} className="server-subgroup">
                  <div className="server-subgroup-head">
                    <span className="name">{sub.title || emptyTitle(second)}</span>
                    <span className="grow" />
                    {g.subgroups.length > 1 && S.hasTotals(sub.monthly) && (
                      <span className="sum">{t("servers_month_total", M.formatTotals(sub.monthly))}</span>
                    )}
                  </div>
                  {sub.servers.map((s) => (
                    <ServerRow key={s.id} item={s} by={by} />
                  ))}
                </div>
              ))}
            </section>
          ))}

          {view.inactive.length > 0 && (
            <section className="server-group inactive">
              <div className="server-group-head">
                <span className="name">{t("servers_inactive")}</span>
                <span className="count">{view.inactive.length}</span>
              </div>
              {view.inactive.map((s) => (
                <ServerRow key={s.id} item={s} by={by} />
              ))}
            </section>
          )}
        </>
      )}
    </div>
  );
}

/** Раздел в панели. */
export function ServersScreen() {
  return (
    <>
      <TopBar title={t("servers_title")} />
      <div className="content">
        <ServersBody />
      </div>
    </>
  );
}

/** Поле сведений о сервере с подсказками из уже вписанного у других серверов. */
function InfoField({
  field,
  label,
  placeholder,
  value,
  max,
  known,
  onChange,
}: {
  field: keyof ServerInfo;
  label: string;
  placeholder: string;
  value: string;
  max: number;
  known?: string[];
  onChange: (v: string) => void;
}) {
  const id = `server-${field}`;
  return (
    <>
      <label className="field-label" htmlFor={id}>
        {label}
      </label>
      <input
        id={id}
        className="field"
        value={value}
        maxLength={max}
        placeholder={placeholder}
        list={known && known.length > 0 ? `${id}-known` : undefined}
        spellCheck={false}
        autoComplete="off"
        onChange={(e) => onChange(e.target.value)}
      />
      {known && known.length > 0 && (
        <datalist id={`${id}-known`}>
          {known.map((v) => (
            <option key={v} value={v} />
          ))}
        </datalist>
      )}
    </>
  );
}

const sameRule = (a: Pick<Repeat, "freq" | "every" | "days">, b: Pick<Repeat, "freq" | "every" | "days">) =>
  a.freq === b.freq && a.every === b.every && a.days.join() === b.days.join();

/**
 * Редактор сервера: что это, где и почём. Новый сервер или платёж, который
 * делают сервером (тогда его сумма, срок и напоминания уже заполнены).
 * Пустая стоимость — сервер без оплаты: без срока и напоминаний.
 */
/** Подсказки в пустых полях характеристик — как у типичного VPS. */
const SPEC_PLACEHOLDER: Record<"cpu" | "ram" | "ssd", string> = { cpu: "2", ram: "4", ssd: "60" };

export function ServerEditor({ id }: { id?: string }) {
  const { snap, back, run, afterCreate, setDirty } = useApp();
  const existing = id ? snap.items.find((i) => i.id === id) : undefined;
  const openedAt = useMemo(() => Date.now(), []);

  const [title, setTitle] = useState(existing?.title ?? "");
  const [info, setInfo] = useState<ServerInfo>(existing?.server ?? S.EMPTY_SERVER);
  // Характеристики — полями (0.10.1); в записи — прежней одной строкой.
  const initialSpecs = useMemo(() => S.splitSpecs(existing?.server?.specs ?? ""), []);
  const [specs, setSpecs] = useState<S.Specs>(initialSpecs);
  // «Другое» — только если до 0.10.1 записано так, что по полям не разобрать.
  const showRest = initialSpecs.rest !== "";
  const [amountText, setAmountText] = useState(existing?.money ? M.amountInput(existing.money.amount) : "");
  const [currency, setCurrency] = useState<Currency>(existing?.money?.currency ?? "RUB");
  const [period, setPeriod] = useState<S.Period | "custom" | null>(existing ? S.periodOf(existing.repeat) : "month");
  const [deadline, setDeadline] = useState<number>(existing?.deadlineAt ?? D.tomorrowMorning(openedAt));
  const [offsets, setOffsets] = useState<number[]>(existing && existing.reminders.length > 0 ? existing.reminders : M.PAYMENT_OFFSETS);
  const [alert, setAlert] = useState<Alert>(existing?.alert ?? "quiet");
  const [body, setBody] = useState(existing?.body ?? "");
  const [picking, setPicking] = useState(false);
  const titleRef = useRef<HTMLInputElement>(null);

  const amount = M.parseAmount(amountText);
  const amountBad = amountText.trim() !== "" && amount === null;
  const panelBad = info.panel.trim() !== "" && !S.validLink(info.panel);
  const canSave = title.trim().length > 0 && !amountBad && !panelBad;
  const known = useMemo(
    () => ({ group: S.knownValues(snap.items, "group"), hosting: S.knownValues(snap.items, "hosting"), location: S.knownValues(snap.items, "location") }),
    [snap.items],
  );

  // Несохранённое: главное окно спросит, прежде чем открыть другое.
  const signature = JSON.stringify([title, info, specs, amountText, currency, period, deadline, offsets, alert, body]);
  const initial = useRef(signature);
  const dirty = signature !== initial.current;
  useEffect(() => {
    setDirty?.(dirty);
  }, [dirty, setDirty]);
  useEffect(() => () => setDirty?.(false), [setDirty]);

  useEffect(() => {
    titleRef.current?.focus();
  }, []);

  const set = (field: keyof ServerInfo) => (value: string) => setInfo((s) => ({ ...s, [field]: value }));

  /** Сумма появилась у сервера без оплаты — помесячно, со следующего утра, как новый платёж. */
  const onAmountText = (text: string) => {
    const had = M.parseAmount(amountText) !== null;
    const parsed = M.parseAmount(text);
    setAmountText(text);
    if (parsed && /[$€]|usd|eur|долл|евро/i.test(text)) setCurrency(parsed.currency);
    if (!had && parsed && !existing?.money) {
      if (period === null && !existing?.repeat) setPeriod("month");
      if (existing && existing.deadlineAt === null) setDeadline(D.tomorrowMorning(Date.now()));
    }
  };

  /** Правило с якорем: новый период или новый срок — расписание от срока, иначе прежнее. */
  const repeatToSave = (): Repeat | null => {
    const before = existing?.repeat ?? null;
    if (period === null) return null;
    if (period === "custom") return before && deadline !== existing?.deadlineAt ? { ...before, anchor: deadline } : before;
    const rule = S.ruleOf(period);
    if (before && sameRule(before, rule) && deadline === existing?.deadlineAt) return before;
    return { ...rule, anchor: deadline };
  };

  const save = async () => {
    if (!canSave) return;
    const money =
      amount === null
        ? null
        : { amount: amount.amount, currency, category: existing?.money?.category ?? "server", of: existing?.money?.of ?? null };
    const deadlineAt = money ? deadline : null;
    const repeat = money ? repeatToSave() : null;
    const reminders = money ? D.cleanOffsets(offsets) : [];
    // Поля не трогали — строка остаётся как была записана («1/1/30» не переписывается).
    const sameSpecs = JSON.stringify(specs) === JSON.stringify(initialSpecs);
    const server: ServerInfo = { ...info, specs: sameSpecs ? info.specs : S.joinSpecs(specs), panel: info.panel.trim() };
    if (!existing) {
      const created = await run<Item>("create_item", {
        title,
        body,
        deadlineAt,
        priority: "normal",
        reminders,
        content: { categoryIds: [], tags: [], checklist: [], attachments: [], repeat, history: [], money, alert, ai: null, server },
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
      deadlineAt,
      reminders,
      repeat,
      money,
      alert,
      server,
      // Новый срок — новый отсчёт: прежний повтор звонка больше не к месту.
      snoozeAt: deadlineAt === existing.deadlineAt ? existing.snoozeAt : null,
      updatedAt: Date.now(),
    };
    const saved = await run<null>("put_item", { item: next });
    if (saved !== undefined) back();
  };

  if (id && !existing) {
    return (
      <>
        <TopBar title={t("server_title")} />
        <div className="empty">{t("item_missing")}</div>
      </>
    );
  }

  // Платёж с другим повтором (раз в 2 месяца) — его повтор остаётся одним из вариантов.
  const custom = existing?.repeat && S.periodOf(existing.repeat) === "custom" ? F.repeatText({ ...existing.repeat, anchor: deadline }) : null;
  const morning = D.tomorrowMorning(openedAt);
  const approx = amount !== null ? approxMonthly({ amount: amount.amount, currency, category: "server", of: null }, repeatToSave()) : null;

  return (
    <>
      <TopBar title={existing?.server ? t("server_title") : existing ? t("server_make") : t("servers_new")}>
        <button className="btn primary" disabled={!canSave} onClick={save}>
          {t(existing ? "action_save" : "action_create")}
        </button>
      </TopBar>
      <div
        className="content padded server-editor"
        onKeyDown={(e) => {
          if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
            e.preventDefault();
            save();
          }
        }}
      >
        <label className="field-label" htmlFor="server-title">
          {t("server_name")}
        </label>
        <input
          id="server-title"
          ref={titleRef}
          className="field"
          value={title}
          maxLength={MAX_TITLE}
          placeholder="NL-1 Remnawave"
          onChange={(e) => setTitle(e.target.value)}
        />
        <div className="hint">{t("server_name_hint")}</div>

        <div className="server-fields">
          <div>
            <InfoField
              field="group"
              label={t("server_group")}
              placeholder={t("server_group_placeholder")}
              value={info.group}
              max={MAX_SERVER_NAME}
              known={known.group}
              onChange={set("group")}
            />
          </div>
          <div>
            <InfoField
              field="hosting"
              label={t("server_hosting")}
              placeholder={t("server_hosting_placeholder")}
              value={info.hosting}
              max={MAX_SERVER_NAME}
              known={known.hosting}
              onChange={set("hosting")}
            />
          </div>
          <div>
            <InfoField
              field="location"
              label={t("server_location")}
              placeholder={t("server_location_placeholder")}
              value={info.location}
              max={MAX_SERVER_NAME}
              known={known.location}
              onChange={set("location")}
            />
          </div>
          <div>
            <InfoField
              field="ip"
              label={t("server_ip")}
              placeholder={t("server_ip_placeholder")}
              value={info.ip}
              max={MAX_SERVER_LINE}
              onChange={set("ip")}
            />
          </div>
        </div>
        <div className="server-specs" role="group" aria-label={t("server_specs")}>
          {S.SPEC_SLOTS.map((slot) => (
            <div key={slot}>
              <label className="field-label" htmlFor={`server-spec-${slot}`}>
                {t(`server_${slot}` as const)}
              </label>
              <input
                id={`server-spec-${slot}`}
                className="field"
                value={specs[slot]}
                maxLength={S.MAX_SPEC[slot]}
                placeholder={slot === "gpu" ? t("server_gpu_placeholder") : SPEC_PLACEHOLDER[slot]}
                spellCheck={false}
                autoComplete="off"
                // «/» — разделитель частей строки, в самом значении его не бывает.
                onChange={(e) => setSpecs((x) => ({ ...x, [slot]: e.target.value.replace(/\//g, " ") }))}
              />
            </div>
          ))}
        </div>
        {showRest && (
          <>
            <label className="field-label" htmlFor="server-spec-rest">
              {t("server_specs_other")}
            </label>
            <input
              id="server-spec-rest"
              className="field"
              value={specs.rest}
              maxLength={Math.max(S.MAX_SPEC.rest, initialSpecs.rest.length)}
              spellCheck={false}
              autoComplete="off"
              onChange={(e) => setSpecs((x) => ({ ...x, rest: e.target.value }))}
            />
          </>
        )}
        <div className="hint">{t("server_specs_hint")}</div>
        <InfoField field="panel" label={t("server_panel")} placeholder="https://" value={info.panel} max={MAX_SERVER_LINK} onChange={set("panel")} />
        {panelBad && <div className="hint error">{t("server_panel_bad")}</div>}
        <div className="hint">{t("server_secrets_hint")}</div>

        <div className="label server-payment-title">{t("server_payment")}</div>
        <label className="field-label" htmlFor="server-amount">
          {t("server_cost")}
        </label>
        <div className="amount-row">
          <input
            id="server-amount"
            className="field"
            inputMode="decimal"
            value={amountText}
            placeholder="900"
            onChange={(e) => onAmountText(e.target.value)}
          />
          <div className="chips">
            {CURRENCIES.map((c) => (
              <Chip key={c} label={SIGN[c]} on={currency === c} onClick={() => setCurrency(c)} />
            ))}
          </div>
        </div>
        <div className={amountBad ? "hint error" : "hint"}>{amountBad ? t("amount_bad") : t("server_cost_hint")}</div>

        {amount !== null && (
          <>
            <div className="label">{t("server_period")}</div>
            <div className="chips">
              {S.PERIODS.map((p) => (
                <Chip key={p} label={t(`period_${p}` as const)} on={period === p} onClick={() => setPeriod(p)} />
              ))}
              {custom && <Chip label={custom} on={period === "custom"} onClick={() => setPeriod("custom")} />}
            </div>
            {period === null ? (
              <div className="hint">{t("server_period_none")}</div>
            ) : (
              approx && <div className="hint">{approx}</div>
            )}

            <div className="label">{t("server_next_payment")}</div>
            <div className="chips">
              <Chip label={t("when_tomorrow_at", F.time(morning))} on={deadline === morning} onClick={() => setDeadline(morning)} />
              <Chip
                label={deadline !== morning ? F.deadline(deadline, openedAt) : t("when_pick")}
                on={deadline !== morning}
                onClick={() => setPicking(true)}
              />
            </div>

            <div className="label">{t("field_reminders")}</div>
            <div className="chips">
              {M.PAYMENT_CHOICES.map((offset) => {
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
            </div>
            {offsets.length === 0 && <div className="hint">{t("hint_no_reminders")}</div>}
            <div className="label">{t("field_alert")}</div>
            <div className="chips">
              <Chip label={t("alert_ring")} on={alert === "ring"} onClick={() => setAlert("ring")} />
              <Chip label={t("alert_quiet")} on={alert === "quiet"} onClick={() => setAlert("quiet")} />
            </div>
            {alert === "quiet" && <div className="hint">{t("alert_quiet_hint")}</div>}
          </>
        )}

        <div className="label">{t("server_notes")}</div>
        <textarea
          className="field"
          rows={4}
          value={body}
          maxLength={MAX_BODY}
          placeholder={t("server_notes_placeholder")}
          onChange={(e) => setBody(e.target.value)}
        />
        <div className="hint">{t("markdown_hint")}</div>
        <div className="hint">{t("keyboard_hint")}</div>
      </div>

      {picking && (
        <PickDateTime
          initial={deadline}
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
