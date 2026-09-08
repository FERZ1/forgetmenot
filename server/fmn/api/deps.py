"""Общие зависимости: кто пришёл и с какого устройства."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any
from uuid import UUID

from fastapi import Depends, Header, HTTPException, status

from ..db import connection
from ..security import hash_token

UNAUTHORIZED = HTTPException(
    status_code=status.HTTP_401_UNAUTHORIZED,
    detail="Нужен действующий токен устройства",
    headers={"WWW-Authenticate": "Bearer"},
)


@dataclass(frozen=True)
class Caller:
    user_id: UUID
    device_id: UUID
    login: str
    timezone: str
    quiet_enabled: bool
    row: dict[str, Any]


def current_caller(authorization: str = Header(default="")) -> Caller:
    """Проверяет токен устройства и попутно отмечает, что устройство живо."""
    scheme, _, token = authorization.partition(" ")
    if scheme.lower() != "bearer" or not token.strip():
        raise UNAUTHORIZED

    digest = hash_token(token.strip())

    with connection() as conn:
        row = conn.execute(
            """
            select d.id as device_id, d.user_id, u.login, u.timezone, u.quiet_enabled,
                   u.display_name, u.lang, u.quiet_from, u.quiet_to
              from devices d
              join users u on u.id = d.user_id
             where d.token_hash = %s
               and d.revoked_at is null
               and u.disabled_at is null
            """,
            (digest,),
        ).fetchone()

        if row is None:
            raise UNAUTHORIZED

        # Отметка «последний раз на связи» нужна экрану устройств; писать её на
        # каждый запрос дорого, поэтому обновляем не чаще раза в минуту.
        conn.execute(
            """
            update devices
               set last_seen_at = now()
             where id = %s
               and (last_seen_at is null or last_seen_at < now() - interval '1 minute')
            """,
            (row["device_id"],),
        )

    return Caller(
        user_id=row["user_id"],
        device_id=row["device_id"],
        login=row["login"],
        timezone=row["timezone"],
        quiet_enabled=row["quiet_enabled"],
        row=row,
    )


CallerDep = Depends(current_caller)
