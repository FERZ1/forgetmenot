"""Сервис ИИ: берёт запросы из очереди и ходит к нейросетям.

У каждого провайдера своя дорожка и в ней — по одному запросу за раз: у своего
сервера с нейросетью один слот генерации, а долгий ответ одного провайдера не
должен держать остальных.

Свой сервер часто выключен (компьютер в другой системе или спит), поэтому
«не достучался» — не ошибка, а ожидание: следующая попытка через 1, 2, 5, потом
каждые 10 минут, и так до AI_WAIT_DAYS дней. Пока до сервера не достучались,
состояние в записи не меняется на каждой попытке — устройства не дёргаются.
Отдельных проверок «жив ли сервер» нет: пробуем, только когда есть что
отправить. Облака ждём два часа.

Ключ не подошёл, денег нет, модель не найдена — сразу «не получилось» без
повторов: повтор тут ничего не исправит. В Telegram уходит «ответ готов» или
«не получилось» (fmn/telegram/notify.py).

Свой сервер (0.8.1): обычный режим — без рассуждений, предел 4096; глубокий
анализ (выбирают в задаче) — с рассуждениями. Если модель всё равно потратила
весь предел на рассуждения (finish_reason = length, текста нет), делается одна
повторная попытка без рассуждений и с бóльшим пределом — если он помещается в
окно контекста (AI_HOME_CONTEXT_TOKENS). Второй раз не повторяется. В журнал
каждой попытки — только показатели: токены, finish_reason, длины рассуждений и
ответа; ни текстов, ни ключа.
"""

from __future__ import annotations

import logging
import math
import threading
import time
from dataclasses import dataclass, replace
from datetime import datetime, timedelta, timezone
from typing import Any, Optional
from uuid import UUID

from ..api.items import _content
from ..api.sync import _load_children
from ..config import settings
from ..db import connection, wait_for_database
from ..keys import data_key
from . import net, prompt, providers, store
from .providers import PRESETS, ProviderError

log = logging.getLogger("fmn.ai")

POLL = 5.0
BACKOFF = (60, 120, 300, 600)
CLOUD_WAIT = timedelta(hours=2)
# Повторная попытка своего сервера: запас окна под оформление чата и самый
# маленький предел ответа, с которым есть смысл пробовать.
CONTEXT_RESERVE = 256
MIN_RETRY_TOKENS = 512


@dataclass(frozen=True)
class Plan:
    """Как спрашивать: режим, предел ответа (None — по умолчанию провайдера),
    рассуждения своего сервера и сколько ждать ответа."""

    mode: str  # "standard" | "deep"
    max_tokens: Optional[int]
    thinking: bool
    timeout: int


def plan_for(config: providers.Config, deep: bool, cfg: Any = None) -> Plan:
    """Режимы — только у своего сервера; облака спрашиваются как раньше."""
    cfg = cfg or settings()
    if not config.preset.local:
        return Plan("standard", None, False, cfg.ai_cloud_timeout)
    if deep:
        return Plan("deep", cfg.ai_home_deep_max_tokens, True, cfg.ai_home_deep_timeout)
    return Plan("standard", providers.HOME_STANDARD_MAX_TOKENS, False, cfg.ai_home_timeout)


def estimate_tokens(system: str, user: str) -> int:
    """Сколько токенов займёт запрос, если сервер не сказал: с запасом — два знака на токен."""
    return math.ceil((len(system) + len(user)) / 2) + CONTEXT_RESERVE


def retry_plan(config: providers.Config, plan: Plan, error: ProviderError, system: str, user: str,
               cfg: Any = None) -> Optional[Plan]:
    """Одна повторная попытка своего сервера, если весь предел ушёл на рассуждения.

    Без рассуждений и с вдвое бóльшим пределом (не больше AI_HOME_RETRY_MAX_TOKENS),
    если он помещается в окно контекста. В обычном режиме рассуждения и так
    выключены — повтор имеет смысл, только если предел действительно вырос.
    None — повторять не нужно или некуда.
    """
    if not config.preset.local or error.code != "length_empty" or plan.max_tokens is None:
        return None
    cfg = cfg or settings()
    used = error.diag.prompt_tokens if error.diag is not None and error.diag.prompt_tokens else None
    prompt_tokens = used if used is not None else estimate_tokens(system, user)
    room = cfg.ai_home_context_tokens - prompt_tokens - CONTEXT_RESERVE
    limit = min(plan.max_tokens * 2, cfg.ai_home_retry_max_tokens, room)
    if limit < MIN_RETRY_TOKENS:
        return None
    if not plan.thinking and limit <= plan.max_tokens:
        return None
    return replace(plan, max_tokens=limit, thinking=False)


def _iso(moment: datetime) -> str:
    return moment.astimezone(timezone.utc).isoformat()


def _now() -> datetime:
    return datetime.now(timezone.utc)


def delay(attempts: int, retry_after: Optional[float]) -> float:
    base = BACKOFF[min(max(attempts, 1), len(BACKOFF)) - 1]
    if retry_after:
        base = max(base, min(retry_after, 3600.0))
    return float(base)


def _state(job: dict[str, Any], status: str, error: Optional[str] = None) -> Any:
    """Изменение состояния — только если запрос в записи всё тот же."""
    request_id = str(job["request_id"])

    def change(request: dict[str, Any], current: Optional[dict[str, Any]]) -> Any:
        if str(request.get("id")) != request_id or not current or current.get("request_id") != request_id:
            return store.UNCHANGED
        if current.get("status") == status and current.get("error") == error:
            return store.UNCHANGED
        return {**current, "status": status, "error": error, "updated_at": _iso(_now())}

    return change


def _write(job: dict[str, Any], change) -> None:
    with connection() as conn:
        dk = data_key(conn, job["user_id"])
        store.update_result(conn, dk, job["user_id"], job["item_id"], change)


def _fail(job: dict[str, Any], code: str, message: str) -> None:
    with connection() as conn:
        dk = data_key(conn, job["user_id"])
        store.update_result(conn, dk, job["user_id"], job["item_id"], _state(job, "failed", message))
        store.finish(conn, job["id"], "failed", code)
    log.info("запрос к ИИ не выполнен: %s (%s)", code, job["provider"])


def _cancel(job: dict[str, Any], code: str) -> None:
    with connection() as conn:
        store.finish(conn, job["id"], "cancelled", code)


@dataclass(frozen=True)
class Prepared:
    config: providers.Config
    system: str
    user: str
    asked: str
    deep: bool


def prepare(job: dict[str, Any]) -> Optional[Prepared]:
    """Собрать запрос. None — запрос отменён или уже провален (записано)."""
    now = _now()
    with connection() as conn:
        row = conn.execute(
            "select * from items where id = %s and user_id = %s", (job["item_id"], job["user_id"])
        ).fetchone()
        if row is None:
            store.finish(conn, job["id"], "cancelled", "gone")
            return None
        dk = data_key(conn, job["user_id"])
        content = _content(dk, row)
        request = content.get("ai") or {}
        if str(request.get("id")) != str(job["request_id"]):
            store.finish(conn, job["id"], "cancelled", "superseded")
            return None
        if row["deleted_at"] is not None:
            store.update_result(conn, dk, job["user_id"], job["item_id"],
                                _state(job, "failed", "Задача в корзине — запрос отменён."))
            store.finish(conn, job["id"], "cancelled", "trash")
            return None
        if not store.enabled(conn, job["user_id"]):
            failure = ("disabled", "ИИ на сервере для вас выключен.")
            config = None
        else:
            config = store.load_configs(conn, dk, job["user_id"])[job["provider"]]
            failure = None if config.usable else ("not_configured", f"{config.title} не настроен — Настройки → ИИ.")
        if failure is None:
            checklist = _load_children(conn, dk, [row["id"]])[row["id"]]["checklist"]
            item = {"title": content["title"], "body": content.get("body", ""), "deadline_at": row["deadline_at"],
                    "priority": row["priority"], "status": row["status"]}
            system, user = prompt.build(item, checklist, request["prompt"], now)
            limit = settings().ai_max_input_chars
            if prompt.size(system, user) > limit:
                failure = ("too_long", f"Задача вместе с запросом длиннее {limit:,} знаков — сократите описание "
                                       f"или запрос.".replace(",", "\u00a0"))
    if failure is not None:
        _fail(job, *failure)
        return None
    assert config is not None
    return Prepared(config, system, user, request["prompt"], request.get("mode") == "deep")


def _attempt(job: dict[str, Any], prepared: Prepared, plan: Plan, attempt: int) -> providers.Answer:
    """Один запрос к модели; показатели — в журнал, текста — нет."""
    config = prepared.config
    call = providers.build_call(config, prepared.system, prepared.user, plan.max_tokens, plan.thinking)
    cfg = settings()

    def connected() -> None:
        # Достучались — теперь «думает». Пока не достучались, запись не трогаем.
        _write(job, _state(job, "running"))

    started = time.monotonic()
    try:
        status, headers, body = net.post_json(call.url, call.headers, call.encoded(), timeout=plan.timeout,
                                              private_ok=cfg.ai_private_hosts, on_connected=connected)
        answer = providers.parse(config, status, headers, body)
    except ProviderError as exc:
        _log_attempt(job, config, plan, attempt, exc.code, exc.diag, time.monotonic() - started)
        raise
    except net.NetError as exc:
        _log_attempt(job, config, plan, attempt, exc.code, None, time.monotonic() - started)
        raise
    _log_attempt(job, config, plan, attempt, "ok", answer.diag, time.monotonic() - started)
    return answer


def _log_attempt(job: dict[str, Any], config: providers.Config, plan: Plan, attempt: int, outcome: str,
                 diag: Optional[providers.Diagnostics], seconds: float) -> None:
    # Рассуждениями управляем только у своего сервера; у облака — как решит модель.
    thinking = ("вкл" if plan.thinking else "выкл") if config.preset.local else "как у модели"
    log.info("ИИ %s: режим %s, попытка %d, max_tokens=%s, рассуждения %s — %s; %s; %.1f с",
             job["provider"], plan.mode, attempt, plan.max_tokens or "по умолчанию",
             thinking, outcome, diag.line() if diag else "ответа нет", seconds)


def process(job: dict[str, Any]) -> None:
    prepared = prepare(job)
    if prepared is None:
        return
    config = prepared.config
    first = plan = plan_for(config, prepared.deep)
    try:
        try:
            answer = _attempt(job, prepared, plan, 1)
        except ProviderError as exc:
            again = retry_plan(config, plan, exc, prepared.system, prepared.user)
            if again is None:
                raise
            log.info("ИИ %s: весь предел ушёл на рассуждения — повторяю без них, max_tokens=%d",
                     job["provider"], again.max_tokens)
            plan = again
            answer = _attempt(job, prepared, plan, 2)
    except net.NetError as exc:
        # Сервер выключен или связь оборвалась — ждём его, как всегда.
        _retry_or_fail(job, config, exc.code, _network_message(config, exc), exc.retry, None)
        return
    except ProviderError as exc:
        if plan is not first:
            # Повторная попытка была одна и не помогла — без новых повторов.
            _fail(job, exc.code, exc.message)
        elif exc.code == "http_504" and config.preset.local and plan.thinking:
            # Шлюз своего сервера не дождался глубокого анализа: тот же запрос
            # снова не уложится — не повторяем.
            _fail(job, exc.code, f"{config.title} не успел ответить — шлюз прервал ожидание (HTTP 504). "
                                 f"Выключите глубокий анализ или сократите задачу.")
        else:
            _retry_or_fail(job, config, exc.code, exc.message, exc.retry, exc.retry_after)
        return
    _done(job, config, answer, prepared.asked)


def _network_message(config: providers.Config, exc: net.NetError) -> str:
    if exc.retry and exc.code in ("connect", "dns", "tls") and config.preset.local:
        return (f"{config.title} недоступен — компьютер выключен или загружен в другую систему. "
                f"Повторю сам, когда он появится.")
    if exc.retry:
        return f"{config.title}: {exc.message[:1].lower()}{exc.message[1:]} Повторю сам."
    return f"{config.title}: {exc.message}"


def _retry_or_fail(job: dict[str, Any], config: providers.Config, code: str, message: str, retry: bool,
                   retry_after: Optional[float]) -> None:
    now = _now()
    wait = timedelta(days=settings().ai_wait_days) if config.preset.local else CLOUD_WAIT
    if not retry:
        _fail(job, code, message)
        return
    if job["created_at"] + wait < now:
        _fail(job, "expired", f"Не дождался ответа: {config.title} слишком долго был недоступен. "
                              f"Спросите ещё раз.")
        return
    when = now + timedelta(seconds=delay(job["attempts"], retry_after))
    with connection() as conn:
        dk = data_key(conn, job["user_id"])
        store.update_result(conn, dk, job["user_id"], job["item_id"], _state(job, "waiting", message))
        store.postpone(conn, job["id"], when, code)


def _done(job: dict[str, Any], config: providers.Config, answer: providers.Answer, asked: str) -> None:
    now = _now()
    request_id = str(job["request_id"])
    record = {
        "request_id": request_id, "prompt": asked, "text": answer.text, "provider": job["provider"],
        "model": answer.model, "finish": answer.finish, "at": _iso(now),
        "tokens_in": answer.tokens_in, "tokens_out": answer.tokens_out,
    }

    def change(request: dict[str, Any], current: Optional[dict[str, Any]]) -> Any:
        if not request:
            return store.UNCHANGED  # запрос успели убрать — ответ не нужен
        current = dict(current or {})
        if str(request.get("id")) == request_id:
            return {**current, "request_id": request_id, "status": "done", "error": None,
                    "provider": job["provider"], "updated_at": _iso(now), "answer": record}
        # Пока модель думала, запрос поменяли: ответ на прежний сохраняем, состояние
        # нового запроса не трогаем.
        return {**current, "answer": record} if current else store.UNCHANGED

    with connection() as conn:
        dk = data_key(conn, job["user_id"])
        store.update_result(conn, dk, job["user_id"], job["item_id"], change)
        store.finish(conn, job["id"], "done")


# -------------------------------------------------------------------- запуск

def _lane(provider: str, stop: threading.Event) -> None:
    while not stop.is_set():
        try:
            with connection() as conn:
                job = store.claim(conn, provider)
            if job is None:
                stop.wait(POLL)
                continue
            process(job)
        except Exception:  # noqa: BLE001 — дорожка не должна умирать от одной ошибки
            log.exception("сбой в очереди ИИ (%s)", provider)
            stop.wait(30)


def run() -> None:
    wait_for_database()
    while True:
        try:
            with connection() as conn:
                returned = store.reset_running(conn)
            break
        except Exception as exc:  # noqa: BLE001 — таблиц ещё нет: миграции накатывает api
            log.info("жду базу: %s", exc)
            time.sleep(10)
    if returned:
        log.info("вернул в очередь прерванных запросов: %s", returned)
    stop = threading.Event()
    threads = [threading.Thread(target=_lane, args=(p, stop), name=f"ai-{p}", daemon=True) for p in PRESETS]
    for thread in threads:
        thread.start()
    log.info("сервис ИИ запущен")
    for thread in threads:
        thread.join()


def job_for(item_id: UUID, request_id: str) -> Optional[dict[str, Any]]:
    """Для проверок: строка очереди записи."""
    with connection() as conn:
        return conn.execute(
            "select * from ai_jobs where item_id = %s and request_id = %s", (item_id, UUID(request_id))
        ).fetchone()
