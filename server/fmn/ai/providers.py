"""Провайдеры ИИ: куда и в каком виде слать запрос и как читать ответ.

Два формата на пять провайдеров:

* **OpenAI-совместимый** (Chat Completions) — свой сервер (llama-server,
  Ollama и подобные), DeepSeek, GLM (Z.ai) и Gemini через его совместимый вход;
* **Anthropic Messages** — Claude.

Адреса облаков зашиты здесь и пользователем не меняются; адрес своего сервера
задаёт пользователь (и он проверяется — fmn/ai/net.py). Модель по умолчанию у
облаков — по документации провайдеров на декабрь 2026; её можно сменить в
настройках, если провайдер выпустит новую.

Рассуждения моделей (reasoning_content, блоки thinking, <think>…</think>) в
ответ не попадают: показывается только итоговый текст.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from typing import Any, Optional

ANTHROPIC_VERSION = "2026-10-21"
MAX_ANSWER_CHARS = 100_000


@dataclass(frozen=True)
class Preset:
    id: str
    kind: str  # "openai" | "anthropic"
    title: str
    base_url: Optional[str]  # None — адрес задаёт пользователь
    model: str  # "" — модель задаёт пользователь
    max_tokens: int
    temperature: Optional[float]
    local: bool  # свой сервер: бывает выключен днями, ждём его дольше


PRESETS: dict[str, Preset] = {
    # Свой сервер: llama-server с OpenAI-совместимым входом. Температура и предел
    # ответа — как в проверенном профиле владельца; лишних параметров
    # (рассуждения и т. п.) не шлём — на них сервер отвечал ошибкой.
    "home": Preset("home", "openai", "Свой сервер", None, "", 8192, 0.3, True),
    "deepseek": Preset("deepseek", "openai", "DeepSeek", "https://api.deepseek.com", "deepseek-v4-pro",
                       16384, None, False),
    "glm": Preset("glm", "openai", "GLM (Z.ai)", "https://api.z.ai/api/paas/v4", "glm-5.3", 16384, None, False),
    "gemini": Preset("gemini", "openai", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai",
                     "gemini-3.8-flash", 16384, None, False),
    # Claude с версии API 2026-10-21 не принимает temperature — её и не шлём.
    "claude": Preset("claude", "anthropic", "Claude", "https://api.anthropic.com", "claude-opus-5-5", 16000,
                     None, False),
}


@dataclass(frozen=True)
class Config:
    """Что настроил пользователь (ключ — уже расшифрованный)."""

    provider: str
    title: str
    base_url: str
    model: str
    key: Optional[str]

    @property
    def preset(self) -> Preset:
        return PRESETS[self.provider]

    @property
    def usable(self) -> bool:
        if not self.model or not self.base_url:
            return False
        # Своему серверу ключ может быть не нужен; облакам — всегда.
        return self.preset.local or bool(self.key)


def default_config(provider: str) -> Config:
    preset = PRESETS[provider]
    return Config(provider, preset.title, preset.base_url or "", preset.model, None)


@dataclass(frozen=True)
class Call:
    url: str
    headers: dict[str, str]
    body: dict[str, Any]

    def encoded(self) -> bytes:
        return json.dumps(self.body, ensure_ascii=False).encode("utf-8")


def build_call(config: Config, system: str, user: str, max_tokens: Optional[int] = None) -> Call:
    preset = config.preset
    limit = max_tokens or preset.max_tokens
    base = config.base_url.rstrip("/")
    if preset.kind == "anthropic":
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json",
            "anthropic-version": ANTHROPIC_VERSION,
            "x-api-key": config.key or "",
        }
        body: dict[str, Any] = {
            "model": config.model,
            "max_tokens": limit,
            "system": system,
            "messages": [{"role": "user", "content": user}],
        }
        return Call(base + "/v1/messages", headers, body)

    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if config.key:
        headers["Authorization"] = "Bearer " + config.key
    body = {
        "model": config.model,
        "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
        "max_tokens": limit,
        "stream": False,
    }
    if preset.temperature is not None:
        body["temperature"] = preset.temperature
    return Call(base + "/chat/completions", headers, body)


# ------------------------------------------------------------------- ответ

@dataclass(frozen=True)
class Answer:
    text: str
    finish: str  # "stop" | "length"
    model: str
    tokens_in: Optional[int]
    tokens_out: Optional[int]


class ProviderError(Exception):
    """Провайдер ответил, но не ответом. code — для журнала, message — для человека."""

    def __init__(self, code: str, message: str, retry: bool, retry_after: Optional[float] = None):
        super().__init__(message)
        self.code = code
        self.message = message
        self.retry = retry
        self.retry_after = retry_after


_THINK = re.compile(r"^\s*<think>.*?</think>\s*", re.S)
_CONTROL = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
_SECRETISH = re.compile(r"\b(sk|key|AIza|glm)[-_A-Za-z0-9]{12,}", re.I)


def _clean(text: str) -> str:
    text = _THINK.sub("", text)
    text = _CONTROL.sub("", text).strip()
    return text[:MAX_ANSWER_CHARS]


def _reason(data: Any, key: Optional[str]) -> str:
    """Короткое объяснение из тела ошибки — без ключа и без лишнего."""
    message = ""
    if isinstance(data, list) and data:
        data = data[0]
    if isinstance(data, dict):
        error = data.get("error", data)
        if isinstance(error, dict):
            message = str(error.get("message") or error.get("type") or "")
        elif isinstance(error, str):
            message = error
        if not message and isinstance(data.get("message"), str):
            message = data["message"]
    message = _CONTROL.sub(" ", message)
    if key:
        message = message.replace(key, "…")
    message = _SECRETISH.sub("…", message)
    message = " ".join(message.split())
    return message[:200]


def _retry_after(headers: dict[str, str]) -> Optional[float]:
    raw = headers.get("retry-after")
    if not raw:
        return None
    try:
        return max(0.0, float(raw))
    except ValueError:
        return None


def error_for_status(config: Config, status: int, headers: dict[str, str], body: bytes) -> ProviderError:
    title = config.title or config.preset.title
    try:
        data = json.loads(body) if body.strip() else None
    except (ValueError, UnicodeDecodeError):
        data = None
    reason = _reason(data, config.key)
    suffix = f": {reason}" if reason else ""
    after = _retry_after(headers)
    no_retry = headers.get("x-should-retry", "").lower() == "false"

    if 300 <= status < 400:
        return ProviderError("redirect", "Адрес перенаправляет на другой — впишите точный адрес в настройках ИИ.", False)
    if status == 401:
        return ProviderError("http_401", f"{title}: ключ не подошёл — проверьте его в настройках ИИ.", False)
    if status == 402:
        return ProviderError("http_402", f"{title}: на счёте закончились деньги{suffix}", False)
    if status == 403:
        return ProviderError("http_403", f"{title}: доступ запрещён{suffix}", False)
    if status in (404, 405):
        return ProviderError(f"http_{status}", f"{title}: не найдено — проверьте адрес и название модели{suffix}",
                             False)
    if status == 413:
        return ProviderError("http_413", f"{title}: запрос слишком большой для модели.", False)
    if status in (408, 409, 429) or status >= 500:
        if no_retry:
            return ProviderError(f"http_{status}", f"{title}: ошибка HTTP {status}{suffix}", False)
        if status == 429:
            return ProviderError("http_429", f"{title} просит подождать — повторю сам.", True, after)
        return ProviderError(f"http_{status}", f"{title} перегружен или недоступен (HTTP {status}) — повторю сам.",
                             True, after)
    return ProviderError(f"http_{status}", f"{title} отклонил запрос (HTTP {status}){suffix}", False)


def _number(value: Any) -> Optional[int]:
    return int(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else None


def parse(config: Config, status: int, headers: dict[str, str], body: bytes) -> Answer:
    """Ответ провайдера → текст. ProviderError — если ответа нет."""
    if status != 200:
        raise error_for_status(config, status, headers, body)
    title = config.title or config.preset.title
    try:
        data = json.loads(body)
    except (ValueError, UnicodeDecodeError) as exc:
        raise ProviderError("bad_json", f"{title}: непонятный ответ (не JSON).", False) from exc
    if not isinstance(data, dict):
        raise ProviderError("bad_json", f"{title}: непонятный ответ.", False)
    if config.preset.kind == "anthropic":
        return _parse_anthropic(config, title, data)
    return _parse_openai(config, title, data)


def _finish(raw: Optional[str], title: str, has_text: bool) -> str:
    if raw in ("length", "max_tokens", "model_context_window_exceeded"):
        return "length"
    if raw in ("content_filter", "sensitive"):
        raise ProviderError("filtered", f"{title}: фильтр провайдера не пропустил ответ.", False)
    if raw == "refusal":
        raise ProviderError("refusal", f"{title}: модель отказалась отвечать.", False)
    if raw in ("insufficient_system_resource", "network_error", "aborted"):
        raise ProviderError("provider_busy", f"{title} не смог закончить ответ — повторю сам.", True)
    if not has_text:
        raise ProviderError("empty", f"{title}: пустой ответ.", False)
    return "stop"


def _length_without_text(title: str) -> ProviderError:
    return ProviderError("length_empty",
                         f"{title}: модель потратила весь предел ответа на рассуждения и не успела ответить.",
                         False)


def _parse_openai(config: Config, title: str, data: dict[str, Any]) -> Answer:
    choices = data.get("choices")
    if not isinstance(choices, list) or not choices or not isinstance(choices[0], dict):
        raise ProviderError("empty", f"{title}: пустой ответ.", False)
    choice = choices[0]
    message = choice.get("message") or {}
    content = message.get("content") if isinstance(message, dict) else None
    if isinstance(content, list):  # некоторые отдают ответ частями
        content = "".join(p.get("text", "") for p in content if isinstance(p, dict) and p.get("type") == "text")
    text = _clean(content) if isinstance(content, str) else ""
    finish = _finish(choice.get("finish_reason"), title, bool(text))
    if not text:
        raise _length_without_text(title)
    usage = data.get("usage") if isinstance(data.get("usage"), dict) else {}
    return Answer(text, finish, str(data.get("model") or config.model)[:100],
                  _number(usage.get("prompt_tokens")), _number(usage.get("completion_tokens")))


def _parse_anthropic(config: Config, title: str, data: dict[str, Any]) -> Answer:
    if data.get("type") == "error":
        raise ProviderError("error", f"{title}: {_reason(data, config.key) or 'ошибка'}", False)
    blocks = data.get("content")
    text = ""
    if isinstance(blocks, list):
        text = _clean("".join(b.get("text", "") for b in blocks if isinstance(b, dict) and b.get("type") == "text"))
    finish = _finish(data.get("stop_reason"), title, bool(text))
    if not text:
        raise _length_without_text(title)
    usage = data.get("usage") if isinstance(data.get("usage"), dict) else {}
    return Answer(text, finish, str(data.get("model") or config.model)[:100],
                  _number(usage.get("input_tokens")), _number(usage.get("output_tokens")))
