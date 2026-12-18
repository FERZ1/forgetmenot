// Заметки без срока, выполненные и корзина.

import { useState } from "react";
import * as D from "../../lib/domain";
import { t } from "../../lib/i18n";
import { useApp } from "../App";
import { Confirm, ItemRow, TopBar } from "../components";

export function NotesList() {
  const { snap } = useApp();
  const notes = D.notes(snap.items);
  return (
    <>
      <TopBar title={t("nav_notes")} />
      <div className="content">
        {notes.length === 0 && <div className="empty">{t("empty_notes")}</div>}
        {notes.map((i) => (
          <ItemRow key={i.id} item={i} />
        ))}
      </div>
    </>
  );
}

export function ArchiveList() {
  const { snap } = useApp();
  const done = D.archive(snap.items);
  return (
    <>
      <TopBar title={t("nav_archive")} />
      <div className="content">
        {done.length === 0 && <div className="empty">{t("empty_archive")}</div>}
        {done.map((i) => (
          <ItemRow key={i.id} item={i} />
        ))}
      </div>
    </>
  );
}

export function TrashList() {
  const { snap, run } = useApp();
  const trash = D.trash(snap.items);
  const [confirm, setConfirm] = useState(false);
  return (
    <>
      <TopBar title={t("nav_trash")}>
        {trash.length > 0 && (
          <button className="btn text danger" onClick={() => setConfirm(true)}>
            {t("action_empty_trash")}
          </button>
        )}
      </TopBar>
      <div className="content">
        {trash.length === 0 && <div className="empty">{t("empty_trash")}</div>}
        {trash.map((i) => (
          <ItemRow key={i.id} item={i} />
        ))}
      </div>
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
