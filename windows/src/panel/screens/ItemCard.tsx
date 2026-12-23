// Карточка записи: срок с полосой пройденного времени, текст, напоминания, действия.

import { useEffect, useState } from "react";
import * as D from "../../lib/domain";
import * as F from "../../lib/format";
import { t } from "../../lib/i18n";
import { CATEGORY_EMOJI, formatMoney, paidFor } from "../../lib/money";
import { serversVisible } from "../../lib/servers";
import type { Item } from "../../lib/types";
import { inTrash, isOpen } from "../../lib/types";
import { useApp } from "../App";
import { AiBlock } from "../ai";
import { approxMonthly, priceText, ServerBlock } from "../servers";
import { ConflictBlock, Confirm, markDone, Menu, PriorityLabel, togglePinned, TopBar, urgencyColor } from "../components";
import { IconEdit, IconMore, IconPinItem } from "../icons";
import { AttachmentsBlock, ChecklistBlock, ContentPills, MarkdownView, RepeatBlock } from "../content";
import { DateTimeFields } from "../picker";

function DeadlineBlock({ item, deadline }: { item: Item; deadline: number }) {
  const { now } = useApp();
  const urgency = D.urgencyOf(item, now);
  const share = D.progress(item.createdAt, deadline, now);
  return (
    <div className="block">
      {item.server && <div className="block-title">{t("server_next_payment")}</div>}
      <div className="big">{F.deadlineLong(deadline, now)}</div>
      {isOpen(item) && (
        <>
          <div className="line">
            <span>{F.remainingText(deadline, now)}</span>
            <span>{Math.round(share * 100)} %</span>
          </div>
          <div className="progress">
            <div style={{ width: `${share * 100}%`, background: urgencyColor[urgency] }} />
          </div>
        </>
      )}
    </div>
  );
}

/** Сумма записи: платёж — со статьёй и историей оплат, трата — с днём и платежом, за который. */
function MoneyBlock({ item }: { item: Item }) {
  const { snap, now, push } = useApp();
  const money = item.money;
  if (!money) return null;
  const payment = money.of ? snap.items.find((i) => i.id === money.of) : undefined;
  const paid = item.status !== "done" ? paidFor(snap.items, item.id).slice(0, 6) : [];
  const approx = item.server ? approxMonthly(money, item.repeat) : null;
  return (
    <div className="block money-block">
      <div className="big">{item.server ? priceText(item) : formatMoney(money.amount, money.currency)}</div>
      {approx && <div className="line">{approx}</div>}
      <div className="line">
        <span>
          {CATEGORY_EMOJI[money.category]} {t(`spend_${money.category}` as const)}
        </span>
        {item.status === "done" && <span>{t("card_spent_on", F.deadline(item.completedAt ?? item.updatedAt, now))}</span>}
      </div>
      {payment && (
        <button className="link" onClick={() => push({ name: "item", id: payment.id })}>
          {t("card_payment_of", payment.title)}
        </button>
      )}
      {paid.length > 0 && (
        <>
          <div className="label">{t("card_paid_history")}</div>
          <div className="history">
            {paid.map((e) => (
              <div key={e.id} className="history-row done">
                <span className="mark">✓</span>
                <span className="grow">{F.deadline(e.completedAt ?? e.updatedAt, now)}</span>
                <span className="what">{formatMoney(e.money!.amount, e.money!.currency)}</span>
              </div>
            ))}
          </div>
        </>
      )}
    </div>
  );
}

/** Выбор даты и времени — по Москве, как все сроки. */
export function PickDateTime({ initial, onPick, onCancel }: { initial: number; onPick: (ms: number) => void; onCancel: () => void }) {
  const { now } = useApp();
  const [value, setValue] = useState(initial);
  return (
    <Confirm title={t("pick_date")} confirm={t("apply")} onCancel={onCancel} onConfirm={() => onPick(value)}>
      <DateTimeFields value={value} now={now} onChange={setValue} />
      <div className="hint">{t("time_hint")}</div>
    </Confirm>
  );
}

export function ItemCard({ id }: { id: string }) {
  const { snap, now, push, back, run, snack } = useApp();
  const item = snap.items.find((i) => i.id === id);
  const conflict = snap.conflicts.find((c) => c.id === id);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [picking, setPicking] = useState(false);
  const [silentHint, setSilentHint] = useState(false);

  useEffect(() => {
    if (!item || item.deadlineAt === null || !isOpen(item)) return;
    run<boolean>("any_silent", { deadlineAt: item.deadlineAt, reminders: item.reminders, priority: item.priority }).then((v) =>
      setSilentHint(Boolean(v)),
    );
  }, [item?.deadlineAt, item?.reminders.join(","), item?.priority, snap.settings.quiet]);

  if (!item) {
    return (
      <>
        <TopBar title="" />
        <div className="empty">{t("item_missing")}</div>
      </>
    );
  }

  const status = D.effectiveStatus(item, now);
  const open = isOpen(item);
  const deadline = item.deadlineAt;

  const done = () => markDone(item.id, run, snack);
  const postpone = async (cmd: "postpone_hours" | "postpone_day", hours?: number) => {
    const next = await run<number | null>(cmd, { id: item.id, hours });
    if (next) snack(t("snack_postponed", F.deadline(next, Date.now())), () => run("put_item", { item }));
  };
  const toTrash = async () => {
    const before = await run<Item | null>("trash", { id: item.id });
    back();
    if (before) snack(t("in_trash"), () => run("put_item", { item: before }));
  };

  // Серверы (этап 8): сервер отключают, а не отменяют; платёж можно сделать сервером.
  const server = item.server !== null;
  const canMakeServer = !server && item.money !== null && open && serversVisible(snap.settings.servers, snap.items);
  const disable = async () => {
    if ((await run("set_status", { id: item.id, status: "cancelled" })) !== undefined)
      snack(t("server_disabled"), () => run("put_item", { item }));
  };
  const unmake = async () => {
    if ((await run<null>("put_item", { item: { ...item, server: null, updatedAt: Date.now() } })) !== undefined)
      snack(t("server_unmade"), () => run("put_item", { item }));
  };

  return (
    <>
      <TopBar title="">
        {!inTrash(item) && (
          <>
            {open && (
              <button
                className={item.pinned ? "icon-btn on" : "icon-btn"}
                onClick={() => togglePinned(item, run, snack)}
                title={item.pinned ? t("item_unpin") : t("item_pin")}
                aria-label={item.pinned ? t("item_unpin") : t("item_pin")}
                aria-pressed={item.pinned}
              >
                <IconPinItem filled={item.pinned} />
              </button>
            )}
            <button
              className="icon-btn"
              onClick={() => push({ name: server ? "server-edit" : "edit", id: item.id })}
              title={t("edit")}
              aria-label={t("edit")}
            >
              <IconEdit />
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
                  {open && !server && status === "planned" && (
                    <button onClick={() => (close(), run("set_status", { id: item.id, status: "active" }))}>{t("action_take")}</button>
                  )}
                  {open && !server && (
                    <button onClick={() => (close(), run("set_status", { id: item.id, status: "cancelled" }))}>
                      {t("action_cancel_task")}
                    </button>
                  )}
                  {open && server && <button onClick={() => (close(), disable())}>{t("server_disable")}</button>}
                  {canMakeServer && <button onClick={() => (close(), push({ name: "server-edit", id: item.id }))}>{t("server_make")}</button>}
                  {server && <button onClick={() => (close(), unmake())}>{t("server_unmake")}</button>}
                  <button onClick={() => (close(), toTrash())}>{t("action_trash")}</button>
                </>
              )}
            </Menu>
          </>
        )}
      </TopBar>
      <div className="content padded">
        {conflict && <ConflictBlock local={item} conflict={conflict} onResolved={(deleted) => deleted && back()} />}
        <div className="card-title">{item.title}</div>
        <div className="card-labels">
          <PriorityLabel priority={item.priority} />
          {inTrash(item) ? (
            <span>{t("in_trash")}</span>
          ) : (
            status !== "planned" && <span className={status === "active" ? "status-active" : ""}>{F.status(status)}</span>
          )}
        </div>

        <ServerBlock item={item} />
        <MoneyBlock item={item} />
        {deadline !== null && <DeadlineBlock item={item} deadline={deadline} />}
        <RepeatBlock item={item} />

        {item.body.trim() && <MarkdownView text={item.body} />}

        <ChecklistBlock item={item} />
        <ContentPills item={item} />
        <AttachmentsBlock item={item} />
        <AiBlock item={item} />

        {deadline !== null && item.reminders.length > 0 && (
          <>
            <div className="label">{t("field_reminders")}</div>
            <div className="chips">
              {item.reminders.map((offset) => (
                <span key={offset} className="pill">
                  {F.reminder(offset)}
                </span>
              ))}
              {item.alert === "quiet" && <span className="pill">{t("alert_quiet")}</span>}
            </div>
            {open && silentHint && (
              <div className="hint">{t("hint_quiet_hours", snap.settings.quiet.from, snap.settings.quiet.to)}</div>
            )}
          </>
        )}

        {open && item.snoozeAt !== null && item.snoozeAt > now && (
          <div className="hint" style={{ color: "var(--accent)" }}>
            {t("snoozed_until", F.time(item.snoozeAt))}
          </div>
        )}

        <div className="spacer" />
        <div className="spacer" />
        {inTrash(item) ? (
          <div className="buttons">
            <button className="btn primary" onClick={() => run("restore", { id: item.id })}>
              {t("action_restore")}
            </button>
            <button className="btn text danger" onClick={() => setConfirmDelete(true)}>
              {t("action_delete_forever")}
            </button>
          </div>
        ) : open && server && !item.money ? null : open ? (
          <div className="buttons">
            <button className="btn ok grow" onClick={done}>
              {item.money ? t("action_paid") : t("action_done_card")}
            </button>
            {deadline !== null && (
              <Menu
                button={(toggle) => (
                  <button className="btn" onClick={toggle}>
                    {t("action_postpone")}
                  </button>
                )}
              >
                {(close) => (
                  <>
                    <button onClick={() => (close(), postpone("postpone_hours", 1))}>{t("postpone_hour")}</button>
                    <button onClick={() => (close(), postpone("postpone_hours", 3))}>{t("postpone_3_hours")}</button>
                    <button onClick={() => (close(), postpone("postpone_day"))}>{t("postpone_day")}</button>
                    <button onClick={() => (close(), setPicking(true))}>{t("postpone_pick")}</button>
                  </>
                )}
              </Menu>
            )}
          </div>
        ) : (
          <button className="btn" onClick={() => run("set_status", { id: item.id, status: "planned" })}>
            {server ? t("server_enable") : t("action_reopen")}
          </button>
        )}
      </div>

      {confirmDelete && (
        <Confirm
          title={t("delete_forever_title")}
          text={t("delete_forever_text")}
          confirm={t("action_delete_forever")}
          danger
          onCancel={() => setConfirmDelete(false)}
          onConfirm={() => {
            setConfirmDelete(false);
            run("delete_forever", { id: item.id });
            back();
          }}
        />
      )}
      {picking && deadline !== null && (
        <PickDateTime
          initial={deadline}
          onCancel={() => setPicking(false)}
          onPick={(ms) => {
            setPicking(false);
            run("set_deadline", { id: item.id, deadlineAt: ms });
          }}
        />
      )}
    </>
  );
}
