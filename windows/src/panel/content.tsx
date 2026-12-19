// Содержимое записи этапа 4: категории и теги, чек-лист, вложения, разметка текста.

import { Fragment, useEffect, useRef, useState, type ReactNode } from "react";
import { call, errorText, on } from "../lib/backend";
import { dropIndex, startDrag } from "../lib/drag";
import * as F from "../lib/format";
import { parseBlocks, type Inline } from "../lib/markdown";
import { plural, t } from "../lib/i18n";
import { CATEGORY_COLORS, type Attachment, type Category, type ChecklistEntry, type Item } from "../lib/types";
import { useApp } from "./App";
import { Confirm } from "./components";
import { IconClose, IconGrip, IconRepeat } from "./icons";

// ---------------------------------------------------------------- категории

export function categoriesOf(item: Item, all: Category[]): Category[] {
  const byId = new Map(all.map((c) => [c.id, c]));
  return item.categoryIds.map((id) => byId.get(id)).filter((c): c is Category => c !== undefined);
}

/** Категории в строке списка: цветная точка и имя; больше двух — «+N». */
export function CategoryMarks({ item }: { item: Item }) {
  const { snap } = useApp();
  const cats = categoriesOf(item, snap.categories);
  if (cats.length === 0) return null;
  return (
    <>
      {cats.slice(0, 2).map((c) => (
        <span key={c.id} className="cat">
          <i style={{ background: c.color }} />
          {c.name}
        </span>
      ))}
      {cats.length > 2 && <span className="cat more">+{cats.length - 2}</span>}
    </>
  );
}

/** Метки строки: категории, теги, «чек-лист 1/3», вложения. */
export function ContentMarks({ item }: { item: Item }) {
  const done = item.checklist.filter((e) => e.done).length;
  return (
    <>
      <CategoryMarks item={item} />
      {item.tags.slice(0, 2).map((tag) => (
        <span key={tag} className="tag">
          {tag}
        </span>
      ))}
      {item.checklist.length > 0 && <span className="subhint">{t("checklist_progress", done, item.checklist.length)}</span>}
      {item.attachments.length > 0 && <span className="subhint">📎 {item.attachments.length}</span>}
      {item.repeat !== null && item.deadlineAt !== null && (
        <span className="repeat-mark" title={F.repeatText(item.repeat)}>
          <IconRepeat />
        </span>
      )}
    </>
  );
}

export function hasContentMarks(item: Item): boolean {
  return (
    item.categoryIds.length > 0 ||
    item.tags.length > 0 ||
    item.checklist.length > 0 ||
    item.attachments.length > 0 ||
    (item.repeat !== null && item.deadlineAt !== null)
  );
}

/** Повтор и история в карточке: как повторяется и что было с прошлыми разами. */
export function RepeatBlock({ item }: { item: Item }) {
  const history = [...item.history].sort((a, b) => b.at - a.at).slice(0, 10);
  if ((item.repeat === null || item.deadlineAt === null) && history.length === 0) return null;
  return (
    <>
      {item.repeat !== null && item.deadlineAt !== null && (
        <>
          <div className="label">{t("field_repeat")}</div>
          <div className="repeat-line">
            <IconRepeat />
            <span>{F.repeatText(item.repeat)}</span>
          </div>
        </>
      )}
      {history.length > 0 && (
        <>
          <div className="label">{t("history_title")}</div>
          <div className="history">
            {history.map((entry) => {
              const line = F.historyLine(entry);
              return (
                <div key={entry.at} className={entry.done ? "history-row done" : "history-row missed"}>
                  <span className="mark">{entry.done ? "✓" : "—"}</span>
                  <span className="grow">{line.day}</span>
                  <span className="what">{line.what}</span>
                </div>
              );
            })}
          </div>
        </>
      )}
    </>
  );
}

/** Категории и теги в карточке. */
export function ContentPills({ item }: { item: Item }) {
  const { snap } = useApp();
  const cats = categoriesOf(item, snap.categories);
  if (cats.length === 0 && item.tags.length === 0) return null;
  const label = cats.length === 0 ? t("tags") : item.tags.length === 0 ? t("categories") : `${t("categories")} · ${t("tags")}`;
  return (
    <>
      <div className="label">{label}</div>
      <div className="chips">
        {cats.map((c) => (
          <span key={c.id} className="pill cat-pill" style={{ ["--cat" as string]: c.color }}>
            {c.name}
          </span>
        ))}
        {item.tags.map((tag) => (
          <span key={tag} className="pill">
            #{tag}
          </span>
        ))}
      </div>
    </>
  );
}

// ------------------------------------------------------------------ разметка

function InlineView({ nodes }: { nodes: Inline[] }) {
  const { snack } = useApp();
  return (
    <>
      {nodes.map((n, i) => {
        switch (n.t) {
          case "text":
            return <Fragment key={i}>{n.v}</Fragment>;
          case "code":
            return <code key={i}>{n.v}</code>;
          case "b":
            return (
              <strong key={i}>
                <InlineView nodes={n.c} />
              </strong>
            );
          case "i":
            return (
              <em key={i}>
                <InlineView nodes={n.c} />
              </em>
            );
          case "s":
            return (
              <s key={i}>
                <InlineView nodes={n.c} />
              </s>
            );
          case "link":
            return (
              <a
                key={i}
                href={n.url}
                title={n.url}
                onClick={(e) => {
                  e.preventDefault();
                  e.stopPropagation();
                  call("open_url", { url: n.url }).catch(() => snack(t("link_open_failed")));
                }}
              >
                <InlineView nodes={n.c} />
              </a>
            );
        }
      })}
    </>
  );
}

/** Текст задачи с разметкой. HTML не исполняется: всё рисуется как текст. */
export function MarkdownView({ text }: { text: string }) {
  const blocks = parseBlocks(text);
  return (
    <div className="note-body md">
      {blocks.map((b, i) => {
        switch (b.t) {
          case "p":
            return (
              <p key={i}>
                {b.lines.map((line, j) => (
                  <Fragment key={j}>
                    {j > 0 && <br />}
                    <InlineView nodes={line} />
                  </Fragment>
                ))}
              </p>
            );
          case "h": {
            const Tag = (["h4", "h5", "h6"] as const)[b.level - 1];
            return (
              <Tag key={i}>
                <InlineView nodes={b.c} />
              </Tag>
            );
          }
          case "list": {
            const items = b.items.map((it, j) => (
              <li key={j} className={it.task === null ? "" : "task"} style={{ marginLeft: it.depth * 14 }}>
                {it.task !== null && <span className={it.task ? "box done" : "box"}>{it.task ? "✓" : ""}</span>}
                <InlineView nodes={it.c} />
              </li>
            ));
            return b.ordered ? (
              <ol key={i} start={b.start}>
                {items}
              </ol>
            ) : (
              <ul key={i}>{items}</ul>
            );
          }
          case "quote":
            return (
              <blockquote key={i}>
                {b.lines.map((line, j) => (
                  <Fragment key={j}>
                    {j > 0 && <br />}
                    <InlineView nodes={line} />
                  </Fragment>
                ))}
              </blockquote>
            );
          case "code":
            return <pre key={i}>{b.v}</pre>;
          case "hr":
            return <hr key={i} />;
        }
      })}
    </div>
  );
}

// ------------------------------------------------------------------ чек-лист

function CheckRow({
  item,
  entry,
  index,
  onMove,
}: {
  item: Item;
  entry: ChecklistEntry;
  index: number;
  onMove: (entryId: string, index: number) => void;
}) {
  const { run } = useApp();
  const [editing, setEditing] = useState(false);
  const [text, setText] = useState(entry.text);
  const editable = item.deletedAt === null;

  const save = () => {
    setEditing(false);
    const next = text.trim();
    if (next && next !== entry.text) run("check_set", { id: item.id, entryId: entry.id, text: next });
    else setText(entry.text);
  };

  return (
    <div
      className={entry.done ? "check done" : "check"}
      data-drop={index}
      onPointerDown={(e) => {
        if (editable && !editing) {
          startDrag(e, { payload: entry.id, label: entry.text, onDrop: (id, target) => onMove(id, dropIndex(target)) });
        }
      }}
    >
      {editable && (
        <span className="grip" title={t("checklist_reorder")} aria-hidden="true">
          <IconGrip />
        </span>
      )}
      <button
        className={entry.done ? "box done" : "box"}
        role="checkbox"
        aria-checked={entry.done}
        aria-label={entry.text}
        disabled={!editable}
        onClick={() => run("check_set", { id: item.id, entryId: entry.id, done: !entry.done })}
      >
        {entry.done ? "✓" : ""}
      </button>
      {editing ? (
        <input
          className="check-edit"
          value={text}
          autoFocus
          maxLength={500}
          onChange={(e) => setText(e.target.value)}
          onBlur={save}
          onKeyDown={(e) => {
            if (e.key === "Enter") save();
            if (e.key === "Escape") {
              e.preventDefault();
              e.stopPropagation();
              setText(entry.text);
              setEditing(false);
            }
          }}
        />
      ) : (
        <span className="check-text" onDoubleClick={() => editable && setEditing(true)}>
          {entry.text}
        </span>
      )}
      {editable && !editing && (
        <button className="icon-btn small" onClick={() => run("check_remove", { id: item.id, entryId: entry.id })} title={t("checklist_remove")} aria-label={t("checklist_remove")}>
          <IconClose />
        </button>
      )}
    </div>
  );
}

/** Чек-лист в карточке: отметка щелчком, текст — двойным щелчком, порядок — перетаскиванием. */
export function ChecklistBlock({ item }: { item: Item }) {
  const { run } = useApp();
  const [adding, setAdding] = useState("");
  const editable = item.deletedAt === null;
  const entries = [...item.checklist].sort((a, b) => a.position - b.position);
  if (entries.length === 0 && !editable) return null;
  const done = entries.filter((e) => e.done).length;

  const add = async () => {
    const text = adding.trim();
    if (!text) return;
    setAdding("");
    await run("check_add", { id: item.id, text });
  };

  return (
    <>
      <div className="label">{entries.length > 0 ? t("checklist_title", done, entries.length) : t("checklist")}</div>
      <div className="checklist">
        {entries.map((entry, index) => (
          <CheckRow
            key={entry.id}
            item={item}
            entry={entry}
            index={index}
            onMove={(moved, to) => {
              if (moved !== entries[to]?.id) run("check_move", { id: item.id, entryId: moved, index: to });
            }}
          />
        ))}
        {editable && (
          <input
            className="check-add"
            value={adding}
            placeholder={t("checklist_add")}
            maxLength={500}
            onChange={(e) => setAdding(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") add();
            }}
            onBlur={add}
          />
        )}
      </div>
    </>
  );
}

// ----------------------------------------------------------------- вложения

export function fileSize(bytes: number): string {
  if (bytes < 1024 * 1024) return t("size_kb", Math.max(1, Math.round(bytes / 1024)));
  const mb = bytes / (1024 * 1024);
  return t("size_mb", mb < 10 ? mb.toFixed(1).replace(".", ",") : Math.round(mb));
}

const ATTACH_ERRORS: Record<string, Parameters<typeof t>[0]> = {
  tooLarge: "attachment_too_large",
  tooMany: "attachment_too_many",
  empty: "attachment_empty",
  notUploaded: "attachment_not_uploaded",
  offline: "attachment_offline",
  notSignedIn: "attachment_not_signed_in",
  damaged: "attachment_damaged",
};

export function attachErrorText(e: unknown): string {
  const code = errorText(e);
  const key = ATTACH_ERRORS[code];
  return key ? t(key) : t("attachment_failed", code);
}

function fileIcon(a: Attachment): string {
  if (a.mime.startsWith("image/")) return "🖼";
  if (a.mime === "application/pdf") return "📄";
  if (a.mime.startsWith("audio/") || a.mime.startsWith("video/")) return "🎞";
  return "📎";
}

function AttachmentRow({ item, a }: { item: Item; a: Attachment }) {
  const { snap, snack } = useApp();
  const [busy, setBusy] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const local = snap.files.local.includes(a.id);
  const pending = snap.files.pending.includes(a.id);
  const state = pending ? t("attachment_pending") : !local && !a.uploaded ? t("attachment_remote_pending") : "";

  const act = async (cmd: "attach_open" | "attach_save") => {
    setBusy(true);
    try {
      const result = await call<string | boolean>(cmd, { id: item.id, attachmentId: a.id });
      if (result === "revealed") snack(t("attachment_revealed"));
    } catch (e) {
      snack(attachErrorText(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className={busy ? "attachment busy" : "attachment"}>
      <span className="file-icon" aria-hidden="true">
        {fileIcon(a)}
      </span>
      <button className="file-name" onClick={() => act("attach_open")} disabled={busy} title={t("attachment_open")}>
        <span className="name">{a.name}</span>
        <span className="sub">
          {fileSize(a.size)}
          {state && ` · ${state}`}
        </span>
      </button>
      <button className="btn text small" onClick={() => act("attach_save")} disabled={busy}>
        {t("attachment_save")}
      </button>
      {item.deletedAt === null && (
        <button className="icon-btn small" onClick={() => setConfirm(true)} title={t("attachment_remove")} aria-label={t("attachment_remove")}>
          <IconClose />
        </button>
      )}
      {confirm && (
        <Confirm
          title={t("attachment_remove_title", a.name)}
          text={t("attachment_remove_text")}
          confirm={t("attachment_remove")}
          danger
          onCancel={() => setConfirm(false)}
          onConfirm={() => {
            setConfirm(false);
            call("attach_remove", { id: item.id, attachmentId: a.id }).catch((e) => snack(attachErrorText(e)));
          }}
        />
      )}
    </div>
  );
}

export function AttachmentsBlock({ item }: { item: Item }) {
  const { snack } = useApp();
  const editable = item.deletedAt === null;
  if (item.attachments.length === 0 && !editable) return null;

  const pick = async () => {
    try {
      const n = await call<number>("attach_pick", { id: item.id });
      if (n > 0) snack(t("attached_n", n));
    } catch (e) {
      snack(attachErrorText(e));
    }
  };

  return (
    <>
      <div className="label">{item.attachments.length > 0 ? plural("attachments_count", item.attachments.length) : t("attachments")}</div>
      <div className="attachments">
        {item.attachments.map((a) => (
          <AttachmentRow key={a.id} item={item} a={a} />
        ))}
        {editable && (
          <button className="attach-add" onClick={pick}>
            + {t("attach_file")}
          </button>
        )}
      </div>
    </>
  );
}

// ------------------------------------------------- файлы, брошенные мышью

/**
 * Файлы, брошенные мышью в окно, прикрепляются к открытой записи. Пути знает
 * только приложение: экран лишь говорит, к какой записи их отнести.
 */
export function useFileDrop(currentItem: () => Item | null, snack: (m: string) => void): boolean {
  const [hover, setHover] = useState(false);
  const target = useRef(currentItem);
  target.current = currentItem;
  useEffect(() => {
    let alive = true;
    const offs = [
      on<boolean>("drop-hover", (v) => alive && setHover(v && target.current() !== null)),
      on<number>("files-dropped", async () => {
        const item = target.current();
        if (!item || item.deletedAt !== null) {
          call("drop_clear");
          snack(t("drop_no_item"));
          return;
        }
        try {
          const n = await call<number>("attach_dropped", { id: item.id });
          if (n > 0) snack(t("attached_n", n));
        } catch (e) {
          snack(attachErrorText(e));
        }
      }),
    ];
    return () => {
      alive = false;
      offs.forEach((p) => p.then((off) => off()));
    };
  }, [snack]);
  return hover;
}

export function DropOverlay({ show }: { show: boolean }): ReactNode {
  if (!show) return null;
  return <div className="drop-overlay">{t("drop_here")}</div>;
}

// ---------------------------------------------------------- выбор в редакторе

/** Категории в редакторе: щелчок — включить или выключить; «+» — завести новую. */
export function CategoryPicker({ selected, onChange }: { selected: string[]; onChange: (ids: string[]) => void }) {
  const { snap, snack } = useApp();
  const [adding, setAdding] = useState<string | null>(null);
  const toggle = (id: string) => onChange(selected.includes(id) ? selected.filter((c) => c !== id) : [...selected, id]);

  const create = async () => {
    const name = (adding ?? "").trim();
    setAdding(null);
    if (!name) return;
    const color = nextCategoryColor(snap.categories);
    try {
      const created = await call<Category>("category_create", { name, color });
      onChange([...selected, created.id]);
    } catch (e) {
      snack(errorText(e) === "taken" ? t("category_taken") : t("save_failed", errorText(e)));
    }
  };

  return (
    <div className="chips">
      {snap.categories.map((c) => (
        <button
          key={c.id}
          className={selected.includes(c.id) ? "chip cat-chip on" : "chip cat-chip"}
          style={{ ["--cat" as string]: c.color }}
          aria-pressed={selected.includes(c.id)}
          onClick={() => toggle(c.id)}
        >
          <i />
          {c.name}
        </button>
      ))}
      {adding === null ? (
        <button className="chip ghost" onClick={() => setAdding("")}>
          + {t("category_new")}
        </button>
      ) : (
        <input
          className="chip-input"
          autoFocus
          value={adding}
          maxLength={60}
          placeholder={t("category_name")}
          onChange={(e) => setAdding(e.target.value)}
          onBlur={create}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              e.preventDefault();
              create();
            }
            if (e.key === "Escape") {
              e.preventDefault();
              e.stopPropagation();
              setAdding(null);
            }
          }}
        />
      )}
    </div>
  );
}

/** Цвет новой категории: первый из палитры, которого ещё нет, — иначе по кругу. */
export function nextCategoryColor(existing: Category[]): string {
  const used = new Set(existing.map((c) => c.color.toUpperCase()));
  return CATEGORY_COLORS.find((c) => !used.has(c.toUpperCase())) ?? CATEGORY_COLORS[existing.length % CATEGORY_COLORS.length];
}

/** Теги: Enter или запятая — добавить, Backspace в пустом поле — убрать последний. */
export function TagInput({ tags, onChange, suggestions }: { tags: string[]; onChange: (tags: string[]) => void; suggestions: string[] }) {
  const [text, setText] = useState("");
  const add = (raw: string) => {
    const tag = raw.replace(/,/g, " ").split(/\s+/).join(" ").trim().replace(/^#/, "").slice(0, 64);
    setText("");
    if (!tag || tags.some((x) => x.toLowerCase() === tag.toLowerCase()) || tags.length >= 20) return;
    onChange([...tags, tag]);
  };
  const listId = "tag-suggestions";
  return (
    <div className="tag-input">
      {tags.map((tag) => (
        <span key={tag} className="pill removable">
          #{tag}
          <button onClick={() => onChange(tags.filter((x) => x !== tag))} aria-label={t("tag_remove", tag)} title={t("tag_remove", tag)}>
            ×
          </button>
        </span>
      ))}
      <input
        value={text}
        list={listId}
        placeholder={tags.length === 0 ? t("tags_hint") : ""}
        maxLength={64}
        onChange={(e) => {
          const value = e.target.value;
          if (value.endsWith(",")) add(value);
          else setText(value);
        }}
        onKeyDown={(e) => {
          if (e.key === "Enter") {
            e.preventDefault();
            add(text);
          } else if (e.key === "Backspace" && text === "" && tags.length > 0) {
            onChange(tags.slice(0, -1));
          }
        }}
        onBlur={() => text.trim() && add(text)}
      />
      <datalist id={listId}>
        {suggestions
          .filter((s) => !tags.some((x) => x.toLowerCase() === s.toLowerCase()))
          .slice(0, 30)
          .map((s) => (
            <option key={s} value={s} />
          ))}
      </datalist>
    </div>
  );
}
