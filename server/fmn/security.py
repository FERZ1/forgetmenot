"""Пароли и токены устройств.

Пароль хранится хешем scrypt из стандартной библиотеки. Параметры — один из
наборов, которые OWASP считает минимально достаточными: N = 2^17, r = 8, p = 1.
Это 128 МиБ памяти и около трети секунды на одну проверку: незаметно для
человека, который входит раз в несколько месяцев, и дорого для перебора на
видеокартах — память у них ограничена.

У такой стоимости есть обратная сторона: десяток одновременных попыток входа
съест память сервера. Поэтому вычисления хеша пропускаются через семафор —
одновременно идёт не больше HASH_CONCURRENCY проверок, остальные ждут, а если
ждать слишком долго, получают «сервер занят». Повседневной работе это не мешает:
устройства ходят с токенами, а вход нужен один раз на устройство.

Токен устройства хранится в базе только своим SHA-256. Утечка базы не даёт
войти ни в один аккаунт: по хешу токен не восстановить.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import os
import secrets
import threading
from typing import Tuple

SCRYPT_N = 2 ** 17
SCRYPT_R = 8
SCRYPT_P = 1
KEY_LEN = 32
SALT_LEN = 16

# Границы, за которыми параметры из базы считаются испорченными. Без них
# подменённая строка хеша с N = 2^30 заставила бы сервер выделить 128 ГиБ.
_N_RANGE = (2 ** 10, 2 ** 20)
_R_RANGE = (1, 32)
_P_RANGE = (1, 16)

TOKEN_BYTES = 32

MIN_PASSWORD_LEN = 12
MAX_PASSWORD_LEN = 500

HASH_CONCURRENCY = max(1, int(os.environ.get("HASH_CONCURRENCY", "2")))
HASH_WAIT_SECONDS = 5.0

_slots = threading.BoundedSemaphore(HASH_CONCURRENCY)


class WeakPassword(ValueError):
    """Пароль не подходит под требования."""


class HashingBusy(RuntimeError):
    """Все слоты проверки паролей заняты дольше допустимого."""


def scrypt_memory(n: int, r: int, p: int) -> int:
    """Сколько памяти нужно scrypt. Формула совпадает с проверкой внутри OpenSSL."""
    return 128 * r * (n + p + 2)


def _b64(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def _unb64(text: str) -> bytes:
    padding = "=" * (-len(text) % 4)
    return base64.urlsafe_b64decode(text + padding)


def _scrypt(secret: bytes, salt: bytes, n: int, r: int, p: int, dklen: int) -> bytes:
    if not _slots.acquire(timeout=HASH_WAIT_SECONDS):
        raise HashingBusy("все слоты проверки паролей заняты")
    try:
        return hashlib.scrypt(
            secret, salt=salt, n=n, r=r, p=p, dklen=dklen, maxmem=scrypt_memory(n, r, p)
        )
    finally:
        _slots.release()


def check_policy(password: str) -> None:
    if len(password) < MIN_PASSWORD_LEN:
        raise WeakPassword(f"пароль короче {MIN_PASSWORD_LEN} символов")
    if len(password) > MAX_PASSWORD_LEN:
        raise WeakPassword(f"пароль длиннее {MAX_PASSWORD_LEN} символов")


def hash_password(password: str, *, enforce_policy: bool = True, salt: bytes | None = None) -> str:
    """Хеш пароля одной строкой: схема, параметры, соль и сам хеш.

    Параметры хранятся внутри строки, поэтому их можно поднимать со временем:
    старые хеши продолжат проверяться, а при следующем входе пересчитаются.
    """
    if enforce_policy:
        check_policy(password)
    salt = salt or secrets.token_bytes(SALT_LEN)
    digest = _scrypt(password.encode("utf-8"), salt, SCRYPT_N, SCRYPT_R, SCRYPT_P, KEY_LEN)
    return f"scrypt${SCRYPT_N}${SCRYPT_R}${SCRYPT_P}${_b64(salt)}${_b64(digest)}"


def _parse(stored: str) -> tuple[int, int, int, bytes, bytes] | None:
    try:
        scheme, n_raw, r_raw, p_raw, salt_raw, digest_raw = stored.split("$")
        if scheme != "scrypt":
            return None
        n, r, p = int(n_raw), int(r_raw), int(p_raw)
        salt, digest = _unb64(salt_raw), _unb64(digest_raw)
    except (ValueError, TypeError, AttributeError):
        return None
    if not (_N_RANGE[0] <= n <= _N_RANGE[1] and n & (n - 1) == 0):
        return None
    if not (_R_RANGE[0] <= r <= _R_RANGE[1] and _P_RANGE[0] <= p <= _P_RANGE[1]):
        return None
    if not salt or not digest:
        return None
    return n, r, p, salt, digest


def verify_password(password: str, stored: str) -> bool:
    """Проверка пароля. На испорченных данных возвращает False, а не падает.

    Может бросить HashingBusy — это не «неверный пароль», а «сервер занят»,
    и отвечать на него нужно иначе.
    """
    parsed = _parse(stored)
    if parsed is None or len(password) > MAX_PASSWORD_LEN:
        return False
    n, r, p, salt, expected = parsed
    try:
        actual = _scrypt(password.encode("utf-8"), salt, n, r, p, len(expected))
    except (ValueError, MemoryError):
        return False
    return hmac.compare_digest(actual, expected)


def needs_rehash(stored: str) -> bool:
    """Хеш посчитан со старыми параметрами и его стоит пересчитать при входе."""
    parsed = _parse(stored)
    if parsed is None:
        return True
    n, r, p, _, _ = parsed
    return (n, r, p) != (SCRYPT_N, SCRYPT_R, SCRYPT_P)


_dummy_lock = threading.Lock()
_dummy_hash: str | None = None


def dummy_hash() -> str:
    """Хеш случайного пароля с текущими параметрами.

    Им проверяется пароль, когда логина не существует. Без этого несуществующий
    логин отвечал бы мгновенно, а существующий — после вычисления хеша, и по
    времени ответа было бы видно, какие логины есть на сервере.
    """
    global _dummy_hash
    with _dummy_lock:
        if _dummy_hash is None:
            _dummy_hash = hash_password(secrets.token_urlsafe(24), enforce_policy=False)
        return _dummy_hash


def warm_up() -> None:
    """Посчитать фиктивный хеш при старте, чтобы первая неудачная попытка входа
    не оказалась быстрее остальных."""
    dummy_hash()


def new_device_token() -> Tuple[str, str]:
    """Пара: токен для устройства и его хеш для базы."""
    token = secrets.token_urlsafe(TOKEN_BYTES)
    return token, hash_token(token)


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def new_feed_token() -> Tuple[str, str]:
    """Секрет для ссылки на календарную ленту — тоже хранится только хешем."""
    token = secrets.token_urlsafe(TOKEN_BYTES)
    return token, hash_token(token)
