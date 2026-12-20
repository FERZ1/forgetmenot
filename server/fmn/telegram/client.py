"""Разговор с Telegram Bot API — на стандартной библиотеке, без лишних зависимостей.

Токен входит в адрес каждого запроса, поэтому адреса не пишутся в журнал
никогда, а текст любой ошибки перед журналом проходит через redact().
"""

from __future__ import annotations

import json
import logging
import urllib.error
import urllib.request
from typing import Any, Optional

log = logging.getLogger("fmn.telegram")

API_BASE = "https://api.telegram.org"


class TelegramError(Exception):
    """Telegram отказал. code — HTTP-код из ответа, retry_after — сколько ждать при 429."""

    def __init__(self, code: int, description: str, retry_after: Optional[int] = None):
        super().__init__(f"Telegram {code}: {description}")
        self.code = code
        self.description = description
        self.retry_after = retry_after


class Forbidden(TelegramError):
    """Бота заблокировали или чата больше нет: писать туда бесполезно."""


class Conflict(TelegramError):
    """Тот же токен опрашивает другой процесс — например, старый бот."""


class BotApi:
    def __init__(self, token: str, base: str = API_BASE, timeout: float = 15.0):
        self._token = token
        self._base = base.rstrip("/")
        self._timeout = timeout

    def redact(self, text: str) -> str:
        return text.replace(self._token, "<токен>") if self._token else text

    def call(self, method: str, http_timeout: Optional[float] = None, **params: Any) -> Any:
        """Вызвать метод Bot API. http_timeout — сколько ждать ответа (у getUpdates
        свой параметр timeout — длина опроса, поэтому имена разные)."""
        body = json.dumps({k: v for k, v in params.items() if v is not None}, ensure_ascii=False).encode("utf-8")
        request = urllib.request.Request(
            f"{self._base}/bot{self._token}/{method}",
            data=body,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=http_timeout or self._timeout) as response:  # nosec B310: адрес — константа https
                reply = json.loads(response.read() or b"{}")
        except urllib.error.HTTPError as exc:
            try:
                reply = json.loads(exc.read() or b"{}")
            except ValueError:
                reply = {"ok": False, "error_code": exc.code, "description": exc.reason}
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            raise TelegramError(0, self.redact(f"нет связи с Telegram: {exc}")) from None

        if reply.get("ok"):
            return reply.get("result")
        code = int(reply.get("error_code") or 0)
        description = self.redact(str(reply.get("description") or "без описания"))
        retry_after = (reply.get("parameters") or {}).get("retry_after")
        if code == 403:
            raise Forbidden(code, description)
        if code == 409:
            raise Conflict(code, description)
        raise TelegramError(code, description, retry_after)
