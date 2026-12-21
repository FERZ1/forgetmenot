"""Токен бота, привязка чатов, настройки и учёт отправленного — в базе.

Токен лежит в таблице telegram_bot зашифрованным ключом, выведенным из
мастер-ключа: в дампе базы и в бэкапах его не прочитать, а отдельного файла с
секретом на диске нет. Коды привязки хранятся хешем и живут 15 минут.
"""

from __future__ import annotations

import hashlib
import re
import secrets
from dataclasses import dataclass
from datetime import datetime, time, timedelta, timezone
from typing import Optional
from uuid import UUID

from .. import crypto
from ..keys import master_key

TOKEN_RE = re.compile(r"\d{3,15}:[A-Za-z0-9_-]{20,100}")
CODE_TTL = timedelta(minutes=15)
_SERVER = UUID(int=0)


def token_key(master: Optional[crypto.MasterKey] = None) -> crypto.DataKey:
    return crypto.DataKey((master or master_key()).derive("telegram-token"), _SERVER)


def valid_token(token: str) -> bool:
    return bool(TOKEN_RE.fullmatch(token.strip()))


def save_token(conn, token: str) -> None:
    """Новый токен: имя бота и место приёма обновлений забываются — сервис узнает их заново."""
    sealed = token_key().encrypt_text(token.strip(), "telegram-token")
    conn.execute(
        """
        insert into telegram_bot (id, token_enc, username, update_offset, updated_at)
             values (1, %s, null, 0, now())
        on conflict (id) do update
              set token_enc = excluded.token_enc, username = null, update_offset = 0, updated_at = now()
        """,
        (sealed,),
    )


def clear_token(conn) -> None:
    conn.execute("delete from telegram_bot")


@dataclass
class Bot:
    token: str
    username: Optional[str]
    update_offset: int
    updated_at: datetime


def load_bot(conn) -> Optional[Bot]:
    row = conn.execute("select token_enc, username, update_offset, updated_at from telegram_bot where id = 1").fetchone()
    if row is None:
        return None
    token = token_key().decrypt_text(row["token_enc"], "telegram-token")
    return Bot(token, row["username"], row["update_offset"], row["updated_at"])


def bot_username(conn) -> Optional[str]:
    row = conn.execute("select username from telegram_bot where id = 1").fetchone()
    return row["username"] if row else None


def set_username(conn, username: str) -> None:
    conn.execute("update telegram_bot set username = %s where id = 1", (username,))


def set_offset(conn, offset: int) -> None:
    conn.execute("update telegram_bot set update_offset = greatest(update_offset, %s) where id = 1", (offset,))


def rewrap_token(conn, old: crypto.MasterKey, new: crypto.MasterKey) -> bool:
    """Смена мастер-ключа: токен перешифровывается вместе с ключами пользователей."""
    row = conn.execute("select token_enc from telegram_bot where id = 1").fetchone()
    if row is None:
        return False
    token = token_key(old).decrypt_text(row["token_enc"], "telegram-token")
    conn.execute("update telegram_bot set token_enc = %s where id = 1",
                 (token_key(new).encrypt_text(token, "telegram-token"),))
    return True


# --------------------------------------------------------------------- привязка

def _hash(code: str) -> bytes:
    return hashlib.sha256(code.encode("utf-8")).digest()


def new_link_code(conn, user_id: UUID, now: Optional[datetime] = None) -> tuple[str, datetime]:
    """Одноразовый код для ссылки t.me/<бот>?start=<код>. Прежние коды пользователя гаснут."""
    now = now or datetime.now(timezone.utc)
    code = secrets.token_urlsafe(16)
    expires = now + CODE_TTL
    conn.execute("delete from telegram_link_codes where user_id = %s or expires_at < %s", (user_id, now))
    conn.execute("insert into telegram_link_codes (code_hash, user_id, expires_at) values (%s, %s, %s)",
                 (_hash(code), user_id, expires))
    return code, expires


def redeem_link_code(conn, code: str, chat_id: int, now: Optional[datetime] = None) -> Optional[str]:
    """Привязать чат по коду. Возвращает логин пользователя или None, если код не годится."""
    now = now or datetime.now(timezone.utc)
    if not re.fullmatch(r"[A-Za-z0-9_-]{10,64}", code or ""):
        return None
    row = conn.execute(
        """
        delete from telegram_link_codes where code_hash = %s
         returning user_id, expires_at
        """,
        (_hash(code),),
    ).fetchone()
    if row is None or row["expires_at"] < now:
        return None
    user = conn.execute("select login from users where id = %s and disabled_at is null",
                        (row["user_id"],)).fetchone()
    if user is None:
        return None
    # Чат переходит к этому пользователю, у пользователя чат — этот.
    conn.execute("delete from telegram_links where chat_id = %s or user_id = %s", (chat_id, row["user_id"]))
    conn.execute("insert into telegram_links (user_id, chat_id) values (%s, %s)", (row["user_id"], chat_id))
    conn.execute("insert into telegram_settings (user_id) values (%s) on conflict do nothing", (row["user_id"],))
    return user["login"]


def unlink_user(conn, user_id: UUID) -> bool:
    return conn.execute("delete from telegram_links where user_id = %s", (user_id,)).rowcount > 0


def unlink_chat(conn, chat_id: int) -> bool:
    return conn.execute("delete from telegram_links where chat_id = %s", (chat_id,)).rowcount > 0


@dataclass
class Link:
    user_id: UUID
    chat_id: int
    login: str
    timezone: str


def link_by_chat(conn, chat_id: int) -> Optional[Link]:
    row = conn.execute(
        """
        select l.user_id, l.chat_id, u.login, u.timezone
          from telegram_links l
          join users u on u.id = l.user_id and u.disabled_at is null
         where l.chat_id = %s
        """,
        (chat_id,),
    ).fetchone()
    return Link(**row) if row else None


def link_by_user(conn, user_id: UUID) -> Optional[int]:
    row = conn.execute("select chat_id from telegram_links where user_id = %s", (user_id,)).fetchone()
    return row["chat_id"] if row else None


# -------------------------------------------------------------------- настройки

@dataclass
class Settings:
    payments: bool = True
    tasks: bool = True
    summary: bool = True
    summary_at: time = time(9, 0)
    ai: bool = True


def load_settings(conn, user_id: UUID) -> Settings:
    row = conn.execute(
        "select payments, tasks, summary, summary_at, ai from telegram_settings where user_id = %s", (user_id,)
    ).fetchone()
    return Settings(**row) if row else Settings()


def save_settings(conn, user_id: UUID, value: Settings) -> None:
    conn.execute(
        """
        insert into telegram_settings (user_id, payments, tasks, summary, summary_at, ai, updated_at)
             values (%s, %s, %s, %s, %s, %s, now())
        on conflict (user_id) do update
              set payments = excluded.payments, tasks = excluded.tasks, summary = excluded.summary,
                  summary_at = excluded.summary_at, ai = excluded.ai, updated_at = now()
        """,
        (user_id, value.payments, value.tasks, value.summary, value.summary_at, value.ai),
    )


# ------------------------------------------------------------------ отправленное

def claim(conn, user_id: UUID, item_id: Optional[UUID], kind: str, fire_at: datetime, chat_id: int,
          deadline_at: Optional[datetime] = None, offset_min: Optional[int] = None) -> Optional[int]:
    """Застолбить сообщение до отправки: второй раз то же самое не уйдёт. None — уже было."""
    row = conn.execute(
        """
        insert into telegram_sent (user_id, item_id, kind, fire_at, deadline_at, offset_min, chat_id)
             values (%s, %s, %s, %s, %s, %s, %s)
        on conflict do nothing
          returning id
        """,
        (user_id, item_id, kind, fire_at, deadline_at, offset_min, chat_id),
    ).fetchone()
    return row["id"] if row else None


def sent_ok(conn, sent_id: int, message_id: int) -> None:
    conn.execute("update telegram_sent set message_id = %s where id = %s", (message_id, sent_id))


def unclaim(conn, sent_id: int) -> None:
    """Отправка не удалась — попробовать снова на следующем круге."""
    conn.execute("delete from telegram_sent where id = %s and message_id is null", (sent_id,))


def sent_row(conn, sent_id: int) -> Optional[dict]:
    return conn.execute("select * from telegram_sent where id = %s", (sent_id,)).fetchone()


def housekeeping(conn, now: Optional[datetime] = None) -> None:
    now = now or datetime.now(timezone.utc)
    conn.execute("delete from telegram_link_codes where expires_at < %s", (now,))
    conn.execute("delete from telegram_actions where created_at < %s", (now - timedelta(days=2),))
    conn.execute("delete from telegram_sent where sent_at < %s", (now - timedelta(days=120),))
