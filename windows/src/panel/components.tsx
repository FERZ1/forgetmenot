// Общие части экранов панели.

import { useEffect, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { call } from "../lib/backend";
import * as D from "../lib/domain";
import { urgencyOf, type Urgency } from "../lib/domain";
import * as F from "../lib/format";
import { plural, t } from "../lib/i18n";
import { formatMoney } from "../lib/money";
import type { Conflict, DoneResult, Item, Priority, Status, SyncStatus } from "../lib/types";
import * as U from "../lib/update";
import { isOpen } from "../lib/types";
import { dayOf } from "../lib/time";
import { useApp, type Ctx } from "./App";
import { ContentMarks, hasContentMarks } from "./content";
import { IconBack, IconCheck, IconClose, IconLater, IconMoreH, IconPinItem } from "./icons";

export const urgencyColor: Record<Urgency, string> = {
  none: "var(--line)",
  calm: "var(--calm)",
  soon: "var(--soon)",
  pressing: "var(--pressing)",
  burning: "var(--burning)",
  overdue: "var(--overdue)",
};

// ------------------------------------------------------------------ верх экрана

export function TopBar({ title, onBack, children }: { title: string; onBack?: () => void; children?: ReactNode }) {
  const { back, closeTop } = useApp();
  const label = closeTop ? t("close") : t("back");
  return (
    <div className="topbar">
      <button className="icon-btn" onClick={onBack ?? back} title={label} aria-label={label}>
        {closeTop ? <IconClose /> : <IconBack />}
      </button>
      <div className="titles">
        <h2>{title}</h2>
      </div>
      {children}
    </div>
  );
}

// ---------------------------------------------------------------- связь

/**
 * Индикатор связи — всегда на виду. Смысловых состояния три: на связи; нет
 * связи и столько-то правок ждут отправки — это обычный режим, а не ошибка;
 * нужен вход — единственное красное.
 */
export function SyncIndicator({ status, unsent, onClick }: { status: SyncStatus; unsent: number; onClick: () => void }) {
  let text: string;
  let color: string;
  switch (status.state) {
    case "off":
      return null;
    case "running":
      [text, color] = [t("sync_running"), "var(--ink3)"];
      break;
    case "ok":
      [text, color] = [t("sync_ok"), "var(--ok)"];
      break;
    case "offline":
      [text, color] = [unsent > 0 ? t("sync_offline_pending", unsent) : t("sync_offline"), "var(--ink2)"];
      break;
    case "needsLogin":
      [text, color] = [t("sync_login"), "var(--burning)"];
      break;
    case "failed":
      [text, color] = [t("sync_failed"), "var(--pressing)"];
      break;
  }
  return (
    <button className="sync" style={{ color }} onClick={onClick}>
      <span className="dot" />
      {text}
    </button>
  );
}

/** Как состояние связи читается словами — в настройках и на экране сервера. */
export function syncStatusText(status: SyncStatus, now: number): string {
  switch (status.state) {
    case "off":
      return t("sync_not_connected_text");
    case "running":
      return t("sync_running_long");
    case "ok":
      return t("account_last_sync", F.deadline(status.at, now));
    case "offline":
      return t("account_offline");
    case "needsLogin":
      return t("sync_login_long");
    case "failed":
      return t("account_failed", status.message);
  }
}

/** «arseny на forgetmenot.programulsky.com». */
export function serverHost(server: string): string {
  return server.replace(/^https?:\/\//, "").replace(/\/+$/, "");
}

// ---------------------------------------------------------------- списки

export function SectionHeader({ title, count }: { title: string; count?: number }) {
  return (
    <div className="section-header">
      <span>{title}</span>
      {count !== undefined && <span className="count">{count}</span>}
    </div>
  );
}

export function PriorityLabel({ priority }: { priority: Priority }) {
  if (priority === "normal") return null;
  return <span className={`prio-${priority}`}>{F.priority(priority)}</span>;
}

export function StatusLabel({ status }: { status: Status }) {
  return <span className={status === "active" ? "status-active" : ""}>{F.status(status)}</span>;
}

/** «Готово» («Оплачено» у платежа) с «Отменить». Повторяющаяся задача не закрывается,
 *  а переезжает — подтверждение говорит, куда; «Отменить» убирает и записанную трату. */
export async function markDone(id: string, run: Ctx["run"], snack: Ctx["snack"]): Promise<void> {
  const done = await run<DoneResult | null>("mark_done", { id });
  if (!done) return;
  const next = done.next !== null ? F.deadline(done.next, Date.now()) : null;
  const text = done.paid
    ? next !== null
      ? t("snack_paid_repeat", next)
      : t("snack_paid")
    : next !== null
      ? t("snack_done_repeat", next)
      : t("snack_done");
  snack(text, () => run("undo_done", { before: done.before, expense: done.expense }));
}

/** Закрепить наверху списков или открепить (0.10.0) — с «Отменить». */
export async function togglePinned(item: Item, run: Ctx["run"], snack: Ctx["snack"]): Promise<void> {
  const pinned = !item.pinned;
  if ((await run<null>("set_pinned", { id: item.id, pinned })) === undefined) return;
  snack(pinned ? t("snack_pinned") : t("snack_unpinned"), () => run("set_pinned", { id: item.id, pinned: !pinned }));
}

/**
 * «На завтра»: сегодняшнее и просроченное — на завтра в то же время, более
 * позднее — на день позже. Возвращает новый срок.
 */
export async function moveToTomorrow(item: Item, run: Ctx["run"], snack: Ctx["snack"], now: number): Promise<void> {
  if (item.deadlineAt === null) return;
  const next = dayOf(item.deadlineAt) <= dayOf(now) ? D.toTomorrow(item.deadlineAt, now) : null;
  const moved = next !== null ? await run<null>("set_deadline", { id: item.id, deadlineAt: next }).then((r) => (r === undefined ? null : next)) : await run<number | null>("postpone_day", { id: item.id });
  if (moved) snack(t("snack_postponed", F.deadline(moved, Date.now())), () => run("put_item", { item }));
}

/** Прогресс чек-листа в строке: «2 из 3» и полоска. */
export function ChecklistProgress({ item }: { item: Item }) {
  if (item.checklist.length === 0) return null;
  const done = item.checklist.filter((e) => e.done).length;
  const total = item.checklist.length;
  return (
    <span className={done === total ? "check-progress full" : "check-progress"} title={t("checklist_progress", done, total)}>
      <span>{t("checklist_of", done, total)}</span>
      <span className="bar" aria-hidden>
        <i style={{ width: `${Math.round((done / total) * 100)}%` }} />
      </span>
    </span>
  );
}

/**
 * Строка записи (0.10.0): полоса срочности и кружок «выполнить» слева, заголовок
 * и срок справа в первой строке; во второй — приоритет, статус, категории,
 * прогресс чек-листа. При наведении — «на завтра», закрепить и меню.
 */
export function ItemRow({ item, compact }: { item: Item; compact?: boolean }) {
  const { now, push, run, snack, route } = useApp();
  const urgency = urgencyOf(item, now);
  const open = isOpen(item);
  // В главном окне карточка открыта рядом со списком — её строка подсвечена.
  const selected = (route.name === "item" || route.name === "edit" || route.name === "server-edit") && route.id === item.id;
  // Сервер без оплаты — не задача: «Готово» у него нет, его отключают в карточке.
  const doneButton = !(item.server && !item.money);
  const doneLabel = item.money ? t("action_paid") : t("mark_done");
  const tomorrowLabel =
    item.deadlineAt !== null && dayOf(item.deadlineAt) <= dayOf(now) ? t("action_tomorrow") : t("postpone_day_hint");

  const stop = (e: React.SyntheticEvent) => e.stopPropagation();
  const done = (e: React.MouseEvent) => {
    e.stopPropagation();
    markDone(item.id, run, snack);
  };
  const toTrash = async () => {
    const before = await run<Item | null>("trash", { id: item.id });
    if (before) snack(t("in_trash"), () => run("put_item", { item: before }));
  };
  const hasMeta =
    item.money !== null || item.priority !== "normal" || item.status === "active" || hasContentMarks(item) || item.checklist.length > 0;

  return (
    <div
      className={["row", open ? "" : "closed", selected ? "selected" : "", open && item.pinned ? "pinned" : ""].join(" ").replace(/\s+/g, " ").trim()}
      onClick={() => push({ name: "item", id: item.id })}
      role="button"
      aria-current={selected || undefined}
    >
      <div className="stripe" style={{ background: open ? urgencyColor[urgency] : "transparent" }} />
      {open && doneButton ? (
        <button className="row-check" onClick={done} title={doneLabel} aria-label={doneLabel}>
          <IconCheck />
        </button>
      ) : !open && item.status === "done" && item.deletedAt === null ? (
        <span className="row-check checked" aria-hidden>
          <IconCheck />
        </span>
      ) : (
        <span className="row-check-space" />
      )}
      <div className="body">
        <div className="row-head">
          <div className="title">
            {open && item.pinned && (
              <span className="pin-mark" title={t("pinned_mark")} aria-label={t("pinned_mark")}>
                <IconPinItem filled />
              </span>
            )}
            {item.title}
          </div>
          {open && item.deadlineAt !== null && (
            <span className={urgency === "overdue" ? "when overdue" : "when"}>{F.deadline(item.deadlineAt, now)}</span>
          )}
        </div>
        {open && hasMeta && (
          <div className="meta">
            {item.money && <span className="money-mark">{formatMoney(item.money.amount, item.money.currency)}</span>}
            <PriorityLabel priority={item.priority} />
            {item.status === "active" && <StatusLabel status="active" />}
            <ContentMarks item={item} />
          </div>
        )}
        {!open && !compact && (
          <div className="meta">
            <span>
              {item.deletedAt !== null
                ? t("in_trash")
                : item.money && item.status === "done"
                  ? t("card_spent_on", F.deadline(item.completedAt ?? item.updatedAt, now))
                  : t("closed_at", F.deadline(item.completedAt ?? item.updatedAt, now))}
            </span>
            {item.money && <span className="money-mark">{formatMoney(item.money.amount, item.money.currency)}</span>}
            {item.deletedAt === null && !(item.money && item.status === "done") && <StatusLabel status={item.status} />}
          </div>
        )}
      </div>
      {open && (
        <div className="actions" onClick={stop}>
          {item.deadlineAt !== null && (
            <button className="icon-btn" onClick={() => moveToTomorrow(item, run, snack, now)} title={tomorrowLabel} aria-label={tomorrowLabel}>
              <IconLater />
            </button>
          )}
          <button
            className={item.pinned ? "icon-btn on" : "icon-btn"}
            onClick={() => togglePinned(item, run, snack)}
            title={item.pinned ? t("item_unpin") : t("item_pin")}
            aria-label={item.pinned ? t("item_unpin") : t("item_pin")}
            aria-pressed={item.pinned}
          >
            <IconPinItem filled={item.pinned} />
          </button>
          <Menu
            button={(toggle) => (
              <button className="icon-btn" onClick={toggle} title={t("menu")} aria-label={t("menu")}>
                <IconMoreH />
              </button>
            )}
          >
            {(close) => (
              <>
                <button onClick={() => (close(), push({ name: "item", id: item.id }))}>{t("action_open")}</button>
                <button onClick={() => (close(), push(item.server ? { name: "server-edit", id: item.id } : { name: "edit", id: item.id }))}>
                  {t("action_edit")}
                </button>
                {item.deadlineAt !== null && <button onClick={() => (close(), moveToTomorrow(item, run, snack, now))}>{tomorrowLabel}</button>}
                <button onClick={() => (close(), togglePinned(item, run, snack))}>{item.pinned ? t("item_unpin") : t("item_pin")}</button>
                {doneButton && <button onClick={() => (close(), markDone(item.id, run, snack))}>{doneLabel}</button>}
                <hr />
                <button className="danger" onClick={() => (close(), toTrash())}>
                  {t("action_trash")}
                </button>
              </>
            )}
          </Menu>
        </div>
      )}
    </div>
  );
}

export function Section({ title, items, count }: { title: string; items: Item[]; count?: boolean }) {
  if (items.length === 0) return null;
  return (
    <>
      <SectionHeader title={title} count={count === false ? undefined : items.length} />
      {items.map((i) => (
        <ItemRow key={i.id} item={i} />
      ))}
    </>
  );
}

// ---------------------------------------------------------------- мелочи

export function Chip({ label, on, onClick, title }: { label: string; on?: boolean; onClick: () => void; title?: string }) {
  return (
    <button className={on ? "chip on" : "chip"} onClick={onClick} title={title} aria-pressed={on}>
      {label}
    </button>
  );
}

export function Switch({ on, onChange, label }: { on: boolean; onChange: (v: boolean) => void; label: string }) {
  return (
    <button className={on ? "switch on" : "switch"} role="switch" aria-checked={on} aria-label={label} onClick={() => onChange(!on)} />
  );
}

export function Segmented({ options, selected, onSelect }: { options: string[]; selected: number; onSelect: (i: number) => void }) {
  return (
    <div className="segmented" role="tablist">
      {options.map((label, i) => (
        <button key={label} className={i === selected ? "on" : ""} role="tab" aria-selected={i === selected} onClick={() => onSelect(i)}>
          {label}
        </button>
      ))}
    </div>
  );
}

/** Выпадающее меню у кнопки; закрывается щелчком мимо и Esc. */
export function Menu({ button, children }: { button: (toggle: () => void) => ReactNode; children: (close: () => void) => ReactNode }) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const onDown = (e: PointerEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        setOpen(false);
      }
    };
    window.addEventListener("pointerdown", onDown);
    window.addEventListener("keydown", onKey, true);
    return () => {
      window.removeEventListener("pointerdown", onDown);
      window.removeEventListener("keydown", onKey, true);
    };
  }, [open]);
  return (
    <div className="menu-anchor" ref={ref}>
      {button(() => setOpen((o) => !o))}
      {open && <div className="menu">{children(() => setOpen(false))}</div>}
    </div>
  );
}

/** Окно подтверждения. */
export function Confirm({
  title,
  text,
  confirm,
  danger,
  onConfirm,
  onCancel,
  children,
}: {
  title: string;
  text?: string;
  confirm: string;
  danger?: boolean;
  onConfirm: () => void;
  onCancel: () => void;
  children?: ReactNode;
}) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onCancel();
      }
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [onCancel]);
  // Окно — поверх всего окна приложения, а не внутри колонки, где его открыли.
  // Щелчки в нём не уходят к строкам и карточкам под ним.
  return createPortal(
    <div
      className="scrim"
      onPointerDown={(e) => e.target === e.currentTarget && onCancel()}
      onClick={(e) => e.stopPropagation()}
      onKeyDown={(e) => e.stopPropagation()}
    >
      <div className="dialog" role="dialog" aria-modal="true">
        <h3>{title}</h3>
        {text && <p>{text}</p>}
        {children}
        <div className="buttons">
          <button className="btn text" onClick={onCancel}>
            {t("cancel")}
          </button>
          <button className={danger ? "btn text danger" : "btn text"} onClick={onConfirm} autoFocus>
            {confirm}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}

// ---------------------------------------------------------------- конфликты

/** Плашка: сервер не принимает файлы — кончилось место. Правки задач при этом уходят. */
export function StorageBanner() {
  const { snap } = useApp();
  if (snap.storageProblem !== "quota" && snap.storageProblem !== "disk") return null;
  return (
    <div className="banner warn" role="status">
      <span className="dot" />
      <span>{t(snap.storageProblem === "quota" ? "storage_quota" : "storage_disk")}</span>
    </div>
  );
}

/** «Установить»: ошибка придёт снимком состояния — здесь её не ловят второй раз. */
export function installUpdate() {
  call("update_install").catch(() => undefined);
}

/** Плашка «Доступно обновление» (0.9.0): поставить новую версию одной кнопкой. */
export function UpdateBanner() {
  const { snap } = useApp();
  const u = snap.update;
  if (!U.bannerVisible(u)) return null;
  const share = U.fraction(u);
  return (
    <div className="banner info update-banner" role="status">
      <span className="dot" />
      <span className="grow">
        <span>{U.statusText(u)}</span>
        {u.stage === "downloading" && share !== null && (
          <span className="update-bar" aria-hidden="true">
            <span style={{ width: `${Math.round(share * 100)}%` }} />
          </span>
        )}
      </span>
      {u.stage === "available" && (
        <button className="btn small primary" onClick={installUpdate}>
          {t("update_install")}
        </button>
      )}
      {u.stage === "error" && (
        <button className="btn small" onClick={installUpdate}>
          {t("update_retry")}
        </button>
      )}
    </div>
  );
}

/** Плашка над списками: есть записи, у которых нужно выбрать версию. */
export function ConflictsBanner() {
  const { snap, push } = useApp();
  const first = snap.conflicts[0];
  if (!first) return null;
  return (
    <button className="banner warn" onClick={() => push({ name: "item", id: first.id })}>
      <span className="dot" />
      <span>{plural("conflicts_banner", snap.conflicts.length)}</span>
    </button>
  );
}

function versionDetails(item: Item, now: number): string {
  const parts = [item.deadlineAt !== null ? F.deadlineLong(item.deadlineAt, now) : t("when_none"), F.status(item.status)];
  if (item.priority !== "normal") parts.push(F.priority(item.priority));
  return parts.join(" · ");
}

function Version({ who, item, onKeep }: { who: string; item: Item; onKeep: () => void }) {
  const { now } = useApp();
  return (
    <div className="version">
      <div className="who">{who}</div>
      <div className="what">{item.title}</div>
      <div className="details">{versionDetails(item, now)}</div>
      {item.body.trim() && <div className="preview">{item.body}</div>}
      <button className="btn" onClick={onKeep}>
        {t("conflict_keep_this")}
      </button>
    </div>
  );
}

/**
 * Выбор версии, когда запись поменяли и здесь, и на другом устройстве.
 * Версия выбирается целиком: склеивать половинки двух правок одного поля машина не должна.
 */
export function ConflictBlock({ local, conflict, onResolved }: { local: Item; conflict: Conflict; onResolved?: (deleted: boolean) => void }) {
  const { now, run } = useApp();
  const keepMine = async () => {
    await run("keep_mine", { id: local.id });
    onResolved?.(false);
  };
  const takeServer = async () => {
    await run("take_server", { id: local.id });
    onResolved?.(conflict.server === null);
  };
  const server = conflict.server;
  return (
    <div className="conflict">
      <h4>{t(server ? "conflict_title" : "conflict_deleted_title")}</h4>
      <p>{t(server ? "conflict_text" : "conflict_deleted_text")}</p>
      {server ? (
        <>
          <Version who={t("conflict_this_phone", F.deadline(local.updatedAt, now))} item={local} onKeep={keepMine} />
          <Version
            who={t("conflict_other_device", server.updatedBy?.trim() || t("conflict_unknown_device"), F.deadline(server.item.updatedAt, now))}
            item={server.item}
            onKeep={takeServer}
          />
        </>
      ) : (
        <div className="buttons">
          <button className="btn" onClick={keepMine}>
            {t("conflict_restore_mine")}
          </button>
          <button className="btn danger" onClick={takeServer}>
            {t("conflict_accept_delete")}
          </button>
        </div>
      )}
    </div>
  );
}
