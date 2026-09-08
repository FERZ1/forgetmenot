"""Пароли и токены устройств.

Пароль хранится хешем scrypt из стандартной библиотеки. Scrypt требует памяти,
а не только процессорного времени, поэтому перебор на видеокартах становится
дорогим — для нашей задачи этого достаточно, и это избавляет от внешней
зависимости, которую пришлось бы обновлять годами.

Токен устройства хранится в базе только своим SHA-256. Утечка базы не даёт
войти ни в один аккаунт: по хешу токен не восстановить.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import secrets
from typing import Tuple

# n=2**14 при r=8 — примерно 16 МБ памяти и десятки миллисекунд на проверку.
# Заметно дороже для перебора и незаметно для человека, который входит раз в год.
SCRYPT_N = 2 ** 14
SCRYPT_R = 8
SCRYPT_P = 1
KEY_LEN = 32
SALT_LEN = 16

TOKEN_BYTES = 32

MIN_PASSWORD_LEN = 8


class WeakPassword(ValueError):
    """Пароль короче допустимого."""


def _b64(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def _unb64(text: str) -> bytes:
    padding = "=" * (-len(text) % 4)
    return base64.urlsafe_b64decode(text + padding)


def hash_password(password: str, *, salt: bytes | None = None) -> str:
    """Хеш пароля в виде одной строки, пригодной для колонки text."""
    if len(password) < MIN_PASSWORD_LEN:
        raise WeakPassword(f"пароль короче {MIN_PASSWORD_LEN} символов")

    salt = salt or secrets.token_bytes(SALT_LEN)
    digest = hashlib.scrypt(
        password.encode("utf-8"),
        salt=salt,
        n=SCRYPT_N,
        r=SCRYPT_R,
        p=SCRYPT_P,
        dklen=KEY_LEN,
        maxmem=SCRYPT_N * SCRYPT_R * 256,
    )
    return f"scrypt${SCRYPT_N}${SCRYPT_R}${SCRYPT_P}${_b64(salt)}${_b64(digest)}"


def verify_password(password: str, stored: str) -> bool:
    """Проверка пароля. Никогда не бросает исключений на кривых данных."""
    try:
        scheme, n_raw, r_raw, p_raw, salt_raw, digest_raw = stored.split("$")
        if scheme != "scrypt":
            return False
        n, r, p = int(n_raw), int(r_raw), int(p_raw)
        salt = _unb64(salt_raw)
        expected = _unb64(digest_raw)
    except (ValueError, TypeError):
        return False

    try:
        actual = hashlib.scrypt(
            password.encode("utf-8"),
            salt=salt,
            n=n,
            r=r,
            p=p,
            dklen=len(expected),
            maxmem=n * r * 256,
        )
    except (ValueError, MemoryError):
        return False

    return hmac.compare_digest(actual, expected)


def new_device_token() -> Tuple[str, str]:
    """Возвращает пару: токен для устройства и его хеш для базы."""
    token = secrets.token_urlsafe(TOKEN_BYTES)
    return token, hash_token(token)


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def new_feed_token() -> str:
    """Секрет для ссылки на календарную ленту. Отзывается перевыпуском."""
    return secrets.token_urlsafe(TOKEN_BYTES)
