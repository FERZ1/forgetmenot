"""Сервис Telegram: принимает нажатия и команды и раз в полминуты присылает,
что пора.

Токен бота берётся из базы (его задаёт `python -m fmn.cli telegram-token`).
Пока токена нет — сервис ждёт и раз в минуту проверяет. Сменили токен — сервис
сам начинает заново с новым. Если тот же токен опрашивает другой процесс
(например, старый платёжный бот), Telegram отвечает 409 — в журнале об этом
прямая подсказка, а сервис ждёт и пробует снова.
"""

from __future__ import annotations

import logging
import threading
import time as clock
from datetime import datetime, timezone

from ..db import connection, wait_for_database
from ..keys import master_key
from . import notify, store, updates
from .client import BotApi, Conflict, TelegramError

log = logging.getLogger("fmn.telegram")

TICK = 30.0
POLL = 25
COMMANDS = [
    {"command": "summary", "description": "Сводка на сегодня"},
    {"command": "stop", "description": "Отключить уведомления"},
    {"command": "help", "description": "Что умеет бот"},
]


def _load():
    with connection() as conn:
        return store.load_bot(conn)


def _ticker(api: BotApi, stop: threading.Event) -> None:
    last_housekeeping = 0.0
    while not stop.wait(TICK):
        try:
            notify.tick(api)
            if clock.monotonic() - last_housekeeping > 3600:
                with connection() as conn:
                    store.housekeeping(conn)
                last_housekeeping = clock.monotonic()
        except Exception:  # круг не удался — следующий через полминуты
            log.exception("ошибка в круге уведомлений")


def _poll(api: BotApi, bot: store.Bot, stop: threading.Event) -> None:
    offset = bot.update_offset
    checked = clock.monotonic()
    while not stop.is_set():
        if clock.monotonic() - checked > 60:
            checked = clock.monotonic()
            current = _load()
            if current is None or current.updated_at != bot.updated_at:
                log.info("токен бота сменился — начинаю заново")
                return
        try:
            batch = api.call("getUpdates", http_timeout=POLL + 15, offset=offset or None, timeout=POLL,
                             allowed_updates=["message", "callback_query"])
        except Conflict:
            log.warning("этот токен уже опрашивает другой процесс — остановите старого бота; жду минуту")
            stop.wait(60)
            continue
        except TelegramError as exc:
            log.warning("Telegram не ответил: %s", exc)
            stop.wait(min(int(exc.retry_after or 10), 60))
            continue
        for update in batch or []:
            offset = int(update["update_id"]) + 1
            try:
                updates.handle(api, update, datetime.now(timezone.utc))
            except Exception:
                log.exception("не удалось обработать обновление")
            finally:
                with connection() as conn:
                    store.set_offset(conn, offset)


def run() -> None:
    wait_for_database()
    master_key()  # без ключа нечего и начинать: тексты задач не расшифровать
    told = False
    while True:
        try:
            bot = _load()
        except Exception as exc:  # база ещё без таблиц этапа 6: api накатывает миграции
            log.info("жду базу: %s", exc)
            clock.sleep(10)
            continue
        if bot is None:
            if not told:
                log.info("токен бота не задан — задайте его: python -m fmn.cli telegram-token")
                told = True
            clock.sleep(60)
            continue
        told = False
        api = BotApi(bot.token)
        try:
            me = api.call("getMe")
            api.call("deleteWebhook")
            api.call("setMyCommands", commands=COMMANDS)
        except TelegramError as exc:
            log.warning("бот не запустился (неверный токен?): %s", exc)
            clock.sleep(60)
            continue
        with connection() as conn:
            store.set_username(conn, me.get("username") or "")
        log.info("бот @%s запущен", me.get("username"))

        stop = threading.Event()
        ticker = threading.Thread(target=_ticker, args=(api, stop), name="telegram-ticker", daemon=True)
        ticker.start()
        try:
            _poll(api, bot, stop)
        finally:
            stop.set()
            ticker.join(timeout=TICK + 5)
