"""Настройки ИИ пользователя, очередь запросов и ответ в записи.

* Провайдеры: название, адрес и модель — одним шифротекстом, ключ — отдельным,
  оба ключом данных пользователя и с привязкой к провайдеру. Ключ назад не
  отдаётся никому: ни приложению, ни журналу.
* Очередь (ai_jobs) без текстов: какая запись, какой её запрос, что с ним.
* Состояние запроса и ответ лежат в зашифрованном содержимом записи
  (ai_result) и доходят до устройств обычной синхронизацией.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Any, Callable, Optional
from uuid import UUID

from ..config import settings
from ..crypto import DataKey
from .providers import PRESETS, Config, default_config

PROVIDER_SETTINGS = "ai-provider"
PROVIDER_KEY = "ai-key"
PENDING = ("queued", "running", "waiting")
UNCHANGED = object()
KEEP = object()


def _iso(moment: datetime) -> str:
    return moment.astimezone(timezone.utc).isoformat()


# ------------------------------------------------------------- кому можно

def enabled(conn, user_id: UUID) -> bool:
    """ИИ включён владельцем и сам пользователь не отключён (disable-user)."""
    row = conn.execute(
        "select ai_enabled and disabled_at is null as ok from users where id = %s", (user_id,)
    ).fetchone()
    return bool(row and row["ok"])


# --------------------------------------------------------------- провайдеры

def load_configs(conn, dk: DataKey, user_id: UUID) -> dict[str, Config]:
    """Все провайдеры пользователя: сохранённое поверх умолчаний."""
    configs = {provider: default_config(provider) for provider in PRESETS}
    for row in conn.execute(
        "select provider, settings_enc, key_enc from ai_providers where user_id = %s", (user_id,)
    ).fetchall():
        provider = row["provider"]
        saved = dk.decrypt_json(row["settings_enc"], PROVIDER_SETTINGS, provider)
        key = dk.decrypt_text(row["key_enc"], PROVIDER_KEY, provider) if row["key_enc"] else None
        preset = PRESETS[provider]
        configs[provider] = Config(
            provider=provider,
            title=(saved.get("title") or preset.title) if preset.local else preset.title,
            base_url=(saved.get("base_url") or "") if preset.local else (preset.base_url or ""),
            model=saved.get("model") or preset.model,
            key=key,
        )
    return configs


def updated_at(conn, user_id: UUID) -> dict[str, datetime]:
    return {
        row["provider"]: row["updated_at"]
        for row in conn.execute("select provider, updated_at from ai_providers where user_id = %s", (user_id,))
    }


def save_config(conn, dk: DataKey, user_id: UUID, provider: str, *, title: str, base_url: str, model: str,
                key: Any = KEEP) -> None:
    """Сохранить провайдера. key: KEEP — не трогать, "" — убрать, иначе — новый."""
    sealed = dk.encrypt_json({"title": title, "base_url": base_url, "model": model}, PROVIDER_SETTINGS, provider)
    if key is KEEP:
        conn.execute(
            """
            insert into ai_providers (user_id, provider, settings_enc) values (%s, %s, %s)
            on conflict (user_id, provider) do update
                  set settings_enc = excluded.settings_enc, updated_at = now()
            """,
            (user_id, provider, sealed),
        )
        return
    key_enc = dk.encrypt_text(key, PROVIDER_KEY, provider) if key else None
    conn.execute(
        """
        insert into ai_providers (user_id, provider, settings_enc, key_enc) values (%s, %s, %s, %s)
        on conflict (user_id, provider) do update
              set settings_enc = excluded.settings_enc, key_enc = excluded.key_enc, updated_at = now()
        """,
        (user_id, provider, sealed, key_enc),
    )


def default_provider(conn, user_id: UUID) -> str:
    row = conn.execute("select default_provider from ai_settings where user_id = %s", (user_id,)).fetchone()
    return row["default_provider"] if row else "home"


def set_default_provider(conn, user_id: UUID, provider: str) -> None:
    conn.execute(
        """
        insert into ai_settings (user_id, default_provider) values (%s, %s)
        on conflict (user_id) do update set default_provider = excluded.default_provider, updated_at = now()
        """,
        (user_id, provider),
    )


# ------------------------------------------------ запрос пришёл с устройства

@dataclass
class Plan:
    """Что сделать после правки записи: новое состояние ответа и очередь."""

    result: Any = UNCHANGED  # dict — новое ai_result, None — убрать, UNCHANGED — не трогать
    enqueue: Optional[tuple[str, str]] = None  # (id запроса, провайдер)
    cancel: bool = False  # снять ещё не начатые запросы этой записи


def plan_change(conn, dk: DataKey, user_id: UUID, before: dict[str, Any], after: dict[str, Any],
                was_deleted: bool, deleted: bool, result: Optional[dict[str, Any]], now: datetime) -> Plan:
    """Устройство прислало правку записи; before/after — запрос к ИИ до и после."""
    before_id = (before or {}).get("id")
    after_id = (after or {}).get("id")
    if not after:
        # Запрос убрали — уходит и ответ: блок ИИ у задачи — это запрос вместе с ответом.
        return Plan(result=None, cancel=True) if (before or result) else Plan()
    if deleted and not was_deleted:
        if result and result.get("request_id") == after_id and result.get("status") in PENDING:
            return Plan(result={**result, "status": "failed", "error": "Задача в корзине — запрос отменён.",
                                "updated_at": _iso(now)}, cancel=True)
        return Plan(cancel=True)
    if after_id == before_id:
        return Plan()

    state: dict[str, Any] = {
        "request_id": after_id, "status": "failed", "error": None, "provider": None,
        "updated_at": _iso(now), "answer": (result or {}).get("answer"),
    }
    if deleted:
        state["error"] = "Задача в корзине — запрос не отправлен."
        return Plan(result=state, cancel=True)
    if not enabled(conn, user_id):
        state["error"] = "ИИ на сервере для вас не включён — владелец включает его командой ai-enable."
        return Plan(result=state, cancel=True)
    provider = after.get("provider") or default_provider(conn, user_id)
    state["provider"] = provider
    config = load_configs(conn, dk, user_id)[provider]
    if not config.usable:
        state["error"] = f"{config.title} не настроен — Настройки → ИИ."
        return Plan(result=state, cancel=True)
    limit = settings().ai_requests_per_hour
    recent = conn.execute(
        "select count(*) as n from ai_jobs where user_id = %s and created_at > %s",
        (user_id, now - timedelta(hours=1)),
    ).fetchone()["n"]
    if recent >= limit:
        state["error"] = f"Больше {limit} запросов к ИИ за час — подождите и спросите ещё раз."
        return Plan(result=state, cancel=True)
    state["status"] = "queued"
    return Plan(result=state, enqueue=(after_id, provider), cancel=True)


def apply_plan(conn, user_id: UUID, item_id: UUID, plan: Plan) -> None:
    """Очередь — после того, как запись записана (ссылка на неё)."""
    if plan.cancel:
        conn.execute(
            """
            update ai_jobs set status = 'cancelled', finished_at = now(), error_code = 'superseded'
             where item_id = %s and status in ('queued', 'waiting')
            """,
            (item_id,),
        )
    if plan.enqueue:
        request_id, provider = plan.enqueue
        conn.execute(
            """
            insert into ai_jobs (user_id, item_id, request_id, provider) values (%s, %s, %s, %s)
            on conflict (item_id, request_id) do nothing
            """,
            (user_id, item_id, UUID(request_id), provider),
        )


# ------------------------------------------------------------------ очередь

def claim(conn, provider: str) -> Optional[dict[str, Any]]:
    """Взять следующий запрос провайдера. Двое запрос не возьмут: skip locked."""
    return conn.execute(
        """
        update ai_jobs set status = 'running', attempts = attempts + 1, started_at = now()
         where id = (select id from ai_jobs
                      where provider = %s and status in ('queued', 'waiting') and next_try_at <= now()
                      order by next_try_at, id
                      limit 1
                      for update skip locked)
     returning *
        """,
        (provider,),
    ).fetchone()


def reset_running(conn) -> int:
    """Запросы, оборванные остановкой сервиса, — снова в очередь."""
    return conn.execute(
        "update ai_jobs set status = 'waiting', next_try_at = now() where status = 'running'"
    ).rowcount


def finish(conn, job_id: int, status: str, code: Optional[str] = None) -> None:
    conn.execute(
        "update ai_jobs set status = %s, finished_at = now(), error_code = %s where id = %s",
        (status, code, job_id),
    )


def postpone(conn, job_id: int, when: datetime, code: str) -> None:
    conn.execute(
        "update ai_jobs set status = 'waiting', next_try_at = %s, error_code = %s where id = %s",
        (when, code, job_id),
    )


def housekeeping(conn, now: Optional[datetime] = None) -> int:
    """Очередь хранит только служебное, но и его незачем копить: месяц."""
    now = now or datetime.now(timezone.utc)
    return conn.execute(
        """
        delete from ai_jobs
         where status in ('done', 'failed', 'cancelled') and coalesce(finished_at, created_at) < %s
        """,
        (now - timedelta(days=30),),
    ).rowcount


# ----------------------------------------------------------- ответ в записи

def update_result(conn, dk: DataKey, user_id: UUID, item_id: UUID,
                  change: Callable[[dict[str, Any], Optional[dict[str, Any]]], Any]) -> bool:
    """Поменять состояние запроса в записи. change(запрос, нынешнее состояние) →
    новое состояние, None (убрать) или UNCHANGED. Ревизия растёт — устройства
    заберут новое при следующем обмене."""
    from ..api.items import _content, _seal  # здесь, чтобы не тянуть api при импорте сервиса

    row = conn.execute(
        "select * from items where id = %s and user_id = %s for update", (item_id, user_id)
    ).fetchone()
    if row is None:
        return False
    content = _content(dk, row)
    current = content.get("ai_result")
    new = change(content.get("ai") or {}, current)
    if new is UNCHANGED or new == current:
        return False
    if new is None:
        content.pop("ai_result", None)
    else:
        content["ai_result"] = new
    conn.execute(
        "update items set payload = %s, updated_by_device = null where id = %s and user_id = %s",
        (_seal(dk, item_id, content), item_id, user_id),
    )
    return True
