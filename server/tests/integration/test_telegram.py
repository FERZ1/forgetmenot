"""Telegram (этап 6) на живом PostgreSQL — с поддельным Bot API вместо Telegram."""

from __future__ import annotations

import re
import uuid
from datetime import datetime, time, timedelta, timezone
from zoneinfo import ZoneInfo

import pytest

from .test_sync import change, device, new_item, pull_all, sync

UTC = timezone.utc
MSK = ZoneInfo("Europe/Moscow")
TOKEN = "123456789:" + "A" * 35
VPS = {"amount": 59000, "currency": "RUB", "category": "server"}


class FakeApi:
    """Вместо Telegram: запоминает вызовы и отвечает как Bot API."""

    def __init__(self):
        self.calls: list[tuple[str, dict]] = []
        self.next_id = 1000
        self.fail: Exception | None = None

    def call(self, method, http_timeout=None, **params):
        self.calls.append((method, params))
        if self.fail is not None:
            raise self.fail
        if method == "sendMessage":
            self.next_id += 1
            return {"message_id": self.next_id}
        return True

    def sent(self) -> list[dict]:
        return [p for m, p in self.calls if m == "sendMessage"]

    def edits(self) -> list[dict]:
        return [p for m, p in self.calls if m == "editMessageText"]

    def answers(self) -> list[str]:
        return [p.get("text") for m, p in self.calls if m == "answerCallbackQuery"]


def iso(moment: datetime) -> str:
    return moment.astimezone(UTC).isoformat()


@pytest.fixture
def bot(client):
    """Бот настроен, привязок от прошлых проверок нет."""
    from fmn.db import connection
    from fmn.telegram import store

    with connection() as conn:
        conn.execute("delete from telegram_links")
        conn.execute("delete from telegram_sent")
        store.save_token(conn, TOKEN)
        store.set_username(conn, "fmn_test_bot")
    return FakeApi()


@pytest.fixture
def user(client, make_user):
    login = make_user(f"tg_{uuid.uuid4().hex[:8]}")
    return login, device(client, login, "Samsung S23+")


def message(chat_id: int, text: str, kind: str = "private") -> dict:
    return {"message": {"message_id": 1, "chat": {"id": chat_id, "type": kind}, "text": text}}


def link(client, api, headers, chat_id: int, summary: bool = False) -> None:
    """Привязать чат. Сводку по умолчанию выключаем: иначе проверка, попавшая
    на утро по Москве, получила бы лишнее сообщение."""
    from fmn.telegram import updates

    reply = client.post("/api/v1/telegram/link", headers=headers)
    assert reply.status_code == 200, reply.text
    url = reply.json()["url"]
    assert url.startswith("https://t.me/fmn_test_bot?start=")
    updates.handle(api, message(chat_id, "/start " + url.split("start=", 1)[1]))
    if not summary:
        client.put("/api/v1/telegram/settings", headers=headers,
                   json={"payments": True, "tasks": True, "summary": False, "summary_at": "09:00"})


def tick(api, now):
    from fmn.telegram import notify

    return notify.tick(api, now)


def press(api, sent_message: dict, chat_id: int, data: str, now=None):
    """Нажать кнопку под сообщением так, как это пришлёт Telegram."""
    from fmn.telegram import updates

    text = sent_message["text"]
    updates.handle(api, {"callback_query": {
        "id": str(uuid.uuid4()), "data": data,
        "message": {"message_id": 1, "chat": {"id": chat_id, "type": "private"},
                    "text": text.replace("<b>", "").replace("</b>", "")},
    }}, now)


# -------------------------------------------------------------------- привязка

def test_link_needs_a_configured_bot(client, user):
    from fmn.db import connection

    with connection() as conn:
        conn.execute("delete from telegram_bot")
    _, headers = user
    assert client.get("/api/v1/telegram", headers=headers).json()["available"] is False
    assert client.post("/api/v1/telegram/link", headers=headers).status_code == 409


def test_linking_by_the_one_time_link(client, bot, user):
    login, headers = user
    link(client, bot, headers, 5551, summary=True)
    state = client.get("/api/v1/telegram", headers=headers).json()
    assert state == {"available": True, "bot": "@fmn_test_bot", "linked": True,
                     "settings": {"payments": True, "tasks": True, "summary": True, "summary_at": "09:00:00",
                                  "ai": True}}
    assert login in bot.sent()[-1]["text"]


def test_code_works_once_and_only_in_time(client, bot, user):
    from fmn.telegram import updates

    _, headers = user
    url = client.post("/api/v1/telegram/link", headers=headers).json()["url"]
    code = url.split("start=", 1)[1]
    updates.handle(bot, message(5552, "/start " + code))
    updates.handle(bot, message(5553, "/start " + code))
    assert "устарела" in bot.sent()[-1]["text"]

    url = client.post("/api/v1/telegram/link", headers=headers).json()["url"]
    late = datetime.now(UTC) + timedelta(minutes=16)
    updates.handle(bot, message(5554, "/start " + url.split("start=", 1)[1]), late)
    assert "устарела" in bot.sent()[-1]["text"]


def test_link_code_is_stored_only_as_hash(client, bot, user, sql):
    _, headers = user
    code = client.post("/api/v1/telegram/link", headers=headers).json()["url"].split("start=", 1)[1]
    for row in sql.execute("select code_hash from telegram_link_codes").fetchall():
        assert code.encode() not in bytes(row["code_hash"])


def test_strangers_and_groups(client, bot):
    from fmn.telegram import updates

    updates.handle(bot, message(7771, "/start"))
    updates.handle(bot, message(7771, "привет"))
    assert len(bot.sent()) == 1 and "личный бот" in bot.sent()[0]["text"]
    updates.handle(bot, message(-100500, "/summary", kind="group"))
    assert len(bot.sent()) == 1


def test_unlink_from_the_app_and_from_the_chat(client, bot, user):
    from fmn.telegram import updates

    _, headers = user
    link(client, bot, headers, 5561)
    assert client.delete("/api/v1/telegram/link", headers=headers).status_code == 204
    assert client.get("/api/v1/telegram", headers=headers).json()["linked"] is False

    link(client, bot, headers, 5561)
    updates.handle(bot, message(5561, "/stop"))
    assert client.get("/api/v1/telegram", headers=headers).json()["linked"] is False


def test_settings_are_saved(client, bot, user):
    _, headers = user
    body = {"payments": True, "tasks": False, "summary": True, "summary_at": "07:30"}
    state = client.put("/api/v1/telegram/settings", headers=headers, json=body).json()
    assert state["settings"]["tasks"] is False and state["settings"]["summary_at"] == "07:30:00"


# ---------------------------------------------------------------- напоминания

def test_task_reminder_comes_once_with_done_button(client, bot, user):
    _, headers = user
    link(client, bot, headers, 5571)
    now = datetime.now(UTC).replace(microsecond=0)
    item = new_item(title="Позвонить <поставщику>", deadline_at=iso(now + timedelta(minutes=15)),
                    reminders=[15, 0], priority="normal")
    sync(client, headers, changes=[change(item)])
    before = len(bot.sent())
    assert tick(bot, now + timedelta(seconds=5)) == 1
    assert tick(bot, now + timedelta(seconds=40)) == 0
    sent = bot.sent()[before]
    assert "Через 15 минут" in sent["text"]
    assert "&lt;поставщику&gt;" in sent["text"]  # заголовок экранирован
    assert sent["reply_markup"]["inline_keyboard"][0][0]["text"] == "✅ Готово"


def test_payment_reminder_has_amount_and_paid_button(client, bot, user):
    _, headers = user
    link(client, bot, headers, 5572)
    now = datetime.now(UTC).replace(microsecond=0)
    item = new_item(title="VPS Timeweb", deadline_at=iso(now + timedelta(days=3)),
                    reminders=[3 * 1440, 1440, 0], money=VPS)
    sync(client, headers, changes=[change(item)])
    before = len(bot.sent())
    assert tick(bot, now + timedelta(seconds=5)) == 1
    sent = bot.sent()[before]
    assert "Платёж через 3 дня" in sent["text"] and "590" in sent["text"] and "₽" in sent["text"]
    assert sent["reply_markup"]["inline_keyboard"][0][0]["text"] == "✅ Оплачено"


def test_switched_off_kinds_are_not_sent(client, bot, user):
    _, headers = user
    link(client, bot, headers, 5573)
    client.put("/api/v1/telegram/settings", headers=headers,
               json={"payments": False, "tasks": False, "summary": False, "summary_at": "09:00"})
    now = datetime.now(UTC).replace(microsecond=0)
    sync(client, headers, changes=[
        change(new_item(deadline_at=iso(now + timedelta(minutes=15)), reminders=[15])),
        change(new_item(deadline_at=iso(now + timedelta(minutes=15)), reminders=[15], money=VPS)),
    ])
    assert tick(bot, now + timedelta(seconds=5)) == 0


def test_quiet_hours_send_silently_except_critical(client, bot, user, sql):
    login, headers = user
    link(client, bot, headers, 5574)
    sql.execute("update users set quiet_enabled = true, quiet_from = '00:00', quiet_to = '23:59' where login = %s",
                (login,))
    now = datetime.now(UTC).replace(microsecond=0)
    sync(client, headers, changes=[
        change(new_item(title="обычная", deadline_at=iso(now + timedelta(minutes=15)), reminders=[15])),
        change(new_item(title="критичная", deadline_at=iso(now + timedelta(minutes=15)), reminders=[15],
                        priority="critical")),
    ])
    before = len(bot.sent())
    tick(bot, now + timedelta(seconds=5))
    silent = {("критичная" in s["text"]): s.get("disable_notification") for s in bot.sent()[before:]}
    assert silent == {False: True, True: None}


def test_overdue_payment_reminds_once_a_day(client, bot, user):
    _, headers = user
    link(client, bot, headers, 5575)
    today = datetime.now(MSK).date()
    deadline = datetime.combine(today - timedelta(days=2), time(10, 0), tzinfo=MSK)
    item = new_item(title="Домен", deadline_at=iso(deadline), reminders=[1440, 0], money=VPS)
    sync(client, headers, changes=[change(item)])
    at = datetime.combine(today, time(10, 5), tzinfo=MSK)
    before = len(bot.sent())
    assert tick(bot, at) == 1
    assert tick(bot, at + timedelta(hours=2)) == 0
    assert "Просрочен платёж" in bot.sent()[before]["text"]
    early = datetime.combine(today + timedelta(days=1), time(9, 0), tzinfo=MSK)
    assert tick(bot, early) == 0  # ещё не время суток срока


def test_morning_summary_once(client, bot, user):
    _, headers = user
    link(client, bot, headers, 5576, summary=True)
    today = datetime.now(MSK).date()
    morning = datetime.combine(today, time(9, 10), tzinfo=MSK)
    sync(client, headers, changes=[
        change(new_item(title="Собрать ПК Петрову", deadline_at=iso(datetime.combine(today, time(15, 0), tzinfo=MSK)),
                        reminders=[])),
        change(new_item(title="Хостинг", deadline_at=iso(datetime.combine(today + timedelta(days=2), time(10, 0),
                                                                          tzinfo=MSK)), reminders=[], money=VPS)),
    ])
    before = len(bot.sent())
    assert tick(bot, morning) == 1
    assert tick(bot, morning + timedelta(minutes=30)) == 0
    text = bot.sent()[before]["text"]
    assert "Доброе утро" in text and "15:00 Собрать ПК Петрову" in text and "Хостинг" in text and "590" in text


def test_summary_on_request(client, bot, user):
    from fmn.telegram import updates

    _, headers = user
    link(client, bot, headers, 5577)
    updates.handle(bot, message(5577, "/summary"))
    assert "Доброе утро" in bot.sent()[-1]["text"]


def test_blocked_bot_unlinks_the_chat(client, bot, user):
    from fmn.telegram.client import Forbidden

    _, headers = user
    link(client, bot, headers, 5578)
    now = datetime.now(UTC).replace(microsecond=0)
    sync(client, headers, changes=[change(new_item(deadline_at=iso(now + timedelta(minutes=15)), reminders=[15]))])
    bot.fail = Forbidden(403, "Forbidden: bot was blocked by the user")
    assert tick(bot, now + timedelta(seconds=5)) == 0
    bot.fail = None
    assert client.get("/api/v1/telegram", headers=headers).json()["linked"] is False


# ---------------------------------------------------------------------- кнопки

def test_done_closes_a_task_and_undo_brings_it_back(client, bot, user, make_user):
    login, headers = user
    pc = device(client, login, "Рабочий ПК")
    link(client, bot, headers, 5581)
    now = datetime.now(UTC).replace(microsecond=0)
    item = new_item(title="Отправить счёт", deadline_at=iso(now + timedelta(minutes=15)), reminders=[15])
    sync(client, headers, changes=[change(item)])
    tick(bot, now + timedelta(seconds=5))
    sent = bot.sent()[-1]
    data = sent["reply_markup"]["inline_keyboard"][0][0]["callback_data"]

    press(bot, sent, 5581, data, now + timedelta(seconds=30))
    got = pull_all(client, pc)[0][item["id"]]
    assert got["status"] == "done"
    edit = bot.edits()[-1]
    assert re.search(r"\n\n✅ Готово · \d\d:\d\d$", edit["text"]), edit["text"]
    undo = edit["reply_markup"]["inline_keyboard"][0][0]
    assert undo["text"] == "↩️ Отменить"

    press(bot, {"text": edit["text"]}, 5581, undo["callback_data"], now + timedelta(minutes=1))
    assert pull_all(client, pc)[0][item["id"]]["status"] == "planned"
    assert "✅ Готово" not in bot.edits()[-1]["text"]
    assert bot.edits()[-1]["reply_markup"]["inline_keyboard"][0][0]["callback_data"] == data


def test_paid_moves_a_recurring_payment_and_records_the_expense(client, bot, user, sql):
    login, headers = user
    pc = device(client, login, "Рабочий ПК")
    link(client, bot, headers, 5582)
    now = datetime.now(UTC).replace(microsecond=0)
    deadline = now + timedelta(days=1)
    monthly = {"freq": "month", "every": 1, "days": [], "anchor": iso(deadline)}
    item = new_item(title="VPS Timeweb", deadline_at=iso(deadline), reminders=[1440], money=VPS,
                    repeat=monthly, history=[])
    sync(client, headers, changes=[change(item)])
    tick(bot, now + timedelta(seconds=5))
    sent = bot.sent()[-1]
    press(bot, sent, 5582, sent["reply_markup"]["inline_keyboard"][0][0]["callback_data"], now + timedelta(minutes=1))

    seen = pull_all(client, pc)[0]
    payment = seen[item["id"]]
    assert payment["status"] in ("planned", "active")
    assert datetime.fromisoformat(payment["deadline_at"]) > deadline
    assert [h["done"] for h in payment["history"]] == [True]
    expenses = [i for i in seen.values() if (i.get("money") or {}).get("of") == item["id"]]
    assert len(expenses) == 1
    expense = expenses[0]
    assert expense["status"] == "done" and expense["money"]["amount"] == 59000 and expense["deadline_at"] is None
    assert "Оплачено" in bot.answers()[-1] and "следующий раз" in bot.answers()[-1]
    # Звонящие устройства видят ответ.
    acks = sql.execute("select action, device_id from reminder_acks where item_id = %s", (item["id"],)).fetchall()
    assert acks == [{"action": "done", "device_id": None}]

    edit = bot.edits()[-1]
    press(bot, {"text": edit["text"]}, 5582, edit["reply_markup"]["inline_keyboard"][0][0]["callback_data"],
          now + timedelta(minutes=2))
    after, _ = pull_all(client, pc)
    assert datetime.fromisoformat(after[item["id"]]["deadline_at"]) == deadline
    assert after[item["id"]]["history"] == []
    # Трата, записанная кнопкой, удалена: новое устройство её не получает.
    assert expense["id"] not in pull_all(client, device(client, login, "Новый"))[0]
    assert sql.execute("select count(*) as n from items where id = %s", (expense["id"],)).fetchone()["n"] == 0


def test_second_press_and_moved_item_do_nothing(client, bot, user):
    login, headers = user
    link(client, bot, headers, 5583)
    now = datetime.now(UTC).replace(microsecond=0)
    item = new_item(title="Заказать кулер", deadline_at=iso(now + timedelta(minutes=15)), reminders=[15])
    sync(client, headers, changes=[change(item)])
    tick(bot, now + timedelta(seconds=5))
    sent = bot.sent()[-1]
    data = sent["reply_markup"]["inline_keyboard"][0][0]["callback_data"]
    press(bot, sent, 5583, data, now + timedelta(seconds=20))
    press(bot, sent, 5583, data, now + timedelta(seconds=25))
    assert bot.answers()[-1] == "Уже отмечено"


def test_forged_buttons_are_ignored(client, bot, user, make_user):
    _, headers = user
    link(client, bot, headers, 5584)
    other_login = make_user(f"tg_{uuid.uuid4().hex[:8]}")
    other = device(client, other_login, "чужой")
    link(client, bot, other, 5585)
    now = datetime.now(UTC).replace(microsecond=0)
    item = new_item(title="Чужое", deadline_at=iso(now + timedelta(minutes=15)), reminders=[15])
    sync(client, headers, changes=[change(item)])
    tick(bot, now + timedelta(seconds=5))
    sent = [s for s in bot.sent() if s["chat_id"] == 5584][-1]
    data = sent["reply_markup"]["inline_keyboard"][0][0]["callback_data"]

    press(bot, sent, 5585, data, now)            # чужой чат с настоящими данными кнопки
    press(bot, sent, 5584, "d:999999999", now)   # несуществующее сообщение
    press(bot, sent, 5584, "x:'; drop", now)     # мусор
    press(bot, sent, 9999, data, now)            # непривязанный чат
    assert bot.answers()[-4:] == ["Уже отмечено", "Уже отмечено", "Кнопка устарела",
                                  "Этот чат больше не подключён к forgetmenot"]
    assert pull_all(client, headers)[0][item["id"]]["status"] == "planned"


def test_relinked_chat_cannot_press_buttons_of_the_old_one(client, bot, user):
    _, headers = user
    link(client, bot, headers, 5586)
    now = datetime.now(UTC).replace(microsecond=0)
    item = new_item(title="Старый чат", deadline_at=iso(now + timedelta(minutes=15)), reminders=[15])
    sync(client, headers, changes=[change(item)])
    tick(bot, now + timedelta(seconds=5))
    sent = bot.sent()[-1]
    data = sent["reply_markup"]["inline_keyboard"][0][0]["callback_data"]
    link(client, bot, headers, 5587)  # подключили другой чат — старый отвязан

    press(bot, sent, 5586, data, now)  # в старом чате
    press(bot, sent, 5587, data, now)  # в новом — данными кнопки из старого
    assert bot.answers()[-2:] == ["Этот чат больше не подключён к forgetmenot", "Уже отмечено"]
    assert pull_all(client, headers)[0][item["id"]]["status"] == "planned"


# ---------------------------------------------------------------------- токен

def test_token_is_stored_encrypted(client, bot, sql):
    row = sql.execute("select token_enc from telegram_bot").fetchone()
    assert TOKEN.encode() not in bytes(row["token_enc"])
    assert b"AAAAAAAAAA" not in bytes(row["token_enc"])


def test_token_command_refuses_garbage(client, monkeypatch):
    from fmn import cli

    monkeypatch.setattr("getpass.getpass", lambda prompt="": "не токен")
    with pytest.raises(SystemExit):
        cli.main(["telegram-token"])


def test_disable_user_and_passwd_unlink_telegram(client, bot, user):
    from fmn import cli

    login, headers = user
    link(client, bot, headers, 5591)
    cli.main(["passwd", login, "--password", "новый пароль на двенадцать"])
    from fmn.db import connection
    from fmn.telegram import store

    with connection() as conn:
        assert store.link_by_chat(conn, 5591) is None
