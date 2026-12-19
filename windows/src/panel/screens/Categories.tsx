// Категории — верхний уровень: «Работа», «Магазин», «Личное»; запись может быть
// в нескольких. Здесь их заводят, переименовывают, красят, удаляют и упорядочивают.

import { useMemo, useState } from "react";
import { call, errorText } from "../../lib/backend";
import * as D from "../../lib/domain";
import * as F from "../../lib/format";
import { t } from "../../lib/i18n";
import { categoryCounts } from "../../lib/search";
import { dayOf } from "../../lib/time";
import { CATEGORY_COLORS, type Category } from "../../lib/types";
import { useApp } from "../App";
import { Confirm, Menu, Section, TopBar } from "../components";
import { nextCategoryColor } from "../content";
import { IconGrip, IconMore, IconPlus } from "../icons";

export function categoryErrorText(e: unknown): string {
  const code = errorText(e);
  return code === "taken" ? t("category_taken") : t("save_failed", code);
}

/** Категории по порядку, как их расставили. */
export function sortedCategories(all: Category[]): Category[] {
  return [...all].sort((a, b) => a.position - b.position || a.name.localeCompare(b.name));
}

/** Записи категории: просроченное, по дням, без срока, затем выполненные. */
export function CategoryBody({ id }: { id: string }) {
  const { snap, now } = useApp();
  const items = useMemo(() => snap.items.filter((i) => i.deletedAt === null && i.categoryIds.includes(id)), [snap.items, id]);
  if (items.length === 0) return <div className="empty">{t("category_empty")}</div>;
  const state = D.byDays(items, now);
  const today = dayOf(now);
  return (
    <>
      <Section title={t("section_overdue")} items={state.overdue} />
      {state.days.map((d) => (
        <Section key={d.day} title={F.dayTitle(d.day, today)} items={d.items} />
      ))}
      <Section title={t("section_notes")} items={state.notes} />
      <Section title={t("nav_archive")} items={D.archive(items)} />
    </>
  );
}

/** Одна категория в панели: её записи и «+» — новая запись сразу в ней. */
export function CategoryScreen({ id }: { id: string }) {
  const { snap, push } = useApp();
  const category = snap.categories.find((c) => c.id === id);
  return (
    <>
      <TopBar title={category?.name ?? ""}>
        {category && (
          <button
            className="icon-btn"
            onClick={() => push({ name: "edit", categoryId: id })}
            title={t("category_add_entry")}
            aria-label={t("category_add_entry")}
          >
            <IconPlus />
          </button>
        )}
      </TopBar>
      <div className="content">{category ? <CategoryBody id={id} /> : <div className="empty">{t("category_empty")}</div>}</div>
    </>
  );
}

function CategoryRow({
  category,
  count,
  index,
  dragging,
  onDragStart,
  onDropAt,
}: {
  category: Category;
  count: number;
  index: number;
  dragging: string | null;
  onDragStart: (id: string) => void;
  onDropAt: (index: number) => void;
}) {
  const { push, run, snack } = useApp();
  const [editing, setEditing] = useState(false);
  const [name, setName] = useState(category.name);
  const [confirm, setConfirm] = useState(false);
  const [over, setOver] = useState(false);

  const update = async (next: Category): Promise<boolean> => {
    try {
      await call("category_update", { category: next });
      return true;
    } catch (e) {
      snack(categoryErrorText(e));
      return false;
    }
  };
  const saveName = async () => {
    setEditing(false);
    const next = name.trim();
    if (!next || next === category.name) {
      setName(category.name);
      return;
    }
    if (!(await update({ ...category, name: next }))) setName(category.name);
  };

  return (
    <div
      className={["cat-row", over && dragging !== null && dragging !== category.id ? "drop-over" : ""].join(" ")}
      draggable={!editing}
      onDragStart={(e) => {
        e.dataTransfer.effectAllowed = "move";
        e.dataTransfer.setData("text/plain", category.id);
        onDragStart(category.id);
      }}
      onDragOver={(e) => {
        if (!dragging) return;
        e.preventDefault();
        setOver(true);
      }}
      onDragLeave={() => setOver(false)}
      onDrop={(e) => {
        e.preventDefault();
        setOver(false);
        onDropAt(index);
      }}
    >
      <span className="grip" title={t("checklist_reorder")} aria-hidden="true">
        <IconGrip />
      </span>
      <Menu
        button={(toggle) => (
          <button className="cat-dot" style={{ background: category.color }} onClick={toggle} title={t("category_color")} aria-label={t("category_color")} />
        )}
      >
        {(close) => (
          <div className="palette">
            {CATEGORY_COLORS.map((color) => (
              <button
                key={color}
                className={color.toUpperCase() === category.color.toUpperCase() ? "swatch on" : "swatch"}
                style={{ background: color }}
                aria-label={color}
                onClick={() => {
                  close();
                  if (color.toUpperCase() !== category.color.toUpperCase()) update({ ...category, color });
                }}
              />
            ))}
          </div>
        )}
      </Menu>
      {editing ? (
        <input
          className="check-edit grow"
          value={name}
          autoFocus
          maxLength={60}
          aria-label={t("category_name")}
          onChange={(e) => setName(e.target.value)}
          onBlur={saveName}
          onKeyDown={(e) => {
            if (e.key === "Enter") saveName();
            if (e.key === "Escape") {
              e.preventDefault();
              setName(category.name);
              setEditing(false);
            }
          }}
        />
      ) : (
        <button className="cat-name grow" onClick={() => push({ name: "category", id: category.id })}>
          {category.name}
        </button>
      )}
      {count > 0 && <span className="count">{count}</span>}
      <Menu
        button={(toggle) => (
          <button className="icon-btn small" onClick={toggle} title={t("menu")} aria-label={t("menu")}>
            <IconMore />
          </button>
        )}
      >
        {(close) => (
          <>
            <button onClick={() => (close(), setEditing(true))}>{t("category_rename")}</button>
            <button className="danger" onClick={() => (close(), setConfirm(true))}>
              {t("category_delete")}
            </button>
          </>
        )}
      </Menu>
      {confirm && (
        <Confirm
          title={t("category_delete_title", category.name)}
          text={t("category_delete_text")}
          confirm={t("category_delete")}
          danger
          onCancel={() => setConfirm(false)}
          onConfirm={() => {
            setConfirm(false);
            run("category_delete", { id: category.id });
          }}
        />
      )}
    </div>
  );
}

/** Настройка категорий: щелчок по имени — записи категории; точка — цвет; ⋯ — переименовать и удалить. */
export function CategoriesScreen() {
  const { snap, run, snack } = useApp();
  const counts = useMemo(() => categoryCounts(snap.items), [snap.items]);
  const categories = sortedCategories(snap.categories);
  const [dragging, setDragging] = useState<string | null>(null);
  const [adding, setAdding] = useState("");

  const create = async () => {
    const name = adding.trim();
    if (!name) return;
    try {
      await call<Category>("category_create", { name, color: nextCategoryColor(snap.categories) });
      setAdding("");
    } catch (e) {
      snack(categoryErrorText(e));
    }
  };

  const dropAt = (index: number) => {
    const moved = dragging;
    setDragging(null);
    if (!moved) return;
    const ids = categories.map((c) => c.id).filter((id) => id !== moved);
    ids.splice(index, 0, moved);
    if (ids.join() !== categories.map((c) => c.id).join()) run("category_reorder", { ids });
  };

  return (
    <>
      <TopBar title={t("categories")} />
      <div className="content padded">
        {categories.length === 0 && <div className="hint first">{t("categories_empty")}</div>}
        <div className="cat-list" onDragEnd={() => setDragging(null)}>
          {categories.map((c, index) => (
            <CategoryRow
              key={c.id}
              category={c}
              count={counts.get(c.id) ?? 0}
              index={index}
              dragging={dragging}
              onDragStart={setDragging}
              onDropAt={dropAt}
            />
          ))}
        </div>
        <input
          className="check-add standalone"
          value={adding}
          placeholder={`+ ${t("category_new")}`}
          aria-label={t("category_new")}
          maxLength={60}
          onChange={(e) => setAdding(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") create();
          }}
        />
      </div>
    </>
  );
}
