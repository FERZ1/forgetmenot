"""Записи: задачи со сроком и заметки без него."""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any, Literal, Optional
from uuid import UUID, uuid4

from fastapi import APIRouter, Depends, HTTPException, Query, status

from ..db import connection
from ..schemas import CategoryIn, CategoryOut, ItemIn, ItemList, ItemOut, ItemPatch
from ..urgency import urgency
from .deps import Caller, current_caller

router = APIRouter(tags=["Записи"])

NOT_FOUND = HTTPException(status.HTTP_404_NOT_FOUND, "Запись не найдена")

# Поля записи, которые клиент может менять напрямую.
PATCHABLE = ("title", "body", "deadline_at", "status", "priority", "reminders", "recurrence")


def _row_to_item(row: dict[str, Any], now: datetime) -> ItemOut:
    return ItemOut(
        **{k: row[k] for k in row if k in ItemOut.model_fields and k not in ("urgency",)},
        urgency=urgency(row["created_at"], row["deadline_at"], now),
    )


def _load_links(conn, item_ids: list[UUID]) -> tuple[dict, dict]:
    """Категории и теги для набора записей — одним запросом на каждый вид."""
    if not item_ids:
        return {}, {}

    cats: dict[UUID, list[UUID]] = {}
    for row in conn.execute(
        "select item_id, category_id from item_categories where item_id = any(%s)",
        (item_ids,),
    ).fetchall():
        cats.setdefault(row["item_id"], []).append(row["category_id"])

    tags: dict[UUID, list[str]] = {}
    for row in conn.execute(
        "select item_id, tag from item_tags where item_id = any(%s) order by tag",
        (item_ids,),
    ).fetchall():
        tags.setdefault(row["item_id"], []).append(row["tag"])

    return cats, tags


def _replace_links(conn, item_id: UUID, user_id: UUID,
                   category_ids: Optional[list[UUID]], tags: Optional[list[str]]) -> None:
    if category_ids is not None:
        conn.execute("delete from item_categories where item_id = %s", (item_id,))
        if category_ids:
            # Чужая категория молча отбрасывается: она принадлежит другому аккаунту.
            conn.execute(
                """
                insert into item_categories (item_id, category_id)
                select %s, id from categories where id = any(%s) and user_id = %s
                """,
                (item_id, list(category_ids), user_id),
            )
    if tags is not None:
        conn.execute("delete from item_tags where item_id = %s", (item_id,))
        for tag in tags:
            conn.execute(
                "insert into item_tags (item_id, tag) values (%s, %s) on conflict do nothing",
                (item_id, tag),
            )


@router.get("/items", response_model=ItemList, summary="Список записей")
def list_items(
    caller: Caller = Depends(current_caller),
    view: Literal["today", "upcoming", "all", "notes", "trash", "done"] = "today",
    q: str = Query(default="", max_length=200, description="Полнотекстовый поиск"),
    category: Optional[UUID] = None,
    tag: Optional[str] = Query(default=None, max_length=64),
    limit: int = Query(default=200, ge=1, le=1000),
    offset: int = Query(default=0, ge=0),
) -> ItemList:
    where = ["i.user_id = %s"]
    params: list[Any] = [caller.user_id]

    if view == "trash":
        where.append("i.deleted_at is not null")
    else:
        where.append("i.deleted_at is null")

    if view == "today":
        # Просроченное тоже показывается: оно не исчезает, пока его не закроют.
        where.append("i.status in ('planned', 'active')")
        where.append(
            "(i.deadline_at is null "
            " or (i.deadline_at at time zone %s)::date <= (now() at time zone %s)::date)"
        )
        params.extend([caller.timezone, caller.timezone])
    elif view == "upcoming":
        where.append("i.status in ('planned', 'active')")
        where.append("i.deadline_at is not null")
        where.append("i.deadline_at <= now() + interval '7 days'")
    elif view == "notes":
        where.append("i.deadline_at is null")
    elif view == "done":
        where.append("i.status in ('done', 'cancelled')")

    if q:
        where.append("i.search @@ plainto_tsquery('russian', %s)")
        params.append(q)
    if category:
        where.append(
            "exists (select 1 from item_categories ic "
            "         where ic.item_id = i.id and ic.category_id = %s)"
        )
        params.append(category)
    if tag:
        where.append("exists (select 1 from item_tags t where t.item_id = i.id and t.tag = %s)")
        params.append(tag)

    clause = " and ".join(where)
    now = datetime.now(timezone.utc)

    with connection() as conn:
        total = conn.execute(
            f"select count(*) as n from items i where {clause}", params
        ).fetchone()["n"]

        rows = conn.execute(
            f"""
            select i.* from items i
             where {clause}
             order by (i.deadline_at is null),
                      i.deadline_at asc nulls last,
                      i.created_at desc
             limit %s offset %s
            """,
            params + [limit, offset],
        ).fetchall()

        ids = [row["id"] for row in rows]
        cats, tags = _load_links(conn, ids)

    items = []
    for row in rows:
        item = _row_to_item(row, now)
        item.category_ids = cats.get(row["id"], [])
        item.tags = tags.get(row["id"], [])
        items.append(item)

    return ItemList(items=items, total=total)


@router.post("/items", response_model=ItemOut, status_code=status.HTTP_201_CREATED,
             summary="Создать запись")
def create_item(body: ItemIn, caller: Caller = Depends(current_caller)) -> ItemOut:
    item_id = body.id or uuid4()
    # Заметка без срока не может ждать напоминаний — это же требует и база.
    reminders = body.reminders if body.deadline_at else []

    with connection() as conn:
        exists = conn.execute(
            "select 1 from items where id = %s", (item_id,)
        ).fetchone()
        if exists:
            raise HTTPException(status.HTTP_409_CONFLICT, "Запись с таким id уже есть")

        row = conn.execute(
            """
            insert into items (id, user_id, title, body, deadline_at, status, priority,
                               parent_id, reminders, recurrence, updated_by_device)
                 values (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
              returning *
            """,
            (item_id, caller.user_id, body.title, body.body, body.deadline_at,
             body.status, body.priority, body.parent_id, reminders, body.recurrence,
             caller.device_id),
        ).fetchone()

        _replace_links(conn, item_id, caller.user_id, body.category_ids, body.tags)

    item = _row_to_item(row, datetime.now(timezone.utc))
    item.category_ids = list(body.category_ids)
    item.tags = list(body.tags)
    return item


@router.get("/items/{item_id}", response_model=ItemOut, summary="Одна запись")
def get_item(item_id: UUID, caller: Caller = Depends(current_caller)) -> ItemOut:
    with connection() as conn:
        row = conn.execute(
            "select * from items where id = %s and user_id = %s",
            (item_id, caller.user_id),
        ).fetchone()
        if row is None:
            raise NOT_FOUND
        cats, tags = _load_links(conn, [item_id])

    item = _row_to_item(row, datetime.now(timezone.utc))
    item.category_ids = cats.get(item_id, [])
    item.tags = tags.get(item_id, [])
    return item


@router.patch("/items/{item_id}", response_model=ItemOut, summary="Изменить запись")
def update_item(item_id: UUID, body: ItemPatch,
                caller: Caller = Depends(current_caller)) -> ItemOut:
    changes = body.model_dump(exclude_none=True, exclude={"category_ids", "tags", "clear_deadline"})
    if body.clear_deadline:
        changes["deadline_at"] = None
        changes["reminders"] = []

    assignments = [f"{name} = %s" for name in changes]
    params: list[Any] = list(changes.values())

    # Отметки времени статуса выставляет сервер, а не клиент.
    if body.status == "done":
        assignments.append("completed_at = now()")
    elif body.status == "cancelled":
        assignments.append("cancelled_at = now()")
    elif body.status in ("planned", "active"):
        assignments.append("completed_at = null")
        assignments.append("cancelled_at = null")

    assignments.append("updated_by_device = %s")
    params.append(caller.device_id)
    params.extend([item_id, caller.user_id])

    with connection() as conn:
        row = conn.execute(
            f"""
            update items set {", ".join(assignments)}
             where id = %s and user_id = %s and deleted_at is null
         returning *
            """,
            params,
        ).fetchone()
        if row is None:
            raise NOT_FOUND

        _replace_links(conn, item_id, caller.user_id, body.category_ids, body.tags)
        cats, tags = _load_links(conn, [item_id])

    item = _row_to_item(row, datetime.now(timezone.utc))
    item.category_ids = cats.get(item_id, [])
    item.tags = tags.get(item_id, [])
    return item


@router.delete("/items/{item_id}", status_code=status.HTTP_204_NO_CONTENT,
               summary="Убрать в корзину")
def delete_item(item_id: UUID, caller: Caller = Depends(current_caller)) -> None:
    with connection() as conn:
        row = conn.execute(
            """
            update items set deleted_at = now(), updated_by_device = %s
             where id = %s and user_id = %s and deleted_at is null
         returning id
            """,
            (caller.device_id, item_id, caller.user_id),
        ).fetchone()
    if row is None:
        raise NOT_FOUND


@router.post("/items/{item_id}/restore", response_model=ItemOut,
             summary="Вернуть из корзины")
def restore_item(item_id: UUID, caller: Caller = Depends(current_caller)) -> ItemOut:
    with connection() as conn:
        row = conn.execute(
            """
            update items set deleted_at = null, updated_by_device = %s
             where id = %s and user_id = %s and deleted_at is not null
         returning *
            """,
            (caller.device_id, item_id, caller.user_id),
        ).fetchone()
        if row is None:
            raise NOT_FOUND
        cats, tags = _load_links(conn, [item_id])

    item = _row_to_item(row, datetime.now(timezone.utc))
    item.category_ids = cats.get(item_id, [])
    item.tags = tags.get(item_id, [])
    return item


# ------------------------------------------------------------------ категории

@router.get("/categories", response_model=list[CategoryOut], summary="Категории")
def list_categories(caller: Caller = Depends(current_caller)) -> list[CategoryOut]:
    with connection() as conn:
        rows = conn.execute(
            """
            select c.id, c.name, c.color, c.position,
                   count(ic.item_id) filter (where i.deleted_at is null) as item_count
              from categories c
              left join item_categories ic on ic.category_id = c.id
              left join items i on i.id = ic.item_id
             where c.user_id = %s
          group by c.id
          order by c.position, lower(c.name)
            """,
            (caller.user_id,),
        ).fetchall()
    return [CategoryOut(**row) for row in rows]


@router.post("/categories", response_model=CategoryOut,
             status_code=status.HTTP_201_CREATED, summary="Создать категорию")
def create_category(body: CategoryIn, caller: Caller = Depends(current_caller)) -> CategoryOut:
    with connection() as conn:
        exists = conn.execute(
            "select id from categories where user_id = %s and lower(name) = lower(%s)",
            (caller.user_id, body.name),
        ).fetchone()
        if exists:
            raise HTTPException(status.HTTP_409_CONFLICT, "Такая категория уже есть")

        row = conn.execute(
            """
            insert into categories (user_id, name, color, position)
                 values (%s, %s, %s, %s)
              returning id, name, color, position
            """,
            (caller.user_id, body.name, body.color, body.position),
        ).fetchone()
    return CategoryOut(**row, item_count=0)


@router.delete("/categories/{category_id}", status_code=status.HTTP_204_NO_CONTENT,
               summary="Удалить категорию")
def delete_category(category_id: UUID, caller: Caller = Depends(current_caller)) -> None:
    with connection() as conn:
        row = conn.execute(
            "delete from categories where id = %s and user_id = %s returning id",
            (category_id, caller.user_id),
        ).fetchone()
    if row is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Категория не найдена")


@router.get("/tags", response_model=list[str], summary="Теги, с подсказкой по категории")
def list_tags(caller: Caller = Depends(current_caller),
              category: Optional[UUID] = None) -> list[str]:
    """Все теги пользователя.

    Если указана категория, теги из неё идут первыми: связь тега с категорией
    мягкая, но подсказка должна вести себя так, будто теги живут внутри неё.
    """
    with connection() as conn:
        if category:
            rows = conn.execute(
                """
                select t.tag,
                       bool_or(ic.category_id = %s) as in_category,
                       count(*) as uses
                  from item_tags t
                  join items i on i.id = t.item_id and i.deleted_at is null
                  left join item_categories ic on ic.item_id = t.item_id
                 where i.user_id = %s
              group by t.tag
              order by in_category desc, uses desc, t.tag
                """,
                (category, caller.user_id),
            ).fetchall()
        else:
            rows = conn.execute(
                """
                select t.tag, count(*) as uses
                  from item_tags t
                  join items i on i.id = t.item_id and i.deleted_at is null
                 where i.user_id = %s
              group by t.tag
              order by uses desc, t.tag
                """,
                (caller.user_id,),
            ).fetchall()
    return [row["tag"] for row in rows]
