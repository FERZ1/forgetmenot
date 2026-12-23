// Заметки без срока, выполненные и корзина. Списки отдельно от верха экрана:
// главное окно показывает их в средней колонке под своим заголовком.

import { useState } from "react";
import * as D from "../../lib/domain";
import { t } from "../../lib/i18n";
import { useApp } from "../App";
import { Confirm, ItemRow, TopBar } from "../components";

export function NotesBody() {
  const { snap } = useApp();
  const notes = D.notes(snap.items);
  // Закреплённые заметки (0.10.0) — наверху.
  const pinned = notes.filter((i) => i.pinned);
  return (
    <>
      {notes.length === 0 && <div className="empty">{t("empty_notes")}</div>}
      {[...pinned, ...notes.filter((i) => !i.pinned)].map((i) => (
        <ItemRow key={i.id} item={i} />
      ))}
    </>
  );
}

export function ArchiveBody() {
  const { snap } = useApp();
  const done = D.archive(snap.items);
  return (
    <>
      {done.length === 0 && <div className="empty">{t("empty_archive")}</div>}
      {done.map((i) => (
        <ItemRow key={i.id} item={i} />
      ))}
    </>
  );
}

export function TrashBody() {
  const { snap } = useApp();
  const trash = D.trash(snap.items);
  return (
    <>
      {trash.length === 0 && <div className="empty">{t("empty_trash")}</div>}
      {trash.map((i) => (
        <ItemRow key={i.id} item={i} />
      ))}
    </>
  );
}

/** «Очистить» корзину — с подтверждением. Нечего чистить — кнопки нет. */
export function EmptyTrashButton() {
  const { snap, run } = useApp();
  const [confirm, setConfirm] = useState(false);
  if (D.trash(snap.items).length === 0) return null;
  return (
    <>
      <button className="btn text danger" onClick={() => setConfirm(true)}>
        {t("action_empty_trash")}
      </button>
      {confirm && (
        <Confirm
          title={t("empty_trash_title")}
          text={t("delete_forever_text")}
          confirm={t("action_empty_trash")}
          danger
          onCancel={() => setConfirm(false)}
          onConfirm={() => {
            setConfirm(false);
            run("empty_trash");
          }}
        />
      )}
    </>
  );
}

export function NotesList() {
  return (
    <>
      <TopBar title={t("nav_notes")} />
      <div className="content">
        <NotesBody />
      </div>
    </>
  );
}

export function ArchiveList() {
  return (
    <>
      <TopBar title={t("nav_archive")} />
      <div className="content">
        <ArchiveBody />
      </div>
    </>
  );
}

export function TrashList() {
  return (
    <>
      <TopBar title={t("nav_trash")}>
        <EmptyTrashButton />
      </TopBar>
      <div className="content">
        <TrashBody />
      </div>
    </>
  );
}
