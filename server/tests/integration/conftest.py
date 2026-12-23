"""Общая обвязка интеграционных проверок: отдельная база, ключ, клиент.

Нужен PostgreSQL. Адрес служебного подключения задаётся переменной
TEST_DATABASE_URL (например postgresql://postgres@127.0.0.1:5432/postgres):
под каждый прогон создаётся своя чистая база и удаляется в конце.
Без этой переменной проверки пропускаются.
"""

from __future__ import annotations

import os
import secrets
import shutil
import stat
import tempfile
from pathlib import Path

import pytest

ADMIN_URL = os.environ.get("TEST_DATABASE_URL")

pytestmark = pytest.mark.skipif(not ADMIN_URL, reason="TEST_DATABASE_URL не задан")

from .helpers import PASSWORD


def _db_url(name: str) -> str:
    base, _, _ = ADMIN_URL.rpartition("/")
    return f"{base}/{name}"


def create_database() -> tuple[str, str]:
    import psycopg

    name = f"fmn_it_{secrets.token_hex(4)}"
    with psycopg.connect(ADMIN_URL, autocommit=True) as conn:
        conn.execute(f'create database "{name}"')
    return name, _db_url(name)


def drop_database(name: str) -> None:
    import psycopg

    with psycopg.connect(ADMIN_URL, autocommit=True) as conn:
        conn.execute(f'drop database if exists "{name}" with (force)')


@pytest.fixture(scope="session")
def workdir():
    path = Path(tempfile.mkdtemp(prefix="fmn-it-"))
    yield path
    shutil.rmtree(path, ignore_errors=True)


@pytest.fixture(scope="session")
def master_key_file(workdir):
    if not ADMIN_URL:
        pytest.skip("TEST_DATABASE_URL не задан")
    from fmn.crypto import MasterKey

    path = workdir / "master.key"
    path.write_text(MasterKey.generate().encoded() + "\n")
    path.chmod(stat.S_IRUSR)
    return path


@pytest.fixture(scope="session")
def database(master_key_file):
    name, url = create_database()
    yield url
    try:
        from fmn import db

        if db._pool is not None:
            db._pool.close()
    finally:
        drop_database(name)


@pytest.fixture(scope="session")
def attachments_dir(workdir):
    path = workdir / "attachments"
    path.mkdir()
    return path


@pytest.fixture(scope="session")
def releases_dir(workdir):
    path = workdir / "releases"
    path.mkdir()
    return path


@pytest.fixture(scope="session")
def app(database, master_key_file, attachments_dir, releases_dir):
    # Настройки читаются один раз за процесс — поэтому окружение задаётся до
    # первого импорта приложения. Пороги занижены, чтобы проверки шли быстро.
    os.environ.update({
        "DATABASE_URL": database,
        "MASTER_KEY_FILE": str(master_key_file),
        "LOGIN_MAX_FAILURES": "3",
        "LOGIN_MAX_FAILURES_PER_IP": "6",
        "REGISTRATION_ATTEMPTS_PER_HOUR": "3",
        "MAX_REQUEST_BYTES": str(64 * 1024),
        "MAX_ATTACHMENT_BYTES": str(300 * 1024),
        "ATTACHMENTS_DIR": str(attachments_dir),
        "RELEASES_DIR": str(releases_dir),
        "MAX_RELEASE_MB": "1",
        "EXPOSE_API_DOCS": "0",
    })
    from fmn import config, keys

    config.reset_settings()
    keys.use_master_key(None)

    from fmn.main import app as application

    return application


@pytest.fixture(scope="session")
def client(app):
    from fastapi.testclient import TestClient

    # Вход в контекст запускает старт приложения целиком: проверку ключа,
    # ожидание базы, миграции, проверку ключа на базе.
    with TestClient(app, client=("192.0.2.1", 50000)) as test_client:
        yield test_client


@pytest.fixture
def client_from(app, client):
    """Клиент с заданного адреса — для проверок ограничения перебора."""
    from fastapi.testclient import TestClient

    def make(ip: str):
        return TestClient(app, client=(ip, 50000))

    return make


@pytest.fixture(scope="session")
def make_user(client):
    from fmn import cli

    def make(login: str, password: str = PASSWORD) -> str:
        cli.main(["create-user", login, "--password", password])
        return login

    return make


@pytest.fixture
def sql(database):
    """Прямой доступ к базе — посмотреть, что лежит на диске на самом деле."""
    import psycopg
    from psycopg.rows import dict_row

    with psycopg.connect(database, row_factory=dict_row, autocommit=True) as conn:
        yield conn
