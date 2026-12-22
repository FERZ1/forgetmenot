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
ответ не попадают: показывается только итоговый текст. Журналу достаются только
показатели (Diagnostics) — числа и finish_reason, без текстов.

Свой сервер (llama-server с Qwen, 0.8.1) работает в двух режимах. Обычный — без
рассуждений (chat_template_kwargs.enable_thinking = false) и с пределом ответа
4096: иначе модель иногда тратила весь предел на reasoning_content и оставляла
content пустым. Глубокий анализ — с рассуждениями и большим пределом; его
выбирают в задаче. Облакам ни то ни другое не шлётся.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass, field
from typing import Any, Optional

ANTHROPIC_VERSION = "2026-10-21"
MAX_ANSWER_CHARS = 100_000
# Предел ответа своего сервера в обычном режиме (без рассуждений).
HOME_STANDARD_MAX_TOKENS = 4096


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
    # Свой сервер: llama-server с OpenAI-совместимым входом. Температура — как в
    # проверенном профиле владельца; предел ответа — обычного режима, глубокий
    # анализ задаёт свой (AI_HOME_DEEP_MAX_TOKENS). Из параметров рассуждений
    # шлётся только chat_template_kwargs.enable_thinking — reasoning_effort нет.
    "home": Preset("home", "openai", "Свой сервер", None, "", HOME_STANDARD_MAX_TOKENS, 0.3, True),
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


def build_call(config: Config, system: str, user: str, max_tokens: Optional[int] = None,
               thinking: bool = False) -> Call:
    """Запрос к провайдеру. thinking — рассуждения своего сервера (глубокий анализ);
    у облаков параметра нет, им он не шлётся."""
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
    if preset.local:
        # Шаблон чата Qwen в llama-server (--jinja) читает enable_thinking: false —
        # модель отвечает сразу, без <think>.
        body["chat_template_kwargs"] = {"enable_thinking": bool(thinking)}
    return Call(base + "/chat/completions", headers, body)


# ------------------------------------------------------------------- ответ

# finish_reason в журнал — только известные значения: в чужой строке может оказаться что угодно.
KNOWN_FINISH = frozenset({
    "stop", "length", "max_tokens", "end_turn", "stop_sequence", "tool_calls", "tool_use", "function_call",
    "content_filter", "sensitive", "refusal", "pause_turn", "model_context_window_exceeded",
    "insufficient_system_resource", "network_error", "aborted", "eos",
})


@dataclass(frozen=True)
class Diagnostics:
    """Показатели ответа для журнала: числа и finish_reason — без текста ответа,
    без рассуждений и без ключа."""

    finish_reason: str  # как сказал провайдер; "" — не сказал
    prompt_tokens: Optional[int]
    completion_tokens: Optional[int]
    reasoning_chars: int  # длина рассуждений (reasoning_content, <think>, thinking)
    content_chars: int  # длина итогового текста

    def line(self) -> str:
        def n(value: Optional[int]) -> str:
            return "-" if value is None else str(value)

        return (f"finish_reason={self.finish_reason or '-'} prompt_tokens={n(self.prompt_tokens)} "
                f"completion_tokens={n(self.completion_tokens)} "
                f"reasoning_content_chars={self.reasoning_chars} content_chars={self.content_chars}")


def _diag(finish: Any, usage: dict[str, Any], tokens: tuple[str, str], reasoning: int, content: int) -> Diagnostics:
    raw = "" if not finish else (finish if isinstance(finish, str) and finish in KNOWN_FINISH else "other")
    return Diagnostics(raw, _number(usage.get(tokens[0])), _number(usage.get(tokens[1])), reasoning, content)


@dataclass(frozen=True)
class Answer:
    text: str
    finish: str  # "stop" | "length"
    model: str
    tokens_in: Optional[int]
    tokens_out: Optional[int]
    diag: Optional[Diagnostics] = field(default=None, compare=False)


class ProviderError(Exception):
    """Провайдер ответил, но не ответом. code — для журнала, message — для человека,
    diag — показатели ответа, если он был."""

    def __init__(self, code: str, message: str, retry: bool, retry_after: Optional[float] = None,
                 diag: Optional[Diagnostics] = None):
        super().__init__(message)
        self.code = code
        self.message = message
        self.retry = retry
        self.retry_after = retry_after
        self.diag = diag


_THINK = re.compile(r"^\s*<think>.*?</think>\s*", re.S)
_OPEN, _CLOSE = "<think>", "</think>"
_CONTROL = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
_SECRETISH = re.compile(r"\b(sk|key|AIza|glm)[-_A-Za-z0-9]{12,}", re.I)


def _clean(text: str) -> str:
    text = _THINK.sub("", text)
    text = _CONTROL.sub("", text).strip()
    return text[:MAX_ANSWER_CHARS]


def split_reasoning(content: str, local: bool) -> tuple[str, str]:
    """Рассуждения, оставшиеся в самом тексте ответа → (рассуждения, ответ).

    <think>…</think> в начале — рассуждения; незакрытый <think> — рассуждения
    целиком (предел кончился посреди них). У своего сервера шаблон Qwen
    открывает <think> сам, поэтому и всё до первого </think> — рассуждения.
    """
    stripped = content.lstrip()
    end = stripped.find(_CLOSE)
    if stripped.startswith(_OPEN):
        if end == -1:
            return stripped[len(_OPEN):], ""
        return stripped[len(_OPEN):end], stripped[end + len(_CLOSE):]
    if local and end != -1:
        return stripped[:end], stripped[end + len(_CLOSE):]
    return "", content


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


def _finish(raw: Optional[str], title: str, has_text: bool, diag: Optional[Diagnostics] = None) -> str:
    try:
        return _finish_reason(raw, title, has_text)
    except ProviderError as exc:
        exc.diag = diag
        raise


def _finish_reason(raw: Optional[str], title: str, has_text: bool) -> str:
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


def _length_without_text(title: str, diag: Optional[Diagnostics] = None) -> ProviderError:
    return ProviderError("length_empty",
                         f"{title}: модель потратила весь предел ответа на рассуждения и не успела ответить.",
                         False, diag=diag)


def _parse_openai(config: Config, title: str, data: dict[str, Any]) -> Answer:
    usage = data.get("usage") if isinstance(data.get("usage"), dict) else {}
    tokens = ("prompt_tokens", "completion_tokens")
    choices = data.get("choices")
    if not isinstance(choices, list) or not choices or not isinstance(choices[0], dict):
        raise ProviderError("empty", f"{title}: пустой ответ.", False, diag=_diag(None, usage, tokens, 0, 0))
    choice = choices[0]
    message = choice.get("message") if isinstance(choice.get("message"), dict) else {}
    content = message.get("content")
    if isinstance(content, list):  # некоторые отдают ответ частями
        content = "".join(p.get("text", "") for p in content if isinstance(p, dict) and p.get("type") == "text")
    content = content if isinstance(content, str) else ""
    # Рассуждения: отдельным полем (llama-server, DeepSeek — reasoning_content, иные —
    # reasoning) или в начале текста. Считается только их длина.
    reasoning = sum(len(message[key]) for key in ("reasoning_content", "reasoning")
                    if isinstance(message.get(key), str))
    inline, content = split_reasoning(content, config.preset.local)
    text = _clean(content)
    diag = _diag(choice.get("finish_reason"), usage, tokens, reasoning + len(inline), len(text))
    finish = _finish(choice.get("finish_reason"), title, bool(text), diag)
    if not text:
        raise _length_without_text(title, diag)
    return Answer(text, finish, str(data.get("model") or config.model)[:100],
                  _number(usage.get("prompt_tokens")), _number(usage.get("completion_tokens")), diag)


def _parse_anthropic(config: Config, title: str, data: dict[str, Any]) -> Answer:
    if data.get("type") == "error":
        raise ProviderError("error", f"{title}: {_reason(data, config.key) or 'ошибка'}", False)
    blocks = data.get("content") if isinstance(data.get("content"), list) else []
    blocks = [b for b in blocks if isinstance(b, dict)]
    text = _clean("".join(b.get("text", "") for b in blocks if b.get("type") == "text"))
    reasoning = sum(len(b["thinking"]) for b in blocks
                    if b.get("type") == "thinking" and isinstance(b.get("thinking"), str))
    usage = data.get("usage") if isinstance(data.get("usage"), dict) else {}
    diag = _diag(data.get("stop_reason"), usage, ("input_tokens", "output_tokens"), reasoning, len(text))
    finish = _finish(data.get("stop_reason"), title, bool(text), diag)
    if not text:
        raise _length_without_text(title, diag)
    return Answer(text, finish, str(data.get("model") or config.model)[:100],
                  _number(usage.get("input_tokens")), _number(usage.get("output_tokens")), diag)
