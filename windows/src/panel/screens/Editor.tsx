// Создание и правка. Обязательное поле одно — заголовок; остальное
// предзаполнено: главное — успеть записать, пока не забыл.

import { useEffect, useMemo, useRef, useState } from "react";
import * as D from "../../lib/domain";
import * as F from "../../lib/format";
import { t } from "../../lib/i18n";
import type { Item, Priority } from "../../lib/types";
import { PRIORITIES } from "../../lib/types";
import { knownTags } from "../../lib/search";
import { useApp } from "../App";
import { Chip, TopBar } from "../components";
import { CategoryPicker, TagInput } from "../content";
import { PickDateTime } from "./ItemCard";

const MAX_TITLE = 500;
const MAX_BODY = 100_000;

export function Editor({ id, title: initialTitle, categoryId }: { id?: string; title?: string; categoryId?: string }) {
  const { snap, back, run, afterCreate, setDirty } = useApp();
  const existing = id ? snap.items.find((i) => i.id === id) : undefined;
  const openedAt = useMemo(() => Date.now(), []);

  const [title, setTitle] = useState(existing?.title ?? initialTitle ?? "");
  const [body, setBody] = useState(existing?.body ?? "");
  const [deadline, setDeadline] = useState<number | null>(existing ? existing.deadlineAt : D.defaultWhen(openedAt));
  const [priority, setPriority] = useState<Priority>(existing?.priority ?? "normal");
  const [offsets, setOffsets] = useState<number[]>(
    existing && existing.reminders.length > 0 ? existing.reminders : D.DEFAULT_OFFSETS,
  );
  const [categoryIds, setCategoryIds] = useState<string[]>(existing?.categoryIds ?? (categoryId ? [categoryId] : []));
  const [tags, setTags] = useState<string[]>(existing?.tags ?? []);
  const suggestions = useMemo(() => knownTags(snap.items), [snap.items]);
  const [picking, setPicking] = useState(false);
  const [silentHint, setSilentHint] = useState(false);
  const titleRef = useRef<HTMLTextAreaElement>(null);

  // Есть ли несохранённое: главное окно спросит, прежде чем открыть другую запись.
  const signature = JSON.stringify([title, body, deadline, priority, offsets, categoryIds, tags]);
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
  const canSave = title.trim().length > 0;

  const save = async () => {
    if (!canSave) return;
    const reminders = deadline === null ? [] : D.cleanOffsets(offsets);
    if (!existing) {
      const created = await run<Item>("create_item", {
        title,
        body,
        deadlineAt: deadline,
        priority,
        reminders,
        content: { categoryIds, tags, checklist: [], attachments: [] },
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
      <TopBar title={t(existing ? "editor_edit" : "editor_new")}>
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
              {D.EDITOR_CHOICES.map((offset) => {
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
                on={D.cleanOffsets(offsets).join(",") === D.DEFAULT_OFFSETS.join(",")}
                onClick={() => setOffsets(D.DEFAULT_OFFSETS)}
              />
            </div>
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
