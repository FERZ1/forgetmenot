"""Вход, регистрация, выход, свой профиль и список устройств."""

from __future__ import annotations

import ipaddress
import logging
import re
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, status

from ..config import settings
from ..db import connection
from ..keys import data_key, login_fingerprint
from ..schemas import DeviceOut, LoginRequest, LoginResponse, RegisterRequest, UserOut, UserPatch
from ..security import (
    HashingBusy,
    MIN_PASSWORD_LEN,
    WeakPassword,
    check_policy,
    dummy_hash,
    hash_password,
    needs_rehash,
    new_device_token,
    verify_password,
)
from .deps import Caller, current_caller

log = logging.getLogger("fmn.auth")

router = APIRouter(tags=["Вход и устройства"])

BAD_CREDENTIALS = HTTPException(
    status_code=status.HTTP_401_UNAUTHORIZED,
    detail="Неверный логин или пароль",
)

HASHING_BUSY = HTTPException(
    status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
    detail="Сервер сейчас проверяет другие попытки входа. Повторите через несколько секунд.",
    headers={"Retry-After": "5"},
)

# Логин при регистрации из приложения: латиница, цифры, точка, дефис и
# подчёркивание, от 3 до 32 символов, первый — буква или цифра. Только ASCII:
# сравнение без учёта регистра (lower) у кириллицы зависит от настроек базы.
LOGIN_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{2,31}")


def _client_ip(request: Request) -> str | None:
    """Адрес клиента. Чему верить в заголовках прокси, решает uvicorn по
    FORWARDED_ALLOW_IPS — здесь адрес уже проверенный."""
    host = request.client.host if request.client else None
    if not host:
        return None
    try:
        return str(ipaddress.ip_address(host))
    except ValueError:
        return None


def _mask(login: str) -> str:
    """Логин для журнала: достаточно, чтобы узнать свой, и мало, если там пароль."""
    login = login.strip()
    return f"{login[:2]}…" if len(login) > 2 else "…"


def _recent_failures(conn, login_fp: str, ip: str | None) -> tuple[int, int]:
    """Неудачи по паре «логин + адрес» и по адресу вообще за окно.

    Счёт по паре сбрасывается успешным входом с того же адреса: несколько
    опечаток перед удачным входом не должны копиться дальше.
    """
    window = settings().login_window_minutes
    if ip is None:
        row = conn.execute(
            """
            select count(*) as pair, 0 as by_ip
              from login_attempts
             where login_hmac = %s and not ok
               and at > now() - make_interval(mins => %s)
               and at > coalesce(
                     (select max(at) from login_attempts where login_hmac = %s and ok),
                     '-infinity')
            """,
            (login_fp, window, login_fp),
        ).fetchone()
    else:
        row = conn.execute(
            """
            select count(*) filter (
                     where login_hmac = %s
                       and at > coalesce(
                             (select max(at) from login_attempts
                               where login_hmac = %s and ip = %s and ok),
                             '-infinity')
                   ) as pair,
                   count(*) as by_ip
              from login_attempts
             where ip = %s and not ok
               and at > now() - make_interval(mins => %s)
            """,
            (login_fp, login_fp, ip, ip, window),
        ).fetchone()
    return row["pair"], row["by_ip"]


@router.post("/auth/login", response_model=LoginResponse, summary="Войти с устройства")
def login(body: LoginRequest, request: Request) -> LoginResponse:
    cfg = settings()
    ip = _client_ip(request)
    login_fp = login_fingerprint(body.login)

    # 1. Ограничение перебора. Блокируется адрес атакующего, а не чужой логин:
    #    владелец, входящий с другого адреса, этого не заметит.
    with connection() as conn:
        pair, by_ip = _recent_failures(conn, login_fp, ip)
        if pair >= cfg.login_max_failures or by_ip >= cfg.login_max_failures_per_ip:
            raise HTTPException(
                status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                detail=f"Слишком много неудачных попыток. Подождите {cfg.login_window_minutes} минут.",
                headers={"Retry-After": str(cfg.login_window_minutes * 60)},
            )

        user = conn.execute(
            """
            select id, login, password_hash, display_name, lang, timezone,
                   quiet_enabled, quiet_from, quiet_to
              from users
             where lower(login) = lower(%s) and disabled_at is null
            """,
            (body.login,),
        ).fetchone()

    # 2. Хеш считается всегда — для несуществующего логина по фиктивному значению
    #    той же стоимости. Иначе по времени ответа видно, какие логины существуют.
    #    Соединение с базой на это время отпущено: проверка длится треть секунды.
    try:
        password_ok = verify_password(body.password, user["password_hash"] if user else dummy_hash())
    except HashingBusy:
        raise HASHING_BUSY
    ok = user is not None and password_ok

    # 3. Попытка записывается в собственной транзакции, которая закрывается ДО
    #    ответа об ошибке. Исключение внутри блока соединения откатывает его —
    #    и в сентябрьском коде именно так откатывалась каждая неудачная попытка:
    #    счётчик перебора всегда видел ноль, и ограничение не работало вовсе.
    with connection() as conn:
        conn.execute(
            "insert into login_attempts (login_hmac, ip, ok) values (%s, %s, %s)",
            (login_fp, ip, ok),
        )

    if not ok:
        log.warning("неудачный вход: логин %s, адрес %s", _mask(body.login), ip)
        raise BAD_CREDENTIALS

    # 4. Выпуск токена.
    with connection() as conn:
        # Хеш со старыми параметрами пересчитывается при входе — единственный
        # момент, когда у сервера в руках сам пароль.
        if needs_rehash(user["password_hash"]) and len(body.password) >= MIN_PASSWORD_LEN:
            try:
                conn.execute(
                    "update users set password_hash = %s where id = %s",
                    (hash_password(body.password, enforce_policy=False), user["id"]),
                )
                log.info("хеш пароля пересчитан с текущими параметрами")
            except HashingBusy:
                log.info("пересчёт хеша отложен до следующего входа: сервер занят")

        token, device_id = _issue_device(conn, user["id"], body.device_name or body.platform, body.platform)

    return LoginResponse(
        token=token,
        device_id=device_id,
        user=UserOut(**{k: user[k] for k in UserOut.model_fields}),
    )


def _issue_device(conn, user_id: UUID, name: str, platform: str) -> tuple[str, UUID]:
    """Новое устройство и его токен. Клиенту токен отдаётся один раз, в базе — только хеш."""
    token, digest = new_device_token()
    device = conn.execute(
        """
        insert into devices (user_id, name, platform, token_hash, last_seen_at, expires_at)
             values (%s, %s, %s, %s, now(), now() + make_interval(days => %s))
          returning id
        """,
        (user_id, name, platform, digest, settings().token_ttl_days),
    ).fetchone()
    return token, device["id"]


@router.post(
    "/auth/register",
    response_model=LoginResponse,
    status_code=status.HTTP_201_CREATED,
    summary="Зарегистрироваться с устройства",
)
def register(body: RegisterRequest, request: Request) -> LoginResponse:
    """Новый пользователь прямо из приложения: логин и пароль, без писем.

    Устройство сразу входит — ответ такой же, как у входа. Пароль сбросить
    можно только на сервере (python -m fmn.cli passwd), подтверждений по почте
    нет. Выключается переменной REGISTRATION_OPEN=0.
    """
    cfg = settings()
    if not cfg.registration_open:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Регистрация на этом сервере закрыта. Пользователя заводит владелец сервера.",
        )

    login = body.login.strip()
    if not LOGIN_RE.fullmatch(login):
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="Логин — от 3 до 32 символов: латинские буквы, цифры, точка, дефис и подчёркивание; "
            "начинается с буквы или цифры.",
        )
    try:
        check_policy(body.password)
    except WeakPassword as exc:
        text = str(exc)
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_CONTENT, detail=f"{text[:1].upper()}{text[1:]}.")

    # Частота с одного адреса: аккаунты не заводятся скриптом сотнями.
    ip = _client_ip(request)
    with connection() as conn:
        recent = conn.execute(
            """
            select count(*) as n from registration_attempts
             where ip is not distinct from %s and at > now() - interval '1 hour'
            """,
            (ip,),
        ).fetchone()["n"]
    if recent >= cfg.registration_attempts_per_hour:
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail="Слишком много регистраций с этого адреса. Повторите через час.",
            headers={"Retry-After": "3600"},
        )

    try:
        digest = hash_password(body.password)
    except HashingBusy:
        raise HASHING_BUSY

    # Логин уникален без учёта регистра (индекс на lower(login)): занятый —
    # пустой ответ вставки, без гонки между проверкой и вставкой.
    with connection() as conn:
        user = conn.execute(
            """
            insert into users (login, password_hash, display_name, timezone)
                 values (%s, %s, %s, %s)
            on conflict do nothing
              returning id, login, display_name, lang, timezone, quiet_enabled, quiet_from, quiet_to
            """,
            (login, digest, login, cfg.default_timezone),
        ).fetchone()
        if user is not None:
            data_key(conn, user["id"])
            token, device_id = _issue_device(conn, user["id"], body.device_name or body.platform, body.platform)

    # Попытка — в своей транзакции, до ответа об ошибке (см. находку S12 в docs/security.md).
    with connection() as conn:
        conn.execute("insert into registration_attempts (ip, ok) values (%s, %s)", (ip, user is not None))

    if user is None:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Такой логин уже занят.")

    log.info("зарегистрирован пользователь %s с адреса %s", login, ip)
    return LoginResponse(
        token=token,
        device_id=device_id,
        user=UserOut(**{k: user[k] for k in UserOut.model_fields}),
    )


@router.post("/auth/logout", status_code=status.HTTP_204_NO_CONTENT, summary="Выйти на этом устройстве")
def logout(caller: Caller = Depends(current_caller)) -> None:
    with connection() as conn:
        conn.execute("update devices set revoked_at = now() where id = %s", (caller.device_id,))


@router.get("/me", response_model=UserOut, summary="Свой профиль")
def me(caller: Caller = Depends(current_caller)) -> UserOut:
    with connection() as conn:
        row = conn.execute(
            """
            select id, login, display_name, lang, timezone,
                   quiet_enabled, quiet_from, quiet_to
              from users where id = %s
            """,
            (caller.user_id,),
        ).fetchone()
    return UserOut(**row)


@router.patch("/me", response_model=UserOut, summary="Изменить свои настройки")
def update_me(body: UserPatch, caller: Caller = Depends(current_caller)) -> UserOut:
    fields = body.model_dump(exclude_none=True)
    if not fields:
        return me(caller)

    # Имена колонок берутся из модели UserPatch, а не из запроса: в SQL попадают
    # только заранее известные поля, значения — параметрами.
    assignments = ", ".join(f"{name} = %s" for name in fields)
    values = list(fields.values()) + [caller.user_id]

    with connection() as conn:
        row = conn.execute(
            f"""
            update users set {assignments}
             where id = %s
         returning id, login, display_name, lang, timezone,
                   quiet_enabled, quiet_from, quiet_to
            """,
            values,
        ).fetchone()
    return UserOut(**row)


@router.get("/devices", response_model=list[DeviceOut], summary="Мои устройства")
def list_devices(caller: Caller = Depends(current_caller)) -> list[DeviceOut]:
    with connection() as conn:
        rows = conn.execute(
            """
            select id, name, platform, created_at, last_seen_at, expires_at
              from devices
             where user_id = %s and revoked_at is null and expires_at > now()
             order by last_seen_at desc nulls last, created_at desc
            """,
            (caller.user_id,),
        ).fetchall()
    return [DeviceOut(**row, current=row["id"] == caller.device_id) for row in rows]


@router.delete("/devices/{device_id}", status_code=status.HTTP_204_NO_CONTENT,
               summary="Отключить устройство")
def revoke_device(device_id: UUID, caller: Caller = Depends(current_caller)) -> None:
    with connection() as conn:
        row = conn.execute(
            """
            update devices set revoked_at = now()
             where id = %s and user_id = %s and revoked_at is null
         returning id
            """,
            (device_id, caller.user_id),
        ).fetchone()
    if row is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Устройство не найдено")
