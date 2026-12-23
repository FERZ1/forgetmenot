"""Выпуски приложений (0.9.0): что лежит в канале обновлений и где.

Канал устроен просто: GitHub Actions после сборки выкладывает файл на сервер
(PUT /api/v1/releases/<платформа> с токеном выкладки), устройства спрашивают
последний выпуск и скачивают его со своим токеном.

Файлы — RELEASES_DIR/<платформа>/<сборка>-<начало sha256>.<apk|exe>, описание —
в таблице releases. Хранятся три последние сборки каждой платформы: пока
выкладывается новая, устройства ещё могут докачивать прежнюю.

Сервер подлинность файлов не проверяет и проверять не берётся: это делают сами
устройства. Android ставит обновление, только если оно подписано тем же ключом,
что и установленное приложение; программа для Windows — только если подпись
обновления сходится с открытым ключом, зашитым в неё при сборке. Здесь — только
порядок: версия и номер сборки в правильном виде, файл похож на то, чем
назван, подпись Windows на месте.
"""

from __future__ import annotations

import base64
import binascii
import hmac
import logging
import os
import re
import secrets
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Optional

from .config import settings
from .security import hash_token

log = logging.getLogger("fmn.releases")

# Платформа → расширение файла и его первые байты: APK — это zip, установщик
# Windows — программа (MZ).
PLATFORMS: dict[str, tuple[str, bytes]] = {
    "android": (".apk", b"PK\x03\x04"),
    "windows": (".exe", b"MZ"),
}
KEEP = 3
MAX_BUILD = 1_000_000_000
MAX_NOTES = 2000
MAX_SIGNATURE = 4096
VERSION = re.compile(r"^[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,6}$")
# Свободного места должно остаться не меньше этого — база и журналы важнее файлов.
DISK_RESERVE = 2 * 1024 * 1024 * 1024
_CONTROL = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")


class ReleaseError(ValueError):
    """Выкладка не годится. status — код ответа, message — объяснение для журнала CI."""

    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status
        self.message = message


@dataclass(frozen=True)
class Release:
    platform: str
    build: int
    version: str
    file_name: str
    size: int
    sha256: str
    signature: Optional[str]
    notes: str
    uploaded_at: datetime

    @staticmethod
    def of(row: dict[str, Any]) -> "Release":
        return Release(row["platform"], row["build"], row["version"], row["file_name"], row["size_bytes"],
                       row["sha256"], row["signature"], row["notes"], row["uploaded_at"])

    def path(self) -> Path:
        return directory(self.platform) / self.file_name

    def published(self) -> str:
        """Время выкладки в RFC 3339 — так его ждёт и программа обновления Tauri."""
        return self.uploaded_at.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    def describe(self, base_url: str) -> dict[str, Any]:
        """Описание для устройств. Поля version, notes, pub_date, url и signature —
        в том виде, в каком их читает программа обновления Tauri; build, size и
        sha256 — для телефона."""
        body: dict[str, Any] = {
            "platform": self.platform,
            "version": self.version,
            "build": self.build,
            "size": self.size,
            "sha256": self.sha256,
            "notes": self.notes,
            "pub_date": self.published(),
            "url": f"{base_url.rstrip('/')}/api/v1/updates/{self.platform}/{self.build}",
        }
        if self.signature is not None:
            body["signature"] = self.signature
        return body


def directory(platform: str) -> Path:
    return Path(settings().releases_dir) / platform


def incoming() -> Path:
    path = Path(settings().releases_dir) / ".incoming"
    path.mkdir(parents=True, exist_ok=True)
    return path


# ------------------------------------------------------------------ проверки

def check_platform(platform: str) -> str:
    if platform not in PLATFORMS:
        raise ReleaseError(404, "Нет такой платформы: только android и windows")
    return platform


def clean_notes(notes: Optional[str]) -> str:
    """Что нового — одной-несколькими строками, без управляющих знаков."""
    text = _CONTROL.sub(" ", notes or "").strip()
    return text[:MAX_NOTES]


def check_meta(platform: str, version: str, build: int, signature: Optional[str]) -> Optional[str]:
    check_platform(platform)
    if not VERSION.match(version or ""):
        raise ReleaseError(422, "Версия — три числа через точку, например 0.9.0")
    if not 0 < build < MAX_BUILD:
        raise ReleaseError(422, "Номер сборки — целое число больше нуля")
    if platform == "windows":
        if not signature:
            raise ReleaseError(422, "Обновлению для Windows нужна подпись (файл .sig от tauri build)")
        signature = signature.strip()
        if len(signature) > MAX_SIGNATURE or not valid_signature(signature):
            raise ReleaseError(422, "Подпись не похожа на подпись minisign из tauri build")
        return signature
    return None


def valid_signature(text: str) -> bool:
    """Подпись Tauri — base64 от текста minisign: «untrusted comment: …», подпись,
    «trusted comment: …», вторая подпись. Проверяется только вид: саму подпись
    проверяет программа на компьютере своим открытым ключом."""
    try:
        decoded = base64.b64decode(text, validate=True).decode("utf-8")
    except (binascii.Error, UnicodeDecodeError, ValueError):
        return False
    lines = decoded.strip().splitlines()
    return len(lines) == 4 and lines[0].startswith("untrusted comment:") and lines[2].startswith("trusted comment:")


def check_head(platform: str, head: bytes) -> None:
    magic = PLATFORMS[platform][1]
    if not head.startswith(magic):
        kind = "APK" if platform == "android" else "установщик Windows (.exe)"
        raise ReleaseError(422, f"Файл не похож на {kind}")


def check_space(size_hint: int = 0) -> None:
    root = Path(settings().releases_dir)
    root.mkdir(parents=True, exist_ok=True)
    if _free_bytes(root) - size_hint < DISK_RESERVE:
        log.error("на диске заканчивается место — выпуски больше не принимаются")
        raise ReleaseError(507, "На сервере заканчивается место")


def _free_bytes(path: Path) -> int:
    import shutil

    return shutil.disk_usage(path).free


# --------------------------------------------------------------- токен выкладки

def new_token(conn) -> str:
    """Новый токен выкладки. Прежний перестаёт действовать сразу. В базе — только
    хеш; сам токен показывается один раз и живёт в секретах GitHub."""
    token = secrets.token_urlsafe(32)
    conn.execute(
        """
        insert into release_upload (id, token_hash) values (1, %s)
        on conflict (id) do update set token_hash = excluded.token_hash, created_at = now()
        """,
        (hash_token(token),),
    )
    return token


def revoke_token(conn) -> bool:
    return conn.execute("delete from release_upload where id = 1").rowcount > 0


def token_ok(conn, authorization: str) -> bool:
    scheme, _, token = (authorization or "").partition(" ")
    if scheme.lower() != "bearer" or not token.strip():
        return False
    row = conn.execute("select token_hash from release_upload where id = 1").fetchone()
    if row is None:
        return False
    return hmac.compare_digest(row["token_hash"], hash_token(token.strip()))


# ------------------------------------------------------------------- хранение

def latest(conn, platform: str) -> Optional[Release]:
    row = conn.execute(
        """
        select platform, build, version, file_name, size_bytes, sha256, signature, notes, uploaded_at
          from releases where platform = %s order by build desc limit 1
        """,
        (platform,),
    ).fetchone()
    return Release.of(row) if row else None


def get(conn, platform: str, build: int) -> Optional[Release]:
    row = conn.execute(
        """
        select platform, build, version, file_name, size_bytes, sha256, signature, notes, uploaded_at
          from releases where platform = %s and build = %s
        """,
        (platform, build),
    ).fetchone()
    return Release.of(row) if row else None


def all_of(conn) -> list[Release]:
    rows = conn.execute(
        """
        select platform, build, version, file_name, size_bytes, sha256, signature, notes, uploaded_at
          from releases order by platform, build desc
        """
    ).fetchall()
    return [Release.of(row) for row in rows]


def save(conn, platform: str, version: str, build: int, signature: Optional[str], notes: str,
         part: Path, size: int, sha256: str) -> Release:
    """Положить скачанный файл на место и записать выпуск. Та же сборка ещё раз
    (повтор сборки в Actions) заменяет прежнюю: номер тот же, файл новый."""
    target_dir = directory(platform)
    target_dir.mkdir(parents=True, exist_ok=True)
    file_name = f"{build}-{sha256[:16]}{PLATFORMS[platform][0]}"
    previous = get(conn, platform, build)
    os.replace(part, target_dir / file_name)
    row = conn.execute(
        """
        insert into releases (platform, build, version, file_name, size_bytes, sha256, signature, notes)
        values (%s, %s, %s, %s, %s, %s, %s, %s)
        on conflict (platform, build) do update
           set version = excluded.version, file_name = excluded.file_name,
               size_bytes = excluded.size_bytes, sha256 = excluded.sha256,
               signature = excluded.signature, notes = excluded.notes, uploaded_at = now()
        returning platform, build, version, file_name, size_bytes, sha256, signature, notes, uploaded_at
        """,
        (platform, build, version, file_name, size, sha256, signature, notes),
    ).fetchone()
    if previous is not None and previous.file_name != file_name:
        _remove(previous.path())
    prune(conn, platform)
    return Release.of(row)


def prune(conn, platform: str, keep: int = KEEP) -> list[Release]:
    """Старые сборки — прочь: и описание, и файл."""
    rows = conn.execute(
        """
        delete from releases
         where platform = %s
           and build not in (select build from releases where platform = %s order by build desc limit %s)
        returning platform, build, version, file_name, size_bytes, sha256, signature, notes, uploaded_at
        """,
        (platform, platform, keep),
    ).fetchall()
    removed = [Release.of(row) for row in rows]
    for release in removed:
        _remove(release.path())
    return removed


def _remove(path: Path) -> None:
    try:
        path.unlink()
    except FileNotFoundError:
        pass
