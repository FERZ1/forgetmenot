"""ИИ в настройках приложения (этап 7): провайдеры, ключи, модель по умолчанию.

Ключ уходит сюда один раз — из поля в настройках — и обратно не отдаётся
никогда: в ответе только «ключ задан». Хранится шифротекстом ключом данных
пользователя (fmn/ai/store.py).

Всё это доступно только пользователям, которым владелец сервера включил ИИ
(fmn ai-enable): регистрация открыта, и иначе любой мог бы гонять запросы
через сервер. Адрес своего сервера проверяется: https, без перенаправлений,
не во внутреннюю сеть (fmn/ai/net.py).
"""

from __future__ import annotations

import logging
import re
import threading
import time
from collections import deque
from datetime import datetime
from typing import Optional

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field

from ..ai import net, providers, store
from ..config import settings
from ..db import connection
from ..keys import data_key
from ..schemas import AiProvider
from .deps import Caller, current_caller

log = logging.getLogger("fmn.ai")

router = APIRouter(tags=["ИИ"])

MODEL_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,99}")
TESTS_PER_HOUR = 10
TEST_TIMEOUT = 90.0

_tests: dict[str, deque] = {}
_tests_lock = threading.Lock()


class AiProviderOut(BaseModel):
    id: AiProvider
    kind: str
    title: str
    base_url: str
    model: str
    key_set: bool
    # Готов к работе: есть адрес и модель, а у облака — ещё и ключ.
    ready: bool
    # Адрес и название меняются только у своего сервера.
    custom: bool
    updated_at: Optional[datetime] = None


class AiState(BaseModel):
    enabled: bool
    default_provider: AiProvider = "home"
    providers: list[AiProviderOut] = Field(default_factory=list)
    per_hour: int = 0


class AiProviderIn(BaseModel):
    """key: поля нет — ключ не трогать, пустая строка — убрать, иначе — новый."""

    title: Optional[str] = Field(default=None, max_length=40)
    base_url: Optional[str] = Field(default=None, max_length=300)
    model: Optional[str] = Field(default=None, max_length=100)
    key: Optional[str] = Field(default=None, max_length=500)


class AiSettingsIn(BaseModel):
    default_provider: AiProvider


class AiTestResult(BaseModel):
    ok: bool
    text: Optional[str] = None
    model: Optional[str] = None
    ms: Optional[int] = None
    error: Optional[str] = None


DISABLED = "ИИ на сервере для вас не включён. Владелец сервера включает его командой ai-enable."


def _require(conn, caller: Caller) -> None:
    if not store.enabled(conn, caller.user_id):
        raise HTTPException(status.HTTP_403_FORBIDDEN, DISABLED)


def _state(conn, caller: Caller) -> AiState:
    if not store.enabled(conn, caller.user_id):
        return AiState(enabled=False)
    dk = data_key(conn, caller.user_id)
    configs = store.load_configs(conn, dk, caller.user_id)
    stamps = store.updated_at(conn, caller.user_id)
    return AiState(
        enabled=True,
        default_provider=store.default_provider(conn, caller.user_id),
        per_hour=settings().ai_requests_per_hour,
        providers=[
            AiProviderOut(
                id=provider, kind=config.preset.kind, title=config.title, base_url=config.base_url,
                model=config.model, key_set=bool(config.key), ready=config.usable, custom=config.preset.local,
                updated_at=stamps.get(provider),
            )
            for provider, config in configs.items()
        ],
    )


def _clean_key(raw: str) -> str:
    key = raw.strip()
    if key.lower().startswith("bearer "):
        key = key[7:].strip()
    if not key:
        return ""
    if len(key) < 8 or not key.isascii() or not key.isprintable() or any(c.isspace() for c in key):
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT,
                            "Ключ не похож на ключ API: латиница, цифры и знаки без пробелов.")
    return key


@router.get("/ai", response_model=AiState, summary="ИИ: провайдеры и настройки")
def get_state(caller: Caller = Depends(current_caller)) -> AiState:
    with connection() as conn:
        return _state(conn, caller)


@router.put("/ai/providers/{provider}", response_model=AiState, summary="Настроить провайдера ИИ")
def put_provider(provider: AiProvider, body: AiProviderIn, caller: Caller = Depends(current_caller)) -> AiState:
    preset = providers.PRESETS[provider]
    with connection() as conn:
        _require(conn, caller)
        dk = data_key(conn, caller.user_id)
        current = store.load_configs(conn, dk, caller.user_id)[provider]
        model = (body.model if body.model is not None else current.model).strip()
        if model and not MODEL_RE.fullmatch(model):
            raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT,
                                "Название модели — латиница, цифры и знаки . _ : / - без пробелов.")
        title, base_url = current.title, current.base_url
        if preset.local:
            if body.title is not None:
                title = " ".join(body.title.split()) or preset.title
            if body.base_url is not None:
                base_url = body.base_url.strip().rstrip("/")
                if base_url:
                    try:
                        net.check_reachable_name(base_url, settings().ai_private_hosts)
                    except ValueError as exc:
                        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, str(exc)) from exc
                    if base_url.endswith("/chat/completions"):
                        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT,
                                            "Впишите адрес без /chat/completions — например https://ai.example.com/v1")
        key = store.KEEP if "key" not in body.model_fields_set or body.key is None else _clean_key(body.key)
        store.save_config(conn, dk, caller.user_id, provider, title=title, base_url=base_url, model=model, key=key)
        return _state(conn, caller)


@router.put("/ai/settings", response_model=AiState, summary="Модель ИИ по умолчанию")
def put_settings(body: AiSettingsIn, caller: Caller = Depends(current_caller)) -> AiState:
    with connection() as conn:
        _require(conn, caller)
        store.set_default_provider(conn, caller.user_id, body.default_provider)
        return _state(conn, caller)


def _allow_test(user: str) -> bool:
    now = time.monotonic()
    with _tests_lock:
        recent = _tests.setdefault(user, deque())
        while recent and now - recent[0] > 3600:
            recent.popleft()
        if len(recent) >= TESTS_PER_HOUR:
            return False
        recent.append(now)
        return True


@router.post("/ai/providers/{provider}/test", response_model=AiTestResult, summary="Проверить провайдера ИИ")
def test_provider(provider: AiProvider, caller: Caller = Depends(current_caller)) -> AiTestResult:
    """Короткий запрос без данных пользователя: «ответь одним словом»."""
    with connection() as conn:
        _require(conn, caller)
        dk = data_key(conn, caller.user_id)
        config = store.load_configs(conn, dk, caller.user_id)[provider]
    if not config.usable:
        return AiTestResult(ok=False, error=f"{config.title} не настроен: нужен адрес, модель и ключ.")
    if not _allow_test(str(caller.user_id)):
        return AiTestResult(ok=False, error=f"Не больше {TESTS_PER_HOUR} проверок в час — попробуйте позже.")
    # Свой сервер проверяется обычным режимом (без рассуждений) — так видно, что он
    # принимает chat_template_kwargs, с которым пойдут настоящие запросы.
    call = providers.build_call(
        config, "Ты проверяешь связь. Отвечай очень коротко.",
        "Ответь одним словом по-русски: работает?", max_tokens=2048,
    )
    started = time.monotonic()
    try:
        code, headers, body = net.post_json(call.url, call.headers, call.encoded(), timeout=TEST_TIMEOUT,
                                            private_ok=settings().ai_private_hosts)
        answer = providers.parse(config, code, headers, body)
    except net.NetError as exc:
        return AiTestResult(ok=False, error=exc.message)
    except providers.ProviderError as exc:
        log.info("проверка ИИ %s — %s; %s", provider, exc.code, exc.diag.line() if exc.diag else "ответа нет")
        return AiTestResult(ok=False, error=exc.message)
    log.info("проверка ИИ %s — ok; %s", provider, answer.diag.line() if answer.diag else "показателей нет")
    return AiTestResult(ok=True, text=answer.text[:200], model=answer.model,
                        ms=int((time.monotonic() - started) * 1000))
