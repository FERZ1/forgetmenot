"""Вход, выход, свой профиль и список устройств."""

from __future__ import annotations

import logging
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, status

from ..config import settings
from ..db import connection
from ..schemas import (
    DeviceOut,
    LoginRequest,
    LoginResponse,
    UserOut,
    UserPatch,
)
from ..security import hash_token, new_device_token, verify_password
from .deps import Caller, current_caller

log = logging.getLogger("fmn.auth")

router = APIRouter(tags=["Вход и устройства"])

BAD_CREDENTIALS = HTTPException(
    status_code=status.HTTP_401_UNAUTHORIZED,
    detail="Неверный логин или пароль",
)


def _too_many_failures(conn, login: str) -> bool:
    cfg = settings()
    row = conn.execute(
        """
        select count(*) as failures
          from login_attempts
         where lower(login) = lower(%s)
           and ok = false
           and at > now() - make_interval(mins => %s)
        """,
        (login, cfg.login_window_minutes),
    ).fetchone()
    return row["failures"] >= cfg.login_max_failures


@router.post("/auth/login", response_model=LoginResponse, summary="Войти с устройства")
def login(body: LoginRequest, request: Request) -> LoginResponse:
    ip = request.client.host if request.client else None

    with connection() as conn:
        if _too_many_failures(conn, body.login):
            cfg = settings()
            raise HTTPException(
                status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                detail=(
                    f"Слишком много неудачных попыток. "
                    f"Подождите {cfg.login_window_minutes} минут."
                ),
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

        ok = bool(user) and verify_password(body.password, user["password_hash"])

        conn.execute(
            "insert into login_attempts (login, ip, ok) values (%s, %s, %s)",
            (body.login, ip, ok),
        )

        if not ok:
            log.warning("неудачный вход для %r с адреса %s", body.login, ip)
            raise BAD_CREDENTIALS

        token, digest = new_device_token()
        device = conn.execute(
            """
            insert into devices (user_id, name, platform, token_hash, last_seen_at)
                 values (%s, %s, %s, %s, now())
              returning id
            """,
            (user["id"], body.device_name or body.platform, body.platform, digest),
        ).fetchone()

    return LoginResponse(
        token=token,
        device_id=device["id"],
        user=UserOut(**{k: user[k] for k in UserOut.model_fields}),
    )


@router.post("/auth/logout", status_code=status.HTTP_204_NO_CONTENT, summary="Выйти на этом устройстве")
def logout(caller: Caller = Depends(current_caller)) -> None:
    with connection() as conn:
        conn.execute(
            "update devices set revoked_at = now() where id = %s", (caller.device_id,)
        )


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
            select id, name, platform, created_at, last_seen_at
              from devices
             where user_id = %s and revoked_at is null
             order by last_seen_at desc nulls last, created_at desc
            """,
            (caller.user_id,),
        ).fetchall()
    return [DeviceOut(**row, current=row["id"] == caller.device_id) for row in rows]


@router.delete(
    "/devices/{device_id}",
    status_code=status.HTTP_204_NO_CONTENT,
    summary="Отключить устройство",
)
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
