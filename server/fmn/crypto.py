"""Шифрование содержимого на сервере.

Схема — конвертное шифрование (envelope encryption), три уровня:

    мастер-ключ              файл-секрет вне базы, читается при старте
      └─ ключ пользователя   случайный, лежит в users.dek_wrapped обёрнутым
           └─ данные         заголовки и тексты записей, категории, теги

Зачем два уровня ключей, а не один. Смена мастер-ключа перешифровывает только
ключи пользователей — по полсотни байт на человека, — а не все записи разом.
И ключи разных пользователей независимы: когда их станет больше одного, утечка
одного ключа не раскроет остальных.

Шифр — AES-256-GCM, шифрование с проверкой целостности. Подменённый или
повреждённый шифротекст не расшифруется в мусор, а будет отвергнут.

Каждый шифротекст привязан к своему месту (associated data): к пользователю,
к записи, к назначению поля. Поэтому даже тот, кто может писать в базу
напрямую, не переставит зашифрованный заголовок одной задачи в другую —
проверка целостности не сойдётся.

Форматы:
    шифротекст          0x01 | nonce (12) | шифротекст + тег (16)
    обёрнутый ключ      0x01 | отпечаток мастер-ключа (8) | nonce (12) | шифротекст + тег

Модуль зависит только от библиотеки cryptography и стандартной библиотеки:
его можно проверять отдельно от базы, сети и веб-фреймворка.
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import json
import os
import stat
import unicodedata
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from uuid import UUID

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

FORMAT = 1
KEY_LEN = 32
NONCE_LEN = 12
TAG_LEN = 16
FINGERPRINT_LEN = 8

_HEADER = bytes([FORMAT])
_MIN_CIPHERTEXT = 1 + NONCE_LEN + TAG_LEN
_MIN_WRAPPED = 1 + FINGERPRINT_LEN + NONCE_LEN + TAG_LEN


class CryptoError(Exception):
    """Общая ошибка шифрования."""


class MasterKeyError(CryptoError):
    """С мастер-ключом что-то не так: нет файла, не тот формат, чужой ключ."""


class DecryptionError(CryptoError):
    """Шифротекст не прошёл проверку: подменён, повреждён или стоит не на своём месте."""


def _aad(*parts: object) -> bytes:
    """Контекст, к которому привязан шифротекст.

    Части — только идентификаторы и фиксированные названия полей, никогда не
    пользовательский текст, поэтому разделитель не может оказаться внутри части.
    """
    return ("fmn|" + "|".join(str(part) for part in parts)).encode("utf-8")


def normalize(value: str) -> str:
    """Приведение значения перед слепым индексом.

    «ПК», «пк» и « пк » должны давать один индекс, иначе один и тот же тег
    или категория разъедутся на несколько.
    """
    return unicodedata.normalize("NFKC", value).strip().casefold()


def _hkdf(secret: bytes, purpose: str) -> bytes:
    return HKDF(
        algorithm=hashes.SHA256(),
        length=KEY_LEN,
        salt=None,
        info=b"fmn:" + purpose.encode("utf-8"),
    ).derive(secret)


# ------------------------------------------------------------------ мастер-ключ

@dataclass(frozen=True, repr=False)
class MasterKey:
    """Мастер-ключ. Никогда не печатается и не попадает в журналы целиком."""

    raw: bytes

    def __post_init__(self) -> None:
        if len(self.raw) != KEY_LEN:
            raise MasterKeyError(f"мастер-ключ должен быть ровно {KEY_LEN} байта, а не {len(self.raw)}")

    def __repr__(self) -> str:
        return f"MasterKey(отпечаток {self.fingerprint_hex})"

    @property
    def fingerprint(self) -> bytes:
        """Короткий отпечаток ключа. Секретом не является: по нему ключ не восстановить."""
        return hashlib.sha256(b"fmn-master-key-fingerprint:" + self.raw).digest()[:FINGERPRINT_LEN]

    @property
    def fingerprint_hex(self) -> str:
        return self.fingerprint.hex()

    @classmethod
    def generate(cls) -> "MasterKey":
        return cls(os.urandom(KEY_LEN))

    def encoded(self) -> str:
        """Вид для записи в файл — тот же, что даёт `openssl rand -base64 32`."""
        return base64.b64encode(self.raw).decode("ascii")

    @classmethod
    def from_text(cls, text: str) -> "MasterKey":
        try:
            raw = base64.b64decode(text.strip(), validate=True)
        except (binascii.Error, ValueError) as exc:
            raise MasterKeyError(
                "файл мастер-ключа должен содержать 32 байта в base64 — "
                "ровно то, что печатает `openssl rand -base64 32`"
            ) from exc
        if len(raw) != KEY_LEN:
            raise MasterKeyError(
                f"в мастер-ключе {len(raw)} байт, а нужно ровно {KEY_LEN}. "
                f"Создайте ключ командой `openssl rand -base64 32`"
            )
        return cls(raw)

    @classmethod
    def from_file(cls, path: str | os.PathLike[str]) -> "MasterKey":
        file = Path(path)
        if not file.is_file():
            raise MasterKeyError(
                f"не найден файл мастер-ключа {file}. Без него сервер не стартует: "
                f"данные в базе зашифрованы, и работать с ними без ключа нельзя. "
                f"Как создать ключ — docs/deploy.md, шаг 7"
            )
        try:
            text = file.read_text(encoding="ascii", errors="strict")
        except UnicodeDecodeError as exc:
            raise MasterKeyError(
                f"в файле мастер-ключа {file} посторонние символы. Там должна быть одна "
                f"строка base64 — вывод `openssl rand -base64 32`"
            ) from exc
        return cls.from_text(text)

    def derive(self, purpose: str) -> bytes:
        """Производный ключ для служебных нужд — сам мастер-ключ наружу не уходит."""
        return _hkdf(self.raw, purpose)

    def wrap(self, data_key: bytes, user_id: UUID) -> bytes:
        """Обернуть ключ пользователя для хранения в базе."""
        if len(data_key) != KEY_LEN:
            raise CryptoError("ключ пользователя должен быть 32 байта")
        nonce = os.urandom(NONCE_LEN)
        body = AESGCM(self.raw).encrypt(nonce, data_key, _aad("dek", user_id))
        return _HEADER + self.fingerprint + nonce + body

    def unwrap(self, blob: bytes | memoryview, user_id: UUID) -> bytes:
        """Достать ключ пользователя. Чужой мастер-ключ узнаётся по отпечатку."""
        blob = bytes(blob)
        if len(blob) < _MIN_WRAPPED or blob[0] != FORMAT:
            raise DecryptionError("обёрнутый ключ пользователя в неизвестном формате")
        stored_fp = blob[1 : 1 + FINGERPRINT_LEN]
        if stored_fp != self.fingerprint:
            raise MasterKeyError(
                f"ключи в базе обёрнуты другим мастер-ключом: в базе отпечаток "
                f"{stored_fp.hex()}, а загружен {self.fingerprint_hex}. "
                f"Проверьте, что подложен тот самый файл ключа"
            )
        start = 1 + FINGERPRINT_LEN
        nonce = blob[start : start + NONCE_LEN]
        body = blob[start + NONCE_LEN :]
        try:
            data_key = AESGCM(self.raw).decrypt(nonce, body, _aad("dek", user_id))
        except InvalidTag as exc:
            raise DecryptionError("обёрнутый ключ пользователя повреждён или подменён") from exc
        if len(data_key) != KEY_LEN:
            raise DecryptionError("ключ пользователя неверной длины")
        return data_key


def fingerprint_of(wrapped: bytes | memoryview) -> str:
    """Каким мастер-ключом обёрнут ключ пользователя — без расшифровки."""
    return bytes(wrapped)[1 : 1 + FINGERPRINT_LEN].hex()


def key_file_warnings(path: str | os.PathLike[str]) -> list[str]:
    """Замечания к правам на файл ключа. Пустой список — всё в порядке."""
    file = Path(path)
    try:
        mode = file.stat().st_mode
    except OSError:
        return []
    warnings = []
    if mode & stat.S_IRWXO:
        warnings.append(
            f"файл мастер-ключа {file} доступен всем пользователям системы — выполните chmod 400"
        )
    elif mode & stat.S_IRWXG:
        warnings.append(f"файл мастер-ключа {file} доступен группе — выполните chmod 400")
    return warnings


# ---------------------------------------------------------- ключ пользователя

def new_data_key() -> bytes:
    return AESGCM.generate_key(bit_length=256)


@dataclass(frozen=True, repr=False)
class DataKey:
    """Ключ данных одного пользователя. Всё содержимое шифруется им."""

    raw: bytes
    user_id: UUID

    def __repr__(self) -> str:
        return f"DataKey(пользователь {self.user_id})"

    def encrypt(self, plaintext: bytes, *context: object) -> bytes:
        nonce = os.urandom(NONCE_LEN)
        body = AESGCM(self.raw).encrypt(nonce, plaintext, _aad("data", self.user_id, *context))
        return _HEADER + nonce + body

    def decrypt(self, blob: bytes | memoryview, *context: object) -> bytes:
        blob = bytes(blob)
        if len(blob) < _MIN_CIPHERTEXT or blob[0] != FORMAT:
            raise DecryptionError("шифротекст в неизвестном формате")
        nonce = blob[1 : 1 + NONCE_LEN]
        body = blob[1 + NONCE_LEN :]
        try:
            return AESGCM(self.raw).decrypt(nonce, body, _aad("data", self.user_id, *context))
        except InvalidTag as exc:
            raise DecryptionError(
                "шифротекст не прошёл проверку целостности: он повреждён, подменён "
                "или перенесён из другой записи"
            ) from exc

    def encrypt_text(self, text: str, *context: object) -> bytes:
        return self.encrypt(text.encode("utf-8"), *context)

    def decrypt_text(self, blob: bytes | memoryview, *context: object) -> str:
        return self.decrypt(blob, *context).decode("utf-8")

    def encrypt_json(self, value: Any, *context: object) -> bytes:
        raw = json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
        return self.encrypt(raw.encode("utf-8"), *context)

    def decrypt_json(self, blob: bytes | memoryview, *context: object) -> Any:
        return json.loads(self.decrypt(blob, *context))

    def blind_index(self, purpose: str, value: str) -> str:
        """Слепой индекс: одинаковое значение даёт одинаковый индекс, но по индексу
        значение не узнать. Нужен там, где база должна сравнивать, не видя текста —
        уникальность категорий, отбор по тегу.

        Ключ индекса выводится из ключа пользователя, поэтому один и тот же тег у
        двух пользователей даёт разные индексы.
        """
        key = _hkdf(self.raw, "blind-index:" + purpose)
        return hmac.new(key, normalize(value).encode("utf-8"), hashlib.sha256).hexdigest()


def login_fingerprint(master: MasterKey, login: str) -> str:
    """Чем подменяется логин в журнале попыток входа.

    В поле логина иногда по ошибке вводят пароль. Хранить такое открытым текстом
    нельзя — поэтому в базе остаётся только ключевой хеш, по которому попытки
    одного логина можно сосчитать, но сам логин прочитать нельзя.
    """
    return hmac.new(master.derive("login-attempts"), normalize(login).encode("utf-8"), hashlib.sha256).hexdigest()
