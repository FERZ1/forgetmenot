"""Где сервер берёт ключи: мастер-ключ — из файла, ключи пользователей — из базы.

Мастер-ключ читается один раз и живёт только в памяти процесса. В базу, в
журналы и в бэкапы он не попадает никогда — именно поэтому дамп базы без
файла ключа бесполезен.
"""

from __future__ import annotations

import logging
import threading
from uuid import UUID

from . import crypto
from .config import settings

log = logging.getLogger("fmn.keys")

_master: crypto.MasterKey | None = None
_lock = threading.Lock()


def master_key() -> crypto.MasterKey:
    global _master
    with _lock:
        if _master is None:
            path = settings().master_key_file
            _master = crypto.MasterKey.from_file(path)
            for warning in crypto.key_file_warnings(path):
                log.warning(warning)
            log.info("мастер-ключ загружен, отпечаток %s", _master.fingerprint_hex)
        return _master


def use_master_key(key: crypto.MasterKey | None) -> None:
    """Подменить ключ в памяти. Нужно только тестам и смене ключа."""
    global _master
    with _lock:
        _master = key


def data_key(conn, user_id: UUID) -> crypto.DataKey:
    """Ключ данных пользователя. Создаётся при первом обращении, если его ещё нет."""
    row = conn.execute("select dek_wrapped from users where id = %s", (user_id,)).fetchone()
    if row is None:
        raise LookupError(f"нет пользователя {user_id}")

    wrapped = row["dek_wrapped"]
    if wrapped is None:
        candidate = master_key().wrap(crypto.new_data_key(), user_id)
        # Условие на null защищает от гонки: если ключ успели создать параллельно,
        # остаётся тот, что был первым, и все данные шифруются одним ключом.
        conn.execute(
            "update users set dek_wrapped = %s where id = %s and dek_wrapped is null",
            (candidate, user_id),
        )
        wrapped = conn.execute(
            "select dek_wrapped from users where id = %s", (user_id,)
        ).fetchone()["dek_wrapped"]

    return crypto.DataKey(master_key().unwrap(wrapped, user_id), user_id)


def check_master_key(conn) -> None:
    """При старте убедиться, что загруженный ключ подходит к базе.

    Без этой проверки сервер с чужим ключом поднялся бы и отвечал ошибками на
    каждый запрос. С ней он не стартует и прямо говорит, какой ключ ему нужен.
    """
    row = conn.execute(
        "select id, dek_wrapped from users where dek_wrapped is not null limit 1"
    ).fetchone()
    if row is not None:
        master_key().unwrap(row["dek_wrapped"], row["id"])


def login_fingerprint(login: str) -> str:
    return crypto.login_fingerprint(master_key(), login)
