"""Интеграционные проверки: настоящий сервер, настоящая база, настоящие запросы.

Каждая проверка соответствует находке аудита или требованию к шифрованию —
номер находки указан в описании.
"""

from __future__ import annotations

import os
import shutil
import socket
import subprocess
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone

import pytest

from .helpers import PASSWORD, auth_headers, login

MARK_TITLE = "Маркер_заголовка_Иванов_БП_7731"
MARK_BODY = "Маркер_текста_совместимость_памяти_7731"
MARK_TAG = "Маркер_тега_клиент_7731"
MARK_CATEGORY = "Маркер_категории_магазин_7731"
MARKERS = [MARK_TITLE, MARK_BODY, MARK_TAG, MARK_CATEGORY]


def _deadline(hours: float) -> str:
    return (datetime.now(timezone.utc) + timedelta(hours=hours)).isoformat()


# ------------------------------------------------------------------ периметр

def test_health_reveals_only_status(client):
    """S9: проверка живости не называет версию."""
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


@pytest.mark.parametrize("path", ["/api/docs", "/api/openapi.json", "/redoc", "/docs", "/openapi.json"])
def test_api_description_is_hidden(client, path):
    """S5: описание API не отдаётся. /redoc в сентябре тоже был открыт — его
    FastAPI включает по умолчанию, и он не был выключен вместе с остальными."""
    assert client.get(path).status_code == 404


def test_oversized_request_is_refused(client, make_user):
    """S7: потолок размера запроса — и по заголовку, и по факту прочитанного."""
    make_user("oversize")
    headers = auth_headers(client, "oversize")
    big = "я" * (80 * 1024)  # больше 64 КиБ, заданных для проверок
    response = client.post("/api/v1/items", headers=headers, json={"title": "x", "body": big})
    assert response.status_code == 413

    def chunks():  # тело без Content-Length, кусками
        yield b'{"title": "x", "body": "'
        for _ in range(100):
            yield b"a" * 1024
        yield b'"}'

    response = client.post(
        "/api/v1/items",
        headers={**headers, "Content-Type": "application/json"},
        content=chunks(),
    )
    assert response.status_code == 413


# ----------------------------------------------------------------------- вход

def test_login_and_profile(client, make_user):
    make_user("arseny")
    response = login(client, "Arseny")  # логин без учёта регистра
    assert response.status_code == 200
    token = response.json()["token"]
    me = client.get("/api/v1/me", headers={"Authorization": f"Bearer {token}"})
    assert me.status_code == 200 and me.json()["login"] == "arseny"


def test_wrong_password_and_unknown_login_look_the_same(client_from, make_user):
    make_user("twins")
    c = client_from("198.51.100.20")
    wrong = login(c, "twins", "неверный-пароль-123")
    unknown = login(c, "нет-такого-логина", "неверный-пароль-123")
    assert wrong.status_code == unknown.status_code == 401
    assert wrong.json() == unknown.json()


def test_unknown_login_still_pays_for_the_hash(client_from, monkeypatch):
    """S2: для несуществующего логина хеш считается так же, как для настоящего."""
    from fmn.api import auth

    seen: list[str] = []
    real = auth.verify_password

    def spy(password, stored):
        seen.append(stored)
        return real(password, stored)

    monkeypatch.setattr(auth, "verify_password", spy)
    started = time.perf_counter()
    response = login(client_from("198.51.100.21"), "призрак", "любой-пароль-1234")
    elapsed = time.perf_counter() - started

    assert response.status_code == 401
    assert len(seen) == 1 and seen[0].startswith("scrypt$131072$8$1$")
    assert elapsed > 0.1, "ответ для несуществующего логина подозрительно быстрый"


def test_attacker_address_is_blocked_owner_is_not(client_from, make_user):
    """S3: блокируется адрес атакующего, а не чужой логин."""
    make_user("owner")
    attacker = client_from("203.0.113.66")
    for _ in range(3):
        assert login(attacker, "owner", "подбор-пароля-0000").status_code == 401
    blocked = login(attacker, "owner", PASSWORD)  # даже верный пароль с этого адреса — нет
    assert blocked.status_code == 429
    assert blocked.headers.get("Retry-After")

    owner = client_from("198.51.100.30")
    assert login(owner, "owner").status_code == 200


def test_spraying_many_logins_from_one_address_is_stopped(client_from):
    """S3: перебор по словарю логинов с одного адреса больше не бесконечен."""
    sprayer = client_from("203.0.113.77")
    statuses = [login(sprayer, f"логин-{n}", "пароль-из-словаря").status_code for n in range(6)]
    assert statuses == [401] * 6
    assert login(sprayer, "логин-новый", "пароль-из-словаря").status_code == 429


def test_successful_login_resets_typo_counter(client_from, make_user):
    make_user("typo")
    c = client_from("198.51.100.40")
    for _ in range(2):
        assert login(c, "typo", "опечатка-в-пароле").status_code == 401
    assert login(c, "typo").status_code == 200
    for _ in range(2):
        assert login(c, "typo", "опечатка-в-пароле").status_code == 401
    assert login(c, "typo").status_code == 200  # не 429: счёт начался заново


def test_login_attempts_do_not_store_the_login(client_from, sql):
    """В поле логина иногда вводят пароль — открытым текстом он не сохраняется."""
    login(client_from("198.51.100.50"), "это-пароль-по-ошибке", "что-то")
    columns = {r["column_name"] for r in sql.execute(
        "select column_name from information_schema.columns where table_name = 'login_attempts'"
    ).fetchall()}
    assert "login" not in columns and "login_hmac" in columns
    rows = sql.execute("select login_hmac::text as v from login_attempts").fetchall()
    assert not any("это-пароль-по-ошибке" in r["v"] for r in rows)


def test_old_password_hash_is_upgraded_on_login(client, make_user, sql):
    """S1: хеш со старыми параметрами пересчитывается при первом входе."""
    import base64
    import hashlib

    make_user("legacy")
    salt = os.urandom(16)
    digest = hashlib.scrypt(PASSWORD.encode(), salt=salt, n=2**14, r=8, p=1, dklen=32,
                            maxmem=64 * 1024 * 1024)
    b64 = lambda raw: base64.urlsafe_b64encode(raw).decode().rstrip("=")  # noqa: E731
    sql.execute("update users set password_hash = %s where login = 'legacy'",
                (f"scrypt$16384$8$1${b64(salt)}${b64(digest)}",))

    assert login(client, "legacy").status_code == 200
    stored = sql.execute("select password_hash from users where login = 'legacy'").fetchone()["password_hash"]
    assert stored.startswith("scrypt$131072$8$1$")
    assert login(client, "legacy").status_code == 200


# --------------------------------------------------------------- устройства

def test_expired_token_is_rejected(client, make_user, sql):
    """S8: у токена есть срок жизни."""
    make_user("expiry")
    headers = auth_headers(client, "expiry")
    assert client.get("/api/v1/me", headers=headers).status_code == 200
    sql.execute("""
        update devices set expires_at = now() - interval '1 second'
         where user_id = (select id from users where login = 'expiry')
    """)
    assert client.get("/api/v1/me", headers=headers).status_code == 401


def test_token_is_renewed_while_used(client, make_user, sql):
    make_user("renew")
    headers = auth_headers(client, "renew")
    sql.execute("""
        update devices set expires_at = now() + interval '1 day',
                           last_seen_at = now() - interval '1 hour'
         where user_id = (select id from users where login = 'renew')
    """)
    assert client.get("/api/v1/me", headers=headers).status_code == 200
    left = sql.execute("""
        select extract(epoch from expires_at - now()) / 86400 as days
          from devices where user_id = (select id from users where login = 'renew')
    """).fetchone()["days"]
    assert left > 80


def test_password_change_signs_out_all_devices(client, make_user):
    """S8: смена пароля выкидывает все вошедшие устройства."""
    from fmn import cli

    make_user("rotate")
    phone = auth_headers(client, "rotate")
    laptop = auth_headers(client, "rotate")
    cli.main(["passwd", "rotate", "--password", "новый-длинный-пароль-2"])
    assert client.get("/api/v1/me", headers=phone).status_code == 401
    assert client.get("/api/v1/me", headers=laptop).status_code == 401
    assert login(client, "rotate", "новый-длинный-пароль-2").status_code == 200


# --------------------------------------------------------------- шифрование

def test_content_is_encrypted_at_rest(client, make_user, database):
    """Главное требование: в дампе базы нет ни заголовков, ни текстов, ни тегов,
    ни названий категорий — только шифротекст. Владельцу же всё отдаётся как есть."""
    make_user("secret")
    headers = auth_headers(client, "secret")

    category = client.post("/api/v1/categories", headers=headers, json={"name": MARK_CATEGORY})
    assert category.status_code == 201
    # Стартовых категорий больше нет (их заводят в приложении) — заводим сами.
    for name in ("Основная работа", "ВПН"):
        assert client.post("/api/v1/categories", headers=headers, json={"name": name}).status_code == 201
    created = client.post("/api/v1/items", headers=headers, json={
        "title": MARK_TITLE, "body": MARK_BODY, "deadline_at": _deadline(5),
        "tags": [MARK_TAG, "ПК"], "category_ids": [category.json()["id"]],
    })
    assert created.status_code == 201, created.text

    item = client.get(f"/api/v1/items/{created.json()['id']}", headers=headers).json()
    assert item["title"] == MARK_TITLE and item["body"] == MARK_BODY
    assert sorted(item["tags"]) == sorted([MARK_TAG, "ПК"])
    names = [c["name"] for c in client.get("/api/v1/categories", headers=headers).json()]
    assert MARK_CATEGORY in names and "Основная работа" in names

    pg_dump = shutil.which("pg_dump") or "/usr/lib/postgresql/16/bin/pg_dump"
    dump = subprocess.run([pg_dump, "--data-only", database], capture_output=True, check=True).stdout
    assert len(dump) > 1000
    for marker in MARKERS + ["Основная работа", "ВПН"]:
        assert marker.encode() not in dump, f"в дампе базы найден открытый текст: {marker}"


def test_tampered_record_is_refused_not_misread(client, make_user, sql):
    """Подмена шифротекста в базе обнаруживается: переставленный заголовок
    одной задачи не прочитается как заголовок другой."""
    make_user("tamper")
    headers = auth_headers(client, "tamper")
    first = client.post("/api/v1/items", headers=headers, json={"title": "первая"}).json()
    second = client.post("/api/v1/items", headers=headers, json={"title": "вторая"}).json()

    sql.execute("""
        update items set payload = (select payload from items where id = %s) where id = %s
    """, (first["id"], second["id"]))

    response = client.get(f"/api/v1/items/{second['id']}", headers=headers)
    assert response.status_code == 500
    assert "целостности" in response.json()["detail"]
    assert "первая" not in response.text


def test_tags_and_categories_ignore_case(client, make_user):
    make_user("cases")
    headers = auth_headers(client, "cases")
    item = client.post("/api/v1/items", headers=headers,
                       json={"title": "x", "tags": ["ПК", "пк", " ПК "]}).json()
    assert item["tags"] == ["ПК"]
    assert client.post("/api/v1/categories", headers=headers, json={"name": "Магазин"}).status_code == 201
    assert client.post("/api/v1/categories", headers=headers, json={"name": "магазин"}).status_code == 409
    filtered = client.get("/api/v1/items", headers=headers, params={"view": "all", "tag": "пк"}).json()
    assert [i["id"] for i in filtered["items"]] == [item["id"]]


def test_wrong_master_key_is_refused_with_a_clear_message(client, make_user):
    from fmn import db, keys
    from fmn.crypto import MasterKey, MasterKeyError

    make_user("keycheck")
    right = keys.master_key()
    try:
        keys.use_master_key(MasterKey.generate())
        with db.connection() as conn, pytest.raises(MasterKeyError) as caught:
            keys.check_master_key(conn)
        assert right.fingerprint_hex in str(caught.value)
    finally:
        keys.use_master_key(right)


def test_master_key_rotation(client, make_user, workdir, master_key_file):
    """Смена мастер-ключа: ключи пользователей переобёрнуты, данные читаются."""
    from fmn import cli, db, keys
    from fmn.crypto import MasterKey, MasterKeyError

    make_user("rotation")
    headers = auth_headers(client, "rotation")
    created = client.post("/api/v1/items", headers=headers, json={"title": "до смены ключа"}).json()

    old = keys.master_key()
    new = MasterKey.generate()
    new_file = workdir / "master.new"
    new_file.write_text(new.encoded())
    try:
        cli.main(["rotate-master-key", str(master_key_file), str(new_file)])
        keys.use_master_key(new)
        assert client.get(f"/api/v1/items/{created['id']}", headers=headers).json()["title"] == "до смены ключа"
        keys.use_master_key(old)
        with db.connection() as conn, pytest.raises(MasterKeyError):
            keys.check_master_key(conn)
    finally:
        keys.use_master_key(new)
        cli.main(["rotate-master-key", str(new_file), str(master_key_file)])
        keys.use_master_key(old)
    assert client.get(f"/api/v1/items/{created['id']}", headers=headers).status_code == 200


# ---------------------------------------------------------- изоляция данных

def test_parent_must_belong_to_the_same_user(client, make_user):
    """S4: подвесить подзадачу к чужой задаче нельзя."""
    make_user("alice")
    make_user("mallory")
    alice = auth_headers(client, "alice")
    mallory = auth_headers(client, "mallory")

    parent = client.post("/api/v1/items", headers=alice, json={"title": "задача Алисы"}).json()
    attempt = client.post("/api/v1/items", headers=mallory,
                          json={"title": "внедрение", "parent_id": parent["id"]})
    assert attempt.status_code == 404
    assert client.get(f"/api/v1/items/{parent['id']}", headers=mallory).status_code == 404

    own = client.post("/api/v1/items", headers=alice, json={"title": "подзадача", "parent_id": parent["id"]})
    assert own.status_code == 201


def test_subtask_cannot_have_its_own_deadline(client, make_user):
    make_user("subtask")
    headers = auth_headers(client, "subtask")
    parent = client.post("/api/v1/items", headers=headers,
                         json={"title": "родитель", "deadline_at": _deadline(10)}).json()
    response = client.post("/api/v1/items", headers=headers, json={
        "title": "подзадача", "parent_id": parent["id"], "deadline_at": _deadline(2)})
    assert response.status_code == 422
    child = client.post("/api/v1/items", headers=headers,
                        json={"title": "подзадача", "parent_id": parent["id"]}).json()
    patched = client.patch(f"/api/v1/items/{child['id']}", headers=headers,
                           json={"deadline_at": _deadline(2)})
    assert patched.status_code == 422


def test_duplicate_id_is_a_clean_conflict(client, make_user):
    """S10: занятый id — понятный 409, а не ошибка базы, и одинаково для своей и чужой записи."""
    make_user("dup1")
    make_user("dup2")
    first = auth_headers(client, "dup1")
    second = auth_headers(client, "dup2")
    item_id = str(uuid.uuid4())
    assert client.post("/api/v1/items", headers=first, json={"id": item_id, "title": "a"}).status_code == 201
    own = client.post("/api/v1/items", headers=first, json={"id": item_id, "title": "b"})
    foreign = client.post("/api/v1/items", headers=second, json={"id": item_id, "title": "c"})
    assert own.status_code == foreign.status_code == 409
    assert own.json() == foreign.json()


# ------------------------------------------------------------------ поведение

def test_note_gets_default_reminders_when_it_becomes_a_task(client, make_user):
    make_user("note")
    headers = auth_headers(client, "note")
    note = client.post("/api/v1/items", headers=headers, json={"title": "мысль"}).json()
    assert note["reminders"] == []
    task = client.patch(f"/api/v1/items/{note['id']}", headers=headers,
                        json={"deadline_at": _deadline(3)}).json()
    assert task["reminders"] == [60, 15, 0]
    back = client.patch(f"/api/v1/items/{note['id']}", headers=headers,
                        json={"clear_deadline": True}).json()
    assert back["reminders"] == [] and back["deadline_at"] is None


def test_edit_keeps_untouched_fields_and_bumps_revision(client, make_user):
    make_user("edit")
    headers = auth_headers(client, "edit")
    item = client.post("/api/v1/items", headers=headers,
                       json={"title": "старый", "body": "текст остаётся"}).json()
    edited = client.patch(f"/api/v1/items/{item['id']}", headers=headers,
                          json={"title": "новый", "status": "done"}).json()
    assert edited["title"] == "новый" and edited["body"] == "текст остаётся"
    assert edited["status"] == "done" and edited["completed_at"] is not None
    assert edited["rev"] == item["rev"] + 1


def test_cli_key_info(client, capsys):
    from fmn import cli

    cli.main(["key-info"])
    out = capsys.readouterr().out
    assert "отпечатком" in out and "подходит" in out and "НЕ подходит" not in out


# ------------------------------------------------- доверие заголовкам прокси

def _free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@pytest.mark.parametrize("trusted, expected", [
    ("10.9.9.9", "127.0.0.1"),          # чужой заголовок проигнорирован
    ("127.0.0.1", "198.51.100.99"),     # заголовок от доверенного прокси принят
])
def test_forwarded_header_is_trusted_only_from_the_proxy(app, database, master_key_file, sql,
                                                         trusted, expected):
    """S6: настоящий uvicorn, как в контейнере. Подделать свой адрес заголовком
    X-Forwarded-For может только тот, кому разрешено, — то есть Caddy."""
    import httpx

    port = _free_port()
    env = {**os.environ, "DATABASE_URL": database, "MASTER_KEY_FILE": str(master_key_file),
           "FORWARDED_ALLOW_IPS": trusted}
    server = subprocess.Popen(
        [sys.executable, "-m", "uvicorn", "fmn.main:app", "--host", "127.0.0.1",
         "--port", str(port), "--proxy-headers"],
        env=env, cwd=os.path.dirname(os.path.dirname(os.path.dirname(__file__))),
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    )
    try:
        for _ in range(100):
            try:
                if httpx.get(f"http://127.0.0.1:{port}/health", timeout=1).status_code == 200:
                    break
            except httpx.TransportError:
                time.sleep(0.1)
        marker = f"proxy-{uuid.uuid4().hex[:8]}"
        httpx.post(f"http://127.0.0.1:{port}/api/v1/auth/login",
                   headers={"X-Forwarded-For": "198.51.100.99"},
                   json={"login": marker, "password": "x" * 12}, timeout=10)
        from fmn import keys
        row = sql.execute(
            "select host(ip) as ip from login_attempts where login_hmac = %s",
            (keys.login_fingerprint(marker),),
        ).fetchone()
        assert row is not None and row["ip"] == expected
    finally:
        server.terminate()
        server.wait(timeout=10)
