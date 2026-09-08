"""Подключение к базе и накат миграций.

Миграции — обычные пронумерованные .sql файлы. Они применяются автоматически при
старте контейнера api и записываются в таблицу schema_migrations, поэтому
повторный запуск ничего не ломает, а обновление сервера сводится к перезапуску.

Такой подход выбран сознательно вместо генератора миграций: SQL можно прочитать
глазами, проверить на живой базе и показать в code review, не запуская Python.
"""

from __future__ import annotations

import logging
import pathlib
import time
from contextlib import contextmanager
from typing import Iterator

import psycopg
from psycopg.rows import dict_row
from psycopg_pool import ConnectionPool

from .config import settings

log = logging.getLogger("fmn.db")

MIGRATIONS_DIR = pathlib.Path(__file__).parent / "migrations"

_pool: ConnectionPool | None = None


def pool() -> ConnectionPool:
    global _pool
    if _pool is None:
        cfg = settings()
        _pool = ConnectionPool(
            cfg.database_url,
            min_size=cfg.pool_min,
            max_size=cfg.pool_max,
            kwargs={"row_factory": dict_row},
            open=True,
        )
    return _pool


@contextmanager
def connection() -> Iterator[psycopg.Connection]:
    """Соединение из пула. Транзакция закрывается вместе с блоком."""
    with pool().connection() as conn:
        yield conn


def wait_for_database(attempts: int = 30, delay: float = 1.0) -> None:
    """Подождать, пока поднимется PostgreSQL.

    При первом запуске docker compose контейнер api стартует раньше, чем база
    успевает принять соединения. Без этой паузы первый запуск падал бы всегда.
    """
    last: Exception | None = None
    for attempt in range(1, attempts + 1):
        try:
            with psycopg.connect(settings().database_url, connect_timeout=3) as conn:
                conn.execute("select 1")
            log.info("база отвечает")
            return
        except Exception as exc:  # noqa: BLE001 — здесь важна любая причина
            last = exc
            log.info("база ещё не готова (попытка %s из %s)", attempt, attempts)
            time.sleep(delay)
    raise RuntimeError(f"База не ответила за {attempts} попыток: {last}")


def migrate() -> list[str]:
    """Применить недостающие миграции. Возвращает список применённых версий."""
    applied: list[str] = []
    files = sorted(MIGRATIONS_DIR.glob("*.sql"))
    if not files:
        raise RuntimeError(f"Не найдено ни одной миграции в {MIGRATIONS_DIR}")

    with psycopg.connect(settings().database_url) as conn:
        conn.execute(
            """
            create table if not exists schema_migrations (
                version    text primary key,
                applied_at timestamptz not null default now()
            )
            """
        )
        conn.commit()

        known = {
            row[0]
            for row in conn.execute("select version from schema_migrations").fetchall()
        }

        for path in files:
            version = path.stem
            if version in known:
                continue
            log.info("применяю миграцию %s", version)
            # Каждая миграция — своя транзакция: упавшая не оставит половину схемы.
            with conn.transaction():
                conn.execute(path.read_text(encoding="utf-8"))
                conn.execute(
                    "insert into schema_migrations (version) values (%s)", (version,)
                )
            applied.append(version)

    if applied:
        log.info("применено миграций: %s", ", ".join(applied))
    else:
        log.info("схема уже актуальна")
    return applied
