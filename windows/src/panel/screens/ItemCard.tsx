// Карточка записи: срок с полосой пройденного времени, текст, напоминания, действия.

import { useEffect, useState } from "react";
import * as D from "../../lib/domain";
import * as F from "../../lib/format";
import { t } from "../../lib/i18n";
import type { Item } from "../../lib/types";
import { inTrash, isOpen } from "../../lib/types";
import { useApp } from "../App";
import { ConflictBlock, Confirm, Menu, PriorityLabel, TopBar, urgencyColor } from "../components";
import { IconEdit, IconMore } from "../icons";
import { AttachmentsBlock, ChecklistBlock, ContentPills, MarkdownView } from "../content";
import { DateTimeFields } from "../picker";

function DeadlineBlock({ item, deadline }: { item: Item; deadline: number }) {
  const { now } = useApp();
  const urgency = D.urgencyOf(item, now);
  const share = D.progress(item.createdAt, deadline, now);
  return (
    <div className="block">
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

  const done = async () => {
    const before = await run<Item | null>("mark_done", { id: item.id });
    if (before) snack(t("snack_done"), () => run("put_item", { item: before }));
  };
  const postpone = async (cmd: "postpone_hours" | "postpone_day", hours?: number) => {
    const next = await run<number | null>(cmd, { id: item.id, hours });
    if (next) snack(t("snack_postponed", F.deadline(next, Date.now())), () => run("put_item", { item }));
  };
  const toTrash = async () => {
    const before = await run<Item | null>("trash", { id: item.id });
    back();
    if (before) snack(t("in_trash"), () => run("put_item", { item: before }));
  };

  return (
    <>
      <TopBar title="">
        {!inTrash(item) && (
          <>
            <button className="icon-btn" onClick={() => push({ name: "edit", id: item.id })} title={t("edit")} aria-label={t("edit")}>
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
                  {open && status === "planned" && (
                    <button onClick={() => (close(), run("set_status", { id: item.id, status: "active" }))}>{t("action_take")}</button>
                  )}
                  {open && (
                    <button onClick={() => (close(), run("set_status", { id: item.id, status: "cancelled" }))}>
                      {t("action_cancel_task")}
                    </button>
                  )}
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

        {deadline !== null && <DeadlineBlock item={item} deadline={deadline} />}

        {item.body.trim() && <MarkdownView text={item.body} />}

        <ChecklistBlock item={item} />
        <ContentPills item={item} />
        <AttachmentsBlock item={item} />

        {deadline !== null && item.reminders.length > 0 && (
          <>
            <div className="label">{t("field_reminders")}</div>
            <div className="chips">
              {item.reminders.map((offset) => (
                <span key={offset} className="pill">
                  {F.reminder(offset)}
                </span>
              ))}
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
        ) : open ? (
          <div className="buttons">
            <button className="btn ok grow" onClick={done}>
              {t("action_done_card")}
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
            {t("action_reopen")}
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
