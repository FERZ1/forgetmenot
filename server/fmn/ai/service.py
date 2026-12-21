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
"""

from __future__ import annotations

import logging
import threading
import time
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


def prepare(job: dict[str, Any]) -> Optional[tuple[providers.Config, providers.Call, str]]:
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
    return config, providers.build_call(config, system, user), request["prompt"]


def process(job: dict[str, Any]) -> None:
    prepared = prepare(job)
    if prepared is None:
        return
    config, call, asked = prepared
    preset = config.preset
    cfg = settings()
    timeout = cfg.ai_home_timeout if preset.local else cfg.ai_cloud_timeout

    def connected() -> None:
        # Достучались — теперь «думает». Пока не достучались, запись не трогаем.
        _write(job, _state(job, "running"))

    started = time.monotonic()
    try:
        status, headers, body = net.post_json(call.url, call.headers, call.encoded(), timeout=timeout,
                                              private_ok=cfg.ai_private_hosts, on_connected=connected)
        answer = providers.parse(config, status, headers, body)
    except net.NetError as exc:
        _retry_or_fail(job, config, exc.code, _network_message(config, exc), exc.retry, None)
        return
    except ProviderError as exc:
        _retry_or_fail(job, config, exc.code, exc.message, exc.retry, exc.retry_after)
        return
    _done(job, config, answer, asked)
    log.info("ответ ИИ получен: %s, %.1f с", job["provider"], time.monotonic() - started)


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
