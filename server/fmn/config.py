"""Настройки сервера. Читаются из переменных окружения, которые задаются в .env.

Намеренно без внешних библиотек: настройки — первое, что читает человек,
разворачивающий сервер, и они не должны зависеть от версии чужого пакета.
"""

from __future__ import annotations

import os
from dataclasses import dataclass, field


def _env(name: str, default: str | None = None, *, required: bool = False) -> str:
    value = os.environ.get(name, default)
    if required and not value:
        raise RuntimeError(
            f"Не задана обязательная переменная {name}. "
            f"Проверьте файл .env рядом с docker-compose.yml."
        )
    return value or ""


def _env_int(name: str, default: int) -> int:
    raw = os.environ.get(name)
    if not raw:
        return default
    try:
        return int(raw)
    except ValueError as exc:
        raise RuntimeError(f"{name} должно быть числом, получено {raw!r}") from exc


def _env_bool(name: str, default: bool = False) -> bool:
    raw = os.environ.get(name)
    if raw is None or raw == "":
        return default
    return raw.strip().lower() in ("1", "true", "yes", "on", "да")


@dataclass(frozen=True)
class Settings:
    database_url: str = field(default_factory=lambda: _env("DATABASE_URL", required=True))

    # Публичный адрес сервера. Нужен для ссылок на вложения и календарную ленту.
    public_url: str = field(
        default_factory=lambda: _env("PUBLIC_URL", "http://localhost:8000").rstrip("/")
    )

    # Файл мастер-ключа. В docker compose это секрет, смонтированный только в api.
    master_key_file: str = field(
        default_factory=lambda: _env("MASTER_KEY_FILE", "/run/secrets/master_key")
    )

    # Описание API (/api/docs) — карта для атакующего. Включать только для разработки.
    expose_api_docs: bool = field(default_factory=lambda: _env_bool("EXPOSE_API_DOCS", False))

    # Потолок размера запроса. Дублирует ограничение в Caddy на случай, если
    # приложение когда-нибудь окажется доступно мимо него.
    max_request_bytes: int = field(default_factory=lambda: _env_int("MAX_REQUEST_BYTES", 2 * 1024 * 1024))

    # Куда складывать вложения внутри контейнера.
    attachments_dir: str = field(default_factory=lambda: _env("ATTACHMENTS_DIR", "/data/attachments"))
    max_attachment_bytes: int = field(default_factory=lambda: _env_int("MAX_ATTACHMENT_BYTES", 25 * 1024 * 1024))
    # Сколько места под вложения у одного пользователя.
    attachments_quota_bytes: int = field(
        default_factory=lambda: _env_int("ATTACHMENTS_QUOTA_MB", 4096) * 1024 * 1024
    )

    # Выпуски приложений (0.9.0): APK и установщик для Windows, которые выкладывает
    # GitHub Actions, а устройства ставят по кнопке «Установить».
    releases_dir: str = field(default_factory=lambda: _env("RELEASES_DIR", "/data/releases"))
    max_release_bytes: int = field(default_factory=lambda: _env_int("MAX_RELEASE_MB", 200) * 1024 * 1024)

    # Ограничение перебора пароля: неудачи по паре «логин + адрес» и по адресу вообще.
    login_window_minutes: int = field(default_factory=lambda: _env_int("LOGIN_WINDOW_MINUTES", 15))
    login_max_failures: int = field(default_factory=lambda: _env_int("LOGIN_MAX_FAILURES", 10))
    login_max_failures_per_ip: int = field(default_factory=lambda: _env_int("LOGIN_MAX_FAILURES_PER_IP", 30))

    # Регистрация из приложения (0.5.1): логин и пароль, без писем. Сброс пароля —
    # только командой на сервере. Выключается REGISTRATION_OPEN=0 — например, если
    # на сервер начнут заходить посторонние.
    registration_open: bool = field(default_factory=lambda: _env_bool("REGISTRATION_OPEN", True))
    # Попыток регистрации с одного адреса за час: защита от заведения аккаунтов скриптом.
    registration_attempts_per_hour: int = field(
        default_factory=lambda: _env_int("REGISTRATION_ATTEMPTS_PER_HOUR", 10)
    )

    # Срок жизни токена устройства. Продлевается сам, пока устройство на связи.
    token_ttl_days: int = field(default_factory=lambda: _env_int("TOKEN_TTL_DAYS", 90))

    # Сколько дней запись лежит в корзине до окончательного удаления.
    trash_days: int = field(default_factory=lambda: _env_int("TRASH_DAYS", 30))

    # Часовой пояс, по которому считаются сутки и тихие часы.
    default_timezone: str = field(default_factory=lambda: _env("DEFAULT_TIMEZONE", "Europe/Moscow"))

    # ИИ (этап 7). Запросов к ИИ на пользователя в час — и деньги на облака, и
    # нагрузка на свой сервер с нейросетью.
    ai_requests_per_hour: int = field(default_factory=lambda: _env_int("AI_REQUESTS_PER_HOUR", 30))
    # Потолок задачи вместе с запросом, в знаках. Больше — понятная ошибка, а не
    # молчаливая обрезка.
    ai_max_input_chars: int = field(default_factory=lambda: _env_int("AI_MAX_INPUT_CHARS", 60_000))
    # Сколько ждать ответа: свой сервер — 5 минут (так советует его документация),
    # облака — 10.
    ai_home_timeout: int = field(default_factory=lambda: _env_int("AI_HOME_TIMEOUT_SECONDS", 300))
    ai_cloud_timeout: int = field(default_factory=lambda: _env_int("AI_CLOUD_TIMEOUT_SECONDS", 600))
    # Сколько дней пробовать достучаться до своего сервера (выключенный компьютер).
    ai_wait_days: int = field(default_factory=lambda: _env_int("AI_WAIT_DAYS", 7))
    # Свой сервер (0.8.1). Окно контекста llama-server (--ctx-size) — по нему
    # решается, поместится ли повторная попытка с бóльшим пределом ответа.
    # По умолчанию — осторожные 32 768; настоящее значение видно в Ubuntu:
    # python3 ~/notesbox-chat.py --status.
    ai_home_context_tokens: int = field(default_factory=lambda: _env_int("AI_HOME_CONTEXT_TOKENS", 32_768))
    # Глубокий анализ: предел ответа вместе с рассуждениями и сколько его ждать.
    ai_home_deep_max_tokens: int = field(default_factory=lambda: _env_int("AI_HOME_DEEP_MAX_TOKENS", 16_384))
    ai_home_deep_timeout: int = field(default_factory=lambda: _env_int("AI_HOME_DEEP_TIMEOUT_SECONDS", 900))
    # Потолок предела ответа у повторной попытки (без рассуждений).
    ai_home_retry_max_tokens: int = field(default_factory=lambda: _env_int("AI_HOME_RETRY_MAX_TOKENS", 32_768))
    # Имена, которым разрешено вести во внутреннюю сеть (например, ИИ через Tailscale).
    # По умолчанию — никаким: адрес своего сервера должен быть публичным.
    ai_private_hosts: frozenset[str] = field(default_factory=lambda: frozenset(
        h.strip().lower() for h in _env("AI_PRIVATE_HOSTS", "").split(",") if h.strip()
    ))

    pool_min: int = field(default_factory=lambda: _env_int("DB_POOL_MIN", 1))
    pool_max: int = field(default_factory=lambda: _env_int("DB_POOL_MAX", 8))


_settings: Settings | None = None


def settings() -> Settings:
    """Настройки читаются один раз за жизнь процесса."""
    global _settings
    if _settings is None:
        _settings = Settings()
    return _settings


def reset_settings() -> None:
    """Перечитать настройки. Нужно только тестам."""
    global _settings
    _settings = None
