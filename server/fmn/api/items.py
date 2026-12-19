"""Записи: задачи со сроком и заметки без него, категории и теги.

Содержимое хранится в базе зашифрованным ключом пользователя (см. fmn/crypto.py
и docs/security.md): заголовок, текст, правило повторения, названия категорий,
теги. Здесь оно расшифровывается на лету и уходит наружу только владельцу и
только по HTTPS.

Открытыми в базе остаются служебные поля, без которых сервер не может делать
свою работу: сроки, статусы, приоритеты, ревизии, связи между записями.

Поиска по тексту на сервере нет, и это следствие шифрования, а не упущение:
база видит только шифротекст. Поиск живёт на устройствах — у каждого из них
полная копия данных, иначе не работал бы офлайн.
"""

from __future__ import annotations

from datetime import datetime, timezone
from typing import Any, Literal, Optional
from uuid import UUID, uuid4

from fastapi import APIRouter, Depends, HTTPException, Query, status

from ..crypto import DataKey
from ..db import connection
from ..keys import data_key
from ..schemas import CategoryIn, CategoryOut, ItemIn, ItemList, ItemOut, ItemPatch
from ..urgency import urgency
from .deps import Caller, current_caller

router = APIRouter(tags=["Записи"])

NOT_FOUND = HTTPException(status.HTTP_404_NOT_FOUND, "Запись не найдена")
SUBTASK_DEADLINE = HTTPException(
    status.HTTP_422_UNPROCESSABLE_CONTENT,
    "У подзадачи не может быть своего срока: срок и напоминания берутся у родительской задачи",
)

DEFAULT_REMINDERS = [60, 15, 0]

# Назначения полей — часть контекста шифрования. Шифротекст одного назначения
# не расшифруется как другое, даже если переставить его в базе.
ITEM_PAYLOAD = "item-payload"
CATEGORY_NAME = "category-name"
TAG = "tag"
CHECKLIST_TEXT = "checklist-text"
ATTACHMENT_NAME = "attachment-name"
ATTACHMENT_SHA256 = "attachment-sha256"
ATTACHMENT_CONTENT = "attachment-content"


def bump_categories(conn, user_id: UUID) -> None:
    """Список категорий поменялся: устройства заберут его целиком при следующем обмене."""
    conn.execute("update users set categories_version = categories_version + 1 where id = %s", (user_id,))


# ------------------------------------------------------------------ помощники

def _content(dk: DataKey, row: dict[str, Any]) -> dict[str, Any]:
    return dk.decrypt_json(row["payload"], ITEM_PAYLOAD, row["id"])


def _seal(dk: DataKey, item_id: UUID, content: dict[str, Any]) -> bytes:
    return dk.encrypt_json(content, ITEM_PAYLOAD, item_id)


def _to_item(dk: DataKey, row: dict[str, Any], cats: dict, tags: dict, now: datetime) -> ItemOut:
    content = _content(dk, row)
    return ItemOut(
        id=row["id"],
        title=content["title"],
        body=content.get("body", ""),
        recurrence=content.get("recurrence"),
        deadline_at=row["deadline_at"],
        status=row["status"],
        priority=row["priority"],
        parent_id=row["parent_id"],
        reminders=row["reminders"],
        created_at=row["created_at"],
        updated_at=row["updated_at"],
        completed_at=row["completed_at"],
        deleted_at=row["deleted_at"],
        rev=row["rev"],
        category_ids=cats.get(row["id"], []),
        tags=tags.get(row["id"], []),
        urgency=urgency(row["created_at"], row["deadline_at"], now),
    )


def _load_links(conn, dk: DataKey, item_ids: list[UUID]) -> tuple[dict, dict]:
    """Категории и теги для набора записей. Вызывается только с id, уже
    отобранными по владельцу, поэтому фильтр по пользователю здесь лишний."""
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
        "select item_id, tag_bidx, tag_enc from item_tags where item_id = any(%s)",
        (item_ids,),
    ).fetchall():
        tags.setdefault(row["item_id"], []).append(dk.decrypt_text(row["tag_enc"], TAG, row["tag_bidx"]))
    for values in tags.values():
        values.sort(key=str.casefold)

    return cats, tags


def _replace_links(conn, dk: DataKey, item_id: UUID, user_id: UUID,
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
        seen: set[str] = set()
        for tag in tags:
            bidx = dk.blind_index(TAG, tag)
            if bidx in seen:  # «ПК» и «пк» — один тег
                continue
            seen.add(bidx)
            conn.execute(
                "insert into item_tags (item_id, tag_bidx, tag_enc) values (%s, %s, %s)",
                (item_id, bidx, dk.encrypt_text(tag, TAG, bidx)),
            )


def _finish(conn, dk: DataKey, row: dict[str, Any]) -> ItemOut:
    cats, tags = _load_links(conn, dk, [row["id"]])
    return _to_item(dk, row, cats, tags, datetime.now(timezone.utc))


# --------------------------------------------------------------------- записи

@router.get("/items", response_model=ItemList, summary="Список записей")
def list_items(
    caller: Caller = Depends(current_caller),
    view: Literal["today", "upcoming", "all", "notes", "trash", "done"] = "today",
    category: Optional[UUID] = None,
    tag: Optional[str] = Query(default=None, max_length=64),
    limit: int = Query(default=200, ge=1, le=1000),
    offset: int = Query(default=0, ge=0),
) -> ItemList:
    with connection() as conn:
        dk = data_key(conn, caller.user_id)

        # Первое условие — всегда владелец. Остальные собираются из фиксированных
        # фрагментов, значения уходят параметрами.
        where = ["i.user_id = %s"]
        params: list[Any] = [caller.user_id]

        where.append("i.deleted_at is not null" if view == "trash" else "i.deleted_at is null")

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

        if category:
            where.append(
                "exists (select 1 from item_categories ic"
                "         where ic.item_id = i.id and ic.category_id = %s)"
            )
            params.append(category)
        if tag:
            where.append(
                "exists (select 1 from item_tags t where t.item_id = i.id and t.tag_bidx = %s)"
            )
            params.append(dk.blind_index(TAG, tag))

        clause = " and ".join(where)

        total = conn.execute(f"select count(*) as n from items i where {clause}", params).fetchone()["n"]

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

        cats, tags = _load_links(conn, dk, [row["id"] for row in rows])
        now = datetime.now(timezone.utc)
        items = [_to_item(dk, row, cats, tags, now) for row in rows]

    return ItemList(items=items, total=total)


@router.post("/items", response_model=ItemOut, status_code=status.HTTP_201_CREATED,
             summary="Создать запись")
def create_item(body: ItemIn, caller: Caller = Depends(current_caller)) -> ItemOut:
    if body.parent_id and body.deadline_at:
        raise SUBTASK_DEADLINE

    item_id = body.id or uuid4()
    # Заметка без срока не может ждать напоминаний — это же требует и база.
    reminders = body.reminders if body.deadline_at else []

    with connection() as conn:
        dk = data_key(conn, caller.user_id)

        # Родитель обязан принадлежать тому же пользователю (находка S4 аудита).
        if body.parent_id:
            parent = conn.execute(
                "select 1 from items where id = %s and user_id = %s and deleted_at is null",
                (body.parent_id, caller.user_id),
            ).fetchone()
            if parent is None:
                raise HTTPException(status.HTTP_404_NOT_FOUND, "Родительская задача не найдена")

        payload = _seal(dk, item_id, {
            "title": body.title,
            "body": body.body,
            "recurrence": body.recurrence,
        })

        # Одна атомарная вставка вместо «проверить, потом вставить»: между
        # проверкой и вставкой другой запрос мог успеть занять тот же id, и
        # вместо понятного 409 получилась бы ошибка базы.
        row = conn.execute(
            """
            insert into items (id, user_id, payload, deadline_at, status, priority,
                               parent_id, reminders, updated_by_device)
                 values (%s, %s, %s, %s, %s, %s, %s, %s, %s)
            on conflict (id) do nothing
              returning *
            """,
            (item_id, caller.user_id, payload, body.deadline_at, body.status, body.priority,
             body.parent_id, reminders, caller.device_id),
        ).fetchone()
        if row is None:
            raise HTTPException(status.HTTP_409_CONFLICT, "Запись с таким id уже есть")

        _replace_links(conn, dk, item_id, caller.user_id, body.category_ids, body.tags)
        return _finish(conn, dk, row)


@router.get("/items/{item_id}", response_model=ItemOut, summary="Одна запись")
def get_item(item_id: UUID, caller: Caller = Depends(current_caller)) -> ItemOut:
    with connection() as conn:
        row = conn.execute(
            "select * from items where id = %s and user_id = %s",
            (item_id, caller.user_id),
        ).fetchone()
        if row is None:
            raise NOT_FOUND
        dk = data_key(conn, caller.user_id)
        return _finish(conn, dk, row)


@router.patch("/items/{item_id}", response_model=ItemOut, summary="Изменить запись")
def update_item(item_id: UUID, body: ItemPatch,
                caller: Caller = Depends(current_caller)) -> ItemOut:
    with connection() as conn:
        # Запись блокируется до конца транзакции: содержимое читается,
        # расшифровывается, меняется и шифруется заново — без гонок.
        current = conn.execute(
            """
            select * from items
             where id = %s and user_id = %s and deleted_at is null
               for update
            """,
            (item_id, caller.user_id),
        ).fetchone()
        if current is None:
            raise NOT_FOUND

        dk = data_key(conn, caller.user_id)
        content = _content(dk, current)

        changed = False
        for field in ("title", "body", "recurrence"):
            value = getattr(body, field)
            if value is not None and value != content.get(field):
                content[field] = value
                changed = True

        # Срок после правки: снят, задан заново или прежний.
        if body.clear_deadline:
            deadline = None
        elif body.deadline_at is not None:
            deadline = body.deadline_at
        else:
            deadline = current["deadline_at"]

        if current["parent_id"] is not None and deadline is not None:
            raise SUBTASK_DEADLINE

        # Напоминания без срока бессмысленны, а заметка, получившая срок,
        # получает напоминания по умолчанию — иначе это задача, которая молчит.
        if deadline is None:
            reminders = []
        elif body.reminders is not None:
            reminders = body.reminders
        elif current["deadline_at"] is None:
            reminders = DEFAULT_REMINDERS
        else:
            reminders = current["reminders"]

        # Имена колонок фиксированы здесь, в коде; из запроса приходят только значения.
        assignments: list[str] = ["deadline_at = %s", "reminders = %s"]
        params: list[Any] = [deadline, reminders]

        if changed:
            assignments.append("payload = %s")
            params.append(_seal(dk, item_id, content))
        if body.priority is not None:
            assignments.append("priority = %s")
            params.append(body.priority)
        if body.status is not None:
            assignments.append("status = %s")
            params.append(body.status)
            # Отметки времени статуса выставляет сервер, а не клиент.
            if body.status == "done":
                assignments.append("completed_at = now()")
            elif body.status == "cancelled":
                assignments.append("cancelled_at = now()")
            else:
                assignments.append("completed_at = null")
                assignments.append("cancelled_at = null")

        assignments.append("updated_by_device = %s")
        params.append(caller.device_id)
        params.extend([item_id, caller.user_id])

        row = conn.execute(
            f"""
            update items set {", ".join(assignments)}
             where id = %s and user_id = %s
         returning *
            """,
            params,
        ).fetchone()

        _replace_links(conn, dk, item_id, caller.user_id, body.category_ids, body.tags)
        return _finish(conn, dk, row)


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


@router.post("/items/{item_id}/restore", response_model=ItemOut, summary="Вернуть из корзины")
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
        dk = data_key(conn, caller.user_id)
        return _finish(conn, dk, row)


# ------------------------------------------------------------------ категории

def create_category_row(conn, dk: DataKey, user_id: UUID, name: str,
                        color: str, position: int) -> dict[str, Any] | None:
    """Вставка категории. None — такая уже есть (без учёта регистра).
    Вынесено отдельно: тем же путём создаёт стартовые категории команда create-user."""
    category_id = uuid4()
    row = conn.execute(
        """
        insert into categories (id, user_id, name_enc, name_bidx, color, position)
             values (%s, %s, %s, %s, %s, %s)
        on conflict (user_id, name_bidx) do nothing
          returning id, color, position
        """,
        (category_id, user_id, dk.encrypt_text(name, CATEGORY_NAME, category_id),
         dk.blind_index(CATEGORY_NAME, name), color, position),
    ).fetchone()
    if row is not None:
        bump_categories(conn, user_id)
    return row


@router.get("/categories", response_model=list[CategoryOut], summary="Категории")
def list_categories(caller: Caller = Depends(current_caller)) -> list[CategoryOut]:
    with connection() as conn:
        dk = data_key(conn, caller.user_id)
        rows = conn.execute(
            """
            select c.id, c.name_enc, c.color, c.position,
                   count(ic.item_id) filter (where i.deleted_at is null) as item_count
              from categories c
              left join item_categories ic on ic.category_id = c.id
              left join items i on i.id = ic.item_id
             where c.user_id = %s
          group by c.id
            """,
            (caller.user_id,),
        ).fetchall()
        result = [
            CategoryOut(
                id=row["id"],
                name=dk.decrypt_text(row["name_enc"], CATEGORY_NAME, row["id"]),
                color=row["color"],
                position=row["position"],
                item_count=row["item_count"],
            )
            for row in rows
        ]
    # Сортировка по имени — здесь, после расшифровки: база имён не видит.
    result.sort(key=lambda c: (c.position, c.name.casefold()))
    return result


@router.post("/categories", response_model=CategoryOut,
             status_code=status.HTTP_201_CREATED, summary="Создать категорию")
def create_category(body: CategoryIn, caller: Caller = Depends(current_caller)) -> CategoryOut:
    with connection() as conn:
        dk = data_key(conn, caller.user_id)
        row = create_category_row(conn, dk, caller.user_id, body.name, body.color, body.position)
    if row is None:
        raise HTTPException(status.HTTP_409_CONFLICT, "Такая категория уже есть")
    return CategoryOut(id=row["id"], name=body.name, color=row["color"],
                       position=row["position"], item_count=0)


@router.delete("/categories/{category_id}", status_code=status.HTTP_204_NO_CONTENT,
               summary="Удалить категорию")
def delete_category(category_id: UUID, caller: Caller = Depends(current_caller)) -> None:
    with connection() as conn:
        # Записи с этой категорией уходят на устройства заново — уже без неё.
        conn.execute(
            """
            update items set updated_by_device = %s
             where user_id = %s
               and id in (select item_id from item_categories where category_id = %s)
            """,
            (caller.device_id, caller.user_id, category_id),
        )
        row = conn.execute(
            "delete from categories where id = %s and user_id = %s returning id",
            (category_id, caller.user_id),
        ).fetchone()
        if row is not None:
            bump_categories(conn, caller.user_id)
    if row is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Категория не найдена")


@router.get("/tags", response_model=list[str], summary="Теги, с подсказкой по категории")
def list_tags(caller: Caller = Depends(current_caller),
              category: Optional[UUID] = None) -> list[str]:
    """Все теги пользователя.

    Если указана категория, теги из неё идут первыми: связь тега с категорией
    мягкая, но подсказка ведёт себя так, будто теги живут внутри неё.
    """
    with connection() as conn:
        dk = data_key(conn, caller.user_id)
        rows = conn.execute(
            """
            select t.tag_bidx,
                   (array_agg(t.tag_enc order by i.updated_at desc))[1] as tag_enc,
                   count(distinct t.item_id) as uses,
                   coalesce(bool_or(ic.category_id = %s), false) as in_category
              from item_tags t
              join items i on i.id = t.item_id and i.deleted_at is null
              left join item_categories ic on ic.item_id = t.item_id
             where i.user_id = %s
          group by t.tag_bidx
            """,
            (category, caller.user_id),
        ).fetchall()
        tags = [
            (row["in_category"], row["uses"], dk.decrypt_text(row["tag_enc"], TAG, row["tag_bidx"]))
            for row in rows
        ]

    tags.sort(key=lambda t: (not t[0], -t[1], t[2].casefold()))
    return [name for _, _, name in tags]
