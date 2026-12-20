"""Регистрация из приложения (0.5.1) на живом PostgreSQL."""

from __future__ import annotations

import os
import uuid

import pytest

from .helpers import PASSWORD, login
from .test_sync import change, new_item, sync


def register(test_client, login_name: str, password: str = PASSWORD, device: str = "Ноутбук"):
    return test_client.post(
        "/api/v1/auth/register",
        json={"login": login_name, "password": password, "device_name": device, "platform": "windows"},
    )


def fresh(prefix: str = "new") -> str:
    return f"{prefix}{uuid.uuid4().hex[:8]}"


def test_registered_device_is_signed_in_and_can_sync(client_from, sql):
    c = client_from("198.51.100.101")
    name = fresh("Reg.")
    response = register(c, name)
    assert response.status_code == 201, response.text
    body = response.json()
    assert body["user"]["login"] == name
    headers = {"Authorization": f"Bearer {body['token']}"}

    # Профиль, устройство с тем именем, что прислали, и ключ данных — сразу.
    assert c.get("/api/v1/me", headers=headers).json()["login"] == name
    assert [d["name"] for d in c.get("/api/v1/devices", headers=headers).json()] == ["Ноутбук"]
    row = sql.execute("select dek_wrapped is not null as has_key from users where login = %s", (name,)).fetchone()
    assert row["has_key"]

    # Записи шифруются ключом нового пользователя и доходят до второго устройства.
    item = new_item(title="Первая запись")
    assert sync(c, headers, changes=[change(item)])["results"][0]["result"] == "ok"
    second = login(client_from("198.51.100.102"), name, device="Телефон")
    assert second.status_code == 200
    other = {"Authorization": f"Bearer {second.json()['token']}"}
    titles = [it["title"] for it in sync(c, other)["items"]]
    assert titles == ["Первая запись"]


def test_taken_login_is_refused_without_regard_to_case(client_from, make_user):
    taken = fresh("Taken")
    make_user(taken)
    c = client_from("198.51.100.103")
    assert register(c, taken.lower()).status_code == 409
    assert register(client_from("198.51.100.104"), taken.upper()).status_code == 409
    # Пароль прежнего владельца не тронут.
    assert login(client_from("198.51.100.105"), taken).status_code == 200


@pytest.mark.parametrize("bad", ["ab", "имя-по-русски", "с пробелом", ".точка", "a" * 33, "a/b"])
def test_login_rules(client_from, bad):
    response = register(client_from("198.51.100.106"), bad)
    assert response.status_code == 422
    assert "Логин" in response.json()["detail"]


def test_weak_password_is_refused_with_a_clear_reason(client_from):
    response = register(client_from("198.51.100.107"), fresh(), password="короткий")
    assert response.status_code == 422
    assert response.json()["detail"] == "Пароль короче 12 символов."


def test_registrations_from_one_address_are_limited(client_from, make_user):
    """Скрипт не заведёт аккаунты сотнями: с одного адреса — не больше трёх попыток в час
    (в проверках порог занижен), с другого адреса регистрироваться можно."""
    taken = fresh("busy")
    make_user(taken)
    bot = client_from("203.0.113.120")
    assert register(bot, fresh()).status_code == 201
    assert register(bot, taken).status_code == 409  # занятый логин — тоже попытка
    assert register(bot, fresh()).status_code == 201
    blocked = register(bot, fresh())
    assert blocked.status_code == 429
    assert blocked.headers.get("Retry-After") == "3600"
    assert register(client_from("198.51.100.108"), fresh()).status_code == 201


def test_attempts_store_no_login(client_from, sql):
    register(client_from("198.51.100.109"), fresh("secret"))
    columns = {r["column_name"] for r in sql.execute(
        "select column_name from information_schema.columns where table_name = 'registration_attempts'"
    ).fetchall()}
    assert columns == {"id", "ip", "ok", "at"}


def test_registration_can_be_closed(client_from):
    from fmn import config

    os.environ["REGISTRATION_OPEN"] = "0"
    config.reset_settings()
    try:
        response = register(client_from("198.51.100.110"), fresh())
        assert response.status_code == 403
        assert "закрыта" in response.json()["detail"]
    finally:
        del os.environ["REGISTRATION_OPEN"]
        config.reset_settings()
    assert register(client_from("198.51.100.110"), fresh()).status_code == 201


def test_disabled_user_loses_access_and_can_be_enabled(client_from, capsys):
    from fmn import cli

    name = fresh("stranger")
    c = client_from("198.51.100.111")
    token = register(c, name).json()["token"]
    headers = {"Authorization": f"Bearer {token}"}
    assert c.get("/api/v1/me", headers=headers).status_code == 200

    cli.main(["disable-user", name])
    assert "отключён" in capsys.readouterr().out
    assert c.get("/api/v1/me", headers=headers).status_code == 401
    assert login(c, name).status_code == 401
    # Логин остаётся за ним: тем же именем заново не зарегистрироваться.
    assert register(client_from("198.51.100.112"), name).status_code == 409

    cli.main(["enable-user", name])
    assert login(c, name).status_code == 200
    with pytest.raises(SystemExit):
        cli.main(["disable-user", fresh("nobody")])


def test_housekeeping_forgets_old_attempts(client, sql):
    from fmn import cli

    sql.execute("insert into registration_attempts (ip, ok, at) values ('192.0.2.200', true, now() - interval '2 days')")
    cli.main(["housekeeping"])
    left = sql.execute("select count(*) as n from registration_attempts where ip = '192.0.2.200'").fetchone()["n"]
    assert left == 0
