"""Проверки накатчика миграций на отдельных чистых базах."""

from __future__ import annotations

import os
import pathlib

import psycopg
import pytest

from .conftest import ADMIN_URL, create_database, drop_database

MIGRATIONS = pathlib.Path(__file__).resolve().parents[2] / "fmn" / "migrations"

pytestmark = pytest.mark.skipif(not ADMIN_URL, reason="TEST_DATABASE_URL не задан")


@pytest.fixture
def fresh_db(monkeypatch):
    name, url = create_database()
    monkeypatch.setenv("DATABASE_URL", url)
    from fmn import config

    config.reset_settings()
    yield url
    config.reset_settings()
    drop_database(name)


def test_fresh_database_gets_both_migrations_and_second_run_is_a_no_op(fresh_db):
    from fmn import db

    assert db.migrate() == ["0001_init", "0002_encryption"]
    assert db.migrate() == []

    with psycopg.connect(fresh_db) as conn:
        columns = {r[0] for r in conn.execute(
            "select column_name from information_schema.columns where table_name = 'items'"
        ).fetchall()}
    assert "payload" in columns
    assert not {"title", "body", "search", "recurrence"} & columns


def test_encryption_migration_refuses_to_touch_plaintext_data(fresh_db):
    """Если в базе уже лежат открытые данные, миграция останавливается и
    не меняет ничего — ни схему, ни данные."""
    from fmn import db

    with psycopg.connect(fresh_db, autocommit=True) as conn:
        conn.execute((MIGRATIONS / "0001_init.sql").read_text())
        conn.execute("""create table schema_migrations (
                          version text primary key, applied_at timestamptz not null default now())""")
        conn.execute("insert into schema_migrations (version) values ('0001_init')")
        user = conn.execute(
            "insert into users (login, password_hash) values ('old', 'x') returning id"
        ).fetchone()[0]
        conn.execute("insert into categories (user_id, name) values (%s, 'Магазин')", (user,))

    with pytest.raises(psycopg.errors.RaiseException) as caught:
        db.migrate()
    assert "до включения шифрования" in str(caught.value)

    with psycopg.connect(fresh_db) as conn:
        applied = [r[0] for r in conn.execute("select version from schema_migrations").fetchall()]
        name = conn.execute("select name from categories").fetchone()[0]
    assert applied == ["0001_init"]
    assert name == "Магазин"
