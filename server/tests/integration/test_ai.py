"""Запрос к ИИ из задачи (этап 7) на живом PostgreSQL. Нейросеть — поддельная:
вместо HTTPS-запроса подставляется ответ (net.post_json), всё остальное настоящее —
синхронизация, очередь, шифрование, сервис с повторами, Telegram."""

from __future__ import annotations

import json
import logging
import uuid
from datetime import datetime, timedelta, timezone

import pytest

from .test_sync import change, device, new_item, pull_all, sync
from .test_telegram import FakeApi, bot, link  # noqa: F401 — фикстура bot нужна проверке Telegram

UTC = timezone.utc
HOME_KEY = "home-key-0123456789abcdef"
ANSWER = "## План\n- Купить блок питания на 750 Вт\n- Проверить совместимость"


SECRET_REASONING = "Скрытое рассуждение модели про блок питания. " * 40


def ask(prompt: str = "Подбери блок питания", provider: str | None = None, at: datetime | None = None,
        mode: str | None = None) -> dict:
    request = {"prompt": prompt, "provider": provider, "id": str(uuid.uuid4()),
               "at": (at or datetime.now(UTC)).isoformat()}
    if mode is not None:
        request["mode"] = mode
    return request


@pytest.fixture(autouse=True)
def public_names(monkeypatch):
    """Имена в проверках разрешаются в публичный адрес, IP-адреса — как есть."""
    from fmn.ai import net

    real = net.resolve

    def resolve(host, port, private_ok=()):
        if host.replace(".", "").isdigit() or ":" in host:
            return real(host, port, private_ok)
        return ["93.184.215.14"]

    monkeypatch.setattr(net, "resolve", resolve)


@pytest.fixture
def user(client, make_user):
    login = make_user(f"ai_{uuid.uuid4().hex[:8]}")
    return login, device(client, login, "Samsung S23+")


@pytest.fixture
def ai_user(client, user):
    from fmn import cli

    login, headers = user
    cli.main(["ai-enable", login])
    reply = client.put("/api/v1/ai/providers/home", headers=headers, json={
        "title": "Домашний Qwen", "base_url": "https://ai.example.com/v1/", "model": "qwen4-notes", "key": HOME_KEY,
    })
    assert reply.status_code == 200, reply.text
    return login, headers


@pytest.fixture
def only_mine(sql):
    """Очередь общая на всех пользователей: прочие запросы снимаем, чтобы брать свой."""
    def keep(item_id: str) -> None:
        sql.execute("update ai_jobs set status = 'cancelled' where status in ('queued', 'waiting') and item_id <> %s",
                    (item_id,))
        sql.execute("update ai_jobs set next_try_at = now() - interval '1 second' where item_id = %s", (item_id,))
    return keep


def openai_reply(text: str = ANSWER, finish: str = "stop", status: int = 200):
    body = {"model": "qwen4-notes", "choices": [{"index": 0, "finish_reason": finish,
                                                 "message": {"role": "assistant", "content": text}}],
            "usage": {"prompt_tokens": 120, "completion_tokens": 40}}
    return status, {"content-type": "application/json"}, json.dumps(body).encode()


def thinking_reply(prompt_tokens: int = 812):
    """Модель потратила весь предел на рассуждения: finish_reason = length, текста нет."""
    body = {"model": "qwen4-notes", "choices": [{"index": 0, "finish_reason": "length", "message": {
        "role": "assistant", "content": "", "reasoning_content": SECRET_REASONING}}],
        "usage": {"prompt_tokens": prompt_tokens, "completion_tokens": 4096}}
    return 200, {"content-type": "application/json"}, json.dumps(body).encode()


def one_by_one(*outcomes):
    queue = list(outcomes)
    return lambda: queue.pop(0)


def fake_post(monkeypatch, outcome, seen: list | None = None):
    from fmn.ai import net

    def post_json(url, headers, body, *, timeout, private_ok=(), context=None, on_connected=None, **_):
        if seen is not None:
            seen.append({"url": url, "headers": headers, "body": json.loads(body), "timeout": timeout})
        result = outcome() if callable(outcome) else outcome
        if isinstance(result, Exception):
            raise result
        if on_connected is not None:
            on_connected()
        return result

    monkeypatch.setattr(net, "post_json", post_json)


def run_once(provider: str = "home") -> dict | None:
    from fmn.ai import service, store
    from fmn.db import connection

    with connection() as conn:
        job = store.claim(conn, provider)
    if job is not None:
        service.process(job)
    return job


def item_on(client, headers, item_id: str) -> dict:
    return pull_all(client, headers)[0][item_id]


def jobs(sql, item_id: str) -> list[dict]:
    return sql.execute("select * from ai_jobs where item_id = %s order by id", (item_id,)).fetchall()


# --------------------------------------------------------------- настройки

def test_off_until_the_owner_enables_it(client, user, sql):
    _, headers = user
    assert client.get("/api/v1/ai", headers=headers).json() == {
        "enabled": False, "default_provider": "home", "providers": [], "per_hour": 0}
    assert client.put("/api/v1/ai/providers/deepseek", headers=headers, json={"key": "sk-1234567890"}).status_code == 403
    item = new_item(ai=ask())
    reply = sync(client, headers, changes=[change(item)])
    result = reply["results"][0]["item"]["ai_result"]
    assert result["status"] == "failed" and "не включён" in result["error"]
    assert jobs(sql, item["id"]) == []


def test_keys_are_write_only_and_encrypted(client, ai_user, sql):
    _, headers = ai_user
    reply = client.put("/api/v1/ai/providers/deepseek", headers=headers, json={"key": "Bearer sk-deep-0123456789"})
    assert reply.status_code == 200
    assert "sk-deep" not in reply.text and HOME_KEY not in reply.text
    state = {p["id"]: p for p in reply.json()["providers"]}
    assert state["deepseek"]["key_set"] and state["deepseek"]["ready"]
    assert state["deepseek"]["model"] == "deepseek-v4-pro"
    assert state["home"] == {**state["home"], "title": "Домашний Qwen", "base_url": "https://ai.example.com/v1",
                             "model": "qwen4-notes", "key_set": True, "ready": True, "custom": True}
    assert not state["claude"]["ready"]
    for row in sql.execute("select settings_enc, key_enc from ai_providers").fetchall():
        raw = bytes(row["settings_enc"]) + bytes(row["key_enc"] or b"")
        assert b"sk-deep" not in raw and HOME_KEY.encode() not in raw and b"ai.example.com" not in raw
    # Без поля key ключ остаётся, пустой — убирается.
    client.put("/api/v1/ai/providers/deepseek", headers=headers, json={"model": "deepseek-flash"})
    state = {p["id"]: p for p in client.get("/api/v1/ai", headers=headers).json()["providers"]}
    assert state["deepseek"]["key_set"] and state["deepseek"]["model"] == "deepseek-flash"
    client.put("/api/v1/ai/providers/deepseek", headers=headers, json={"key": ""})
    state = {p["id"]: p for p in client.get("/api/v1/ai", headers=headers).json()["providers"]}
    assert not state["deepseek"]["key_set"] and not state["deepseek"]["ready"]


def test_addresses_are_checked(client, ai_user):
    _, headers = ai_user
    for url, word in (("http://ai.example.com/v1", "https"), ("https://10.0.0.5/v1", "внутреннюю"),
                      ("https://ai.example.com/v1/chat/completions", "без /chat/completions"),
                      ("https://user:pw@ai.example.com/v1", "Логин")):
        reply = client.put("/api/v1/ai/providers/home", headers=headers, json={"base_url": url})
        assert reply.status_code == 422 and word in reply.text, (url, reply.text)
    # Адрес облака не меняется — только свой сервер.
    reply = client.put("/api/v1/ai/providers/claude", headers=headers,
                       json={"base_url": "https://evil.example/v1", "key": "sk-ant-0123456789"})
    claude = {p["id"]: p for p in reply.json()["providers"]}["claude"]
    assert claude["base_url"] == "https://api.anthropic.com"
    assert client.put("/api/v1/ai/providers/glm", headers=headers, json={"model": "glm 5"}).status_code == 422
    assert client.put("/api/v1/ai/settings", headers=headers, json={"default_provider": "claude"}).json()[
        "default_provider"] == "claude"


# -------------------------------------------------------------- очередь

def test_request_is_queued_and_reaches_the_other_device(client, ai_user, sql):
    login, phone = ai_user
    pc = device(client, login, "Рабочий ПК")
    request = ask("Что выбрать: 750 или 850 Вт?")
    item = new_item(ai=request)
    reply = sync(client, phone, changes=[change(item)])
    result = reply["results"][0]
    assert result["result"] == "merged"
    assert result["item"]["ai_result"]["status"] == "queued"
    assert result["item"]["ai_result"]["request_id"] == request["id"]
    assert [(j["status"], j["provider"]) for j in jobs(sql, item["id"])] == [("queued", "home")]
    seen = item_on(client, pc, item["id"])
    assert seen["ai"]["prompt"] == "Что выбрать: 750 или 850 Вт?"
    assert seen["ai_result"]["status"] == "queued"
    # Запрос и задача в базе — шифротекстом, в очереди текстов нет.
    raw = sql.execute("select payload from items where id = %s", (item["id"],)).fetchone()["payload"]
    assert "750 или 850".encode() not in bytes(raw)
    assert all("750" not in str(v) for v in jobs(sql, item["id"])[0].values())


def test_same_request_once_new_one_replaces_old(client, ai_user, sql):
    _, phone = ai_user
    first = ask("Первый вопрос")
    item = new_item(ai=first)
    sync(client, phone, changes=[change(item)])
    created = item_on(client, phone, item["id"])
    sync(client, phone, changes=[change({**item, "title": "Новое название", "ai": first},
                                        base={**item, "ai": first}, base_rev=created["rev"])])
    assert len(jobs(sql, item["id"])) == 1

    second = ask("Второй вопрос")
    now = item_on(client, phone, item["id"])
    sync(client, phone, changes=[change({**item, "ai": second}, base={**item, "ai": first}, base_rev=now["rev"])])
    assert [j["status"] for j in jobs(sql, item["id"])] == ["cancelled", "queued"]
    assert item_on(client, phone, item["id"])["ai_result"]["request_id"] == second["id"]

    now = item_on(client, phone, item["id"])
    sync(client, phone, changes=[change({**item, "ai": None}, base={**item, "ai": second}, base_rev=now["rev"])])
    after = item_on(client, phone, item["id"])
    assert after["ai"] is None and after["ai_result"] is None
    assert [j["status"] for j in jobs(sql, item["id"])] == ["cancelled", "cancelled"]


def test_unconfigured_model_fails_at_once(client, ai_user, sql):
    _, phone = ai_user
    item = new_item(ai=ask(provider="claude"))
    result = sync(client, phone, changes=[change(item)])["results"][0]["item"]["ai_result"]
    assert result["status"] == "failed" and "Claude не настроен" in result["error"]
    assert jobs(sql, item["id"]) == []


def test_requests_per_hour(client, ai_user, monkeypatch):
    from fmn import config

    _, phone = ai_user
    monkeypatch.setenv("AI_REQUESTS_PER_HOUR", "2")
    config.reset_settings()
    try:
        results = [sync(client, phone, changes=[change(new_item(ai=ask()))])["results"][0]["item"]["ai_result"]
                   for _ in range(3)]
    finally:
        monkeypatch.delenv("AI_REQUESTS_PER_HOUR")
        config.reset_settings()
    assert [r["status"] for r in results] == ["queued", "queued", "failed"]
    assert "запросов к ИИ за час" in results[2]["error"]


def test_old_app_does_not_touch_the_request(client, ai_user, sql):
    _, phone = ai_user
    request = ask()
    item = new_item(ai=request)
    sync(client, phone, changes=[change(item)])
    now = item_on(client, phone, item["id"])
    old = {k: v for k, v in item.items() if k != "ai"}
    sync(client, phone, changes=[change({**old, "title": "Правка со старого телефона"}, base=old, base_rev=now["rev"])])
    after = item_on(client, phone, item["id"])
    assert after["title"] == "Правка со старого телефона"
    assert after["ai"]["id"] == request["id"] and after["ai_result"]["status"] == "queued"
    assert len(jobs(sql, item["id"])) == 1


def test_trash_cancels_the_request(client, ai_user, sql):
    _, phone = ai_user
    request = ask()
    item = new_item(ai=request)
    sync(client, phone, changes=[change(item)])
    now = item_on(client, phone, item["id"])
    trashed = {**item, "deleted_at": datetime.now(UTC).isoformat()}
    sync(client, phone, changes=[change(trashed, base=item, base_rev=now["rev"])])
    after = item_on(client, phone, item["id"])
    assert after["ai_result"]["status"] == "failed" and "корзине" in after["ai_result"]["error"]
    assert [j["status"] for j in jobs(sql, item["id"])] == ["cancelled"]


# --------------------------------------------------------------- сервис

def test_answer_reaches_every_device(client, ai_user, sql, monkeypatch, only_mine):
    login, phone = ai_user
    pc = device(client, login, "Рабочий ПК")
    request = ask("Подбери БП", at=datetime.now(UTC))
    item = new_item(title="Собрать ПК Петрову", body="Бюджет 150 тысяч", ai=request,
                    checklist=[{"id": str(uuid.uuid4()), "text": "Купить корпус", "done": False, "position": 0}])
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    seen: list = []
    fake_post(monkeypatch, openai_reply(), seen)
    assert run_once()["item_id"] == uuid.UUID(item["id"])

    call = seen[0]
    assert call["url"] == "https://ai.example.com/v1/chat/completions"
    assert call["headers"]["Authorization"] == "Bearer " + HOME_KEY
    assert call["body"]["model"] == "qwen4-notes" and call["timeout"] == 300
    user_text = call["body"]["messages"][1]["content"]
    assert "Задача: Собрать ПК Петрову" in user_text and "Бюджет 150 тысяч" in user_text
    assert "- [ ] Купить корпус" in user_text and user_text.endswith("Запрос:\nПодбери БП")

    result = item_on(client, pc, item["id"])["ai_result"]
    assert result["status"] == "done" and result["error"] is None
    answer = result["answer"]
    assert answer["text"] == ANSWER and answer["prompt"] == "Подбери БП" and answer["model"] == "qwen4-notes"
    assert (answer["finish"], answer["tokens_in"], answer["tokens_out"]) == ("stop", 120, 40)
    assert jobs(sql, item["id"])[0]["status"] == "done"
    raw = sql.execute("select payload from items where id = %s", (item["id"],)).fetchone()["payload"]
    assert "Купить блок питания".encode() not in bytes(raw)


def test_edit_returns_the_answer_written_meanwhile(client, ai_user, monkeypatch, only_mine):
    """Пока правка с устройства была в пути, сервер записал ответ — устройство получает его назад."""
    _, phone = ai_user
    request = ask()
    item = new_item(ai=request)
    sync(client, phone, changes=[change(item)])
    base = item_on(client, phone, item["id"])
    only_mine(item["id"])
    fake_post(monkeypatch, openai_reply("Ответ, записанный между обменами"))
    run_once()
    edited = {**item, "title": "Правка с телефона"}
    result = sync(client, phone, changes=[change(edited, base=item, base_rev=base["rev"])])["results"][0]
    assert result["result"] == "merged"
    assert result["item"]["title"] == "Правка с телефона"
    assert result["item"]["ai_result"]["answer"]["text"] == "Ответ, записанный между обменами"


def test_home_server_off_waits_without_churn(client, ai_user, sql, monkeypatch, only_mine):
    from fmn.ai import net

    _, phone = ai_user
    item = new_item(ai=ask())
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    fake_post(monkeypatch, lambda: net.NetError("connect", "Сервер не отвечает — не удалось подключиться.", True))
    run_once()
    job = jobs(sql, item["id"])[0]
    assert job["status"] == "waiting" and job["attempts"] == 1 and job["error_code"] == "connect"
    assert job["next_try_at"] > datetime.now(UTC) + timedelta(seconds=30)
    first = item_on(client, phone, item["id"])
    assert first["ai_result"]["status"] == "waiting"
    assert "компьютер выключен" in first["ai_result"]["error"]

    only_mine(item["id"])
    run_once()
    assert jobs(sql, item["id"])[0]["attempts"] == 2
    assert item_on(client, phone, item["id"])["rev"] == first["rev"]  # повтор не дёргает устройства

    # Компьютер включили — ответ пришёл.
    only_mine(item["id"])
    fake_post(monkeypatch, openai_reply("Готово"))
    run_once()
    assert item_on(client, phone, item["id"])["ai_result"]["answer"]["text"] == "Готово"


def test_wrong_key_is_not_retried(client, ai_user, sql, monkeypatch, only_mine):
    _, phone = ai_user
    item = new_item(ai=ask())
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    fake_post(monkeypatch, (401, {}, b'{"error": {"message": "Invalid API Key"}}'))
    run_once()
    assert jobs(sql, item["id"])[0]["status"] == "failed"
    result = item_on(client, phone, item["id"])["ai_result"]
    assert result["status"] == "failed" and "ключ не подошёл" in result["error"]


def test_cut_answer_is_kept_and_marked(client, ai_user, monkeypatch, only_mine):
    _, phone = ai_user
    item = new_item(ai=ask())
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    fake_post(monkeypatch, openai_reply("Начало длинного ответа", finish="length"))
    run_once()
    answer = item_on(client, phone, item["id"])["ai_result"]["answer"]
    assert answer["finish"] == "length" and answer["text"] == "Начало длинного ответа"


def test_question_changed_while_thinking(client, ai_user, sql, monkeypatch, only_mine):
    _, phone = ai_user
    first = ask("Первый")
    item = new_item(ai=first)
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    second = ask("Второй")

    def meanwhile():
        now = item_on(client, phone, item["id"])
        sync(client, phone, changes=[change({**item, "ai": second}, base={**item, "ai": first}, base_rev=now["rev"])])
        return openai_reply("Ответ на первый")

    fake_post(monkeypatch, meanwhile)
    run_once()
    result = item_on(client, phone, item["id"])["ai_result"]
    assert result["request_id"] == second["id"] and result["status"] == "queued"
    assert result["answer"]["request_id"] == first["id"] and result["answer"]["text"] == "Ответ на первый"
    assert [j["status"] for j in jobs(sql, item["id"])] == ["done", "queued"]


def test_gives_up_after_waiting_too_long(client, ai_user, sql, monkeypatch, only_mine):
    from fmn.ai import net

    _, phone = ai_user
    item = new_item(ai=ask())
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    sql.execute("update ai_jobs set created_at = now() - interval '8 days' where item_id = %s", (item["id"],))
    fake_post(monkeypatch, lambda: net.NetError("connect", "нет", True))
    run_once()
    assert jobs(sql, item["id"])[0]["status"] == "failed"
    assert "Не дождался" in item_on(client, phone, item["id"])["ai_result"]["error"]


def test_check_button(client, ai_user, monkeypatch):
    _, headers = ai_user
    seen: list = []
    fake_post(monkeypatch, openai_reply("Работает"), seen)
    reply = client.post("/api/v1/ai/providers/home/test", headers=headers).json()
    assert reply["ok"] and reply["text"] == "Работает" and reply["model"] == "qwen4-notes"
    assert "Задача" not in json.dumps(seen[0]["body"], ensure_ascii=False)  # данных пользователя нет
    # Проверка идёт обычным режимом — заодно видно, принимает ли сервер chat_template_kwargs.
    assert seen[0]["body"]["chat_template_kwargs"] == {"enable_thinking": False}
    fake_post(monkeypatch, (401, {}, b"{}"))
    reply = client.post("/api/v1/ai/providers/home/test", headers=headers).json()
    assert not reply["ok"] and "ключ не подошёл" in reply["error"]
    reply = client.post("/api/v1/ai/providers/claude/test", headers=headers).json()
    assert not reply["ok"] and "не настроен" in reply["error"]


def test_disable_drops_the_queue(client, ai_user, sql):
    from fmn import cli

    login, phone = ai_user
    item = new_item(ai=ask())
    sync(client, phone, changes=[change(item)])
    cli.main(["ai-disable", login])
    assert [j["status"] for j in jobs(sql, item["id"])] == ["cancelled"]
    assert client.get("/api/v1/ai", headers=phone).json()["enabled"] is False
    cli.main(["ai-status"])


def test_telegram_gets_the_answer(client, ai_user, bot, sql, monkeypatch, only_mine):  # noqa: F811
    from fmn.telegram import notify

    _, phone = ai_user
    link(client, bot, phone, 5701)
    item = new_item(title="Собрать ПК <Петрову>", ai=ask())
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    fake_post(monkeypatch, openai_reply())
    run_once()
    before = len(bot.sent())
    assert notify.tick(bot) >= 1
    message = [m for m in bot.sent()[before:] if "Ответ ИИ готов" in m["text"]][0]
    assert "Собрать ПК &lt;Петрову&gt;" in message["text"]
    assert "• Купить блок питания на 750 Вт" in message["text"] and "**" not in message["text"]
    assert notify.tick(bot) == 0  # второй раз не присылает

    client.put("/api/v1/telegram/settings", headers=phone,
               json={"payments": True, "tasks": True, "summary": False, "summary_at": "09:00", "ai": False})
    second = new_item(ai=ask())
    sync(client, phone, changes=[change(second)])
    only_mine(second["id"])
    run_once()
    before = len(bot.sent())
    notify.tick(bot)
    assert not [m for m in bot.sent()[before:] if "Ответ ИИ" in m["text"]]


# ------------------------------------------- свой сервер: режимы и повтор (0.8.1)

def test_standard_and_deep_modes(client, ai_user, monkeypatch, only_mine):
    login, phone = ai_user
    pc = device(client, login, "Рабочий ПК")
    seen: list = []
    fake_post(monkeypatch, openai_reply(), seen)

    plain = new_item(ai=ask("Коротко: что купить?"))
    sync(client, phone, changes=[change(plain)])
    only_mine(plain["id"])
    run_once()
    body = seen[-1]["body"]
    assert body["chat_template_kwargs"] == {"enable_thinking": False} and body["max_tokens"] == 4096
    assert seen[-1]["timeout"] == 300
    assert item_on(client, pc, plain["id"])["ai"]["mode"] == "standard"

    deep = new_item(ai=ask("Разбери подробно варианты сборки", mode="deep"))
    sync(client, phone, changes=[change(deep)])
    assert item_on(client, pc, deep["id"])["ai"]["mode"] == "deep"  # режим доходит до другого устройства
    only_mine(deep["id"])
    run_once()
    body = seen[-1]["body"]
    assert body["chat_template_kwargs"] == {"enable_thinking": True} and body["max_tokens"] == 16384
    assert seen[-1]["timeout"] == 900
    assert item_on(client, pc, deep["id"])["ai_result"]["answer"]["text"] == ANSWER


def test_reasoning_ate_the_limit_one_retry(client, ai_user, monkeypatch, only_mine, caplog):
    _, phone = ai_user
    item = new_item(ai=ask())
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    seen: list = []
    fake_post(monkeypatch, one_by_one(thinking_reply(), openai_reply("Ответ со второй попытки")), seen)
    caplog.set_level(logging.INFO, logger="fmn.ai")
    run_once()

    assert len(seen) == 2
    retry = seen[1]["body"]
    assert retry["chat_template_kwargs"] == {"enable_thinking": False}
    assert retry["max_tokens"] == 8192  # вдвое больше, окно позволяет
    answer = item_on(client, phone, item["id"])["ai_result"]["answer"]
    assert answer["text"] == "Ответ со второй попытки" and answer["finish"] == "stop"

    journal = "\n".join(r.getMessage() for r in caplog.records if r.name == "fmn.ai")
    for metric in ("finish_reason=length", "prompt_tokens=812", "completion_tokens=4096",
                   f"reasoning_content_chars={len(SECRET_REASONING)}", "content_chars=0", "попытка 2"):
        assert metric in journal, metric
    assert "Скрытое рассуждение" not in journal and HOME_KEY not in journal
    assert "Ответ со второй попытки" not in journal  # и текста ответа в журнале нет


def test_retry_happens_only_once(client, ai_user, sql, monkeypatch, only_mine):
    _, phone = ai_user
    item = new_item(ai=ask(mode="deep"))
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    seen: list = []
    fake_post(monkeypatch, thinking_reply(), seen)
    run_once()
    assert len(seen) == 2
    assert seen[0]["body"]["chat_template_kwargs"] == {"enable_thinking": True}
    assert seen[1]["body"]["chat_template_kwargs"] == {"enable_thinking": False}
    assert jobs(sql, item["id"])[0]["status"] == "failed"  # в очередь не вернулся
    result = item_on(client, phone, item["id"])["ai_result"]
    assert result["status"] == "failed" and "рассуждения" in result["error"]
    only_mine(item["id"])
    assert run_once() is None and len(seen) == 2


def test_no_retry_when_the_context_is_full(client, ai_user, sql, monkeypatch, only_mine):
    from fmn import config

    _, phone = ai_user
    item = new_item(ai=ask())
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    seen: list = []
    fake_post(monkeypatch, thinking_reply(prompt_tokens=7000), seen)
    monkeypatch.setenv("AI_HOME_CONTEXT_TOKENS", "8192")
    config.reset_settings()
    try:
        run_once()
    finally:
        monkeypatch.delenv("AI_HOME_CONTEXT_TOKENS")
        config.reset_settings()
    assert len(seen) == 1
    assert jobs(sql, item["id"])[0]["status"] == "failed"


def test_clouds_keep_their_settings(client, ai_user, monkeypatch, only_mine):
    _, phone = ai_user
    reply = client.put("/api/v1/ai/providers/deepseek", headers=phone, json={"key": "sk-deepseek-0123456789abcdef"})
    assert reply.status_code == 200, reply.text
    item = new_item(ai=ask(provider="deepseek", mode="deep"))
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    seen: list = []
    fake_post(monkeypatch, thinking_reply(), seen)
    run_once("deepseek")
    assert len(seen) == 1  # облаку повторов нет
    body = seen[0]["body"]
    assert "chat_template_kwargs" not in body and body["max_tokens"] == 16384 and seen[0]["timeout"] == 600


def test_deep_analysis_gateway_timeout_is_not_retried(client, ai_user, sql, monkeypatch, only_mine):
    _, phone = ai_user
    item = new_item(ai=ask(mode="deep"))
    sync(client, phone, changes=[change(item)])
    only_mine(item["id"])
    fake_post(monkeypatch, (504, {}, b"<html>Gateway Time-out</html>"))
    run_once()
    assert jobs(sql, item["id"])[0]["status"] == "failed"
    result = item_on(client, phone, item["id"])["ai_result"]
    assert result["status"] == "failed" and "504" in result["error"]


def test_old_app_keeps_deep_mode(client, ai_user, sql):
    _, phone = ai_user
    request = ask("Разбери подробно", mode="deep")
    item = new_item(ai=request)
    sync(client, phone, changes=[change(item)])
    now = item_on(client, phone, item["id"])
    # Приложение до 0.8.1: тот же запрос, но без поля mode.
    old_request = {k: v for k, v in request.items() if k != "mode"}
    edited = {**item, "title": "Правка со старого телефона", "ai": old_request}
    sync(client, phone, changes=[change(edited, base=now, base_rev=now["rev"])])
    after = item_on(client, phone, item["id"])
    assert after["title"] == "Правка со старого телефона"
    assert after["ai"]["mode"] == "deep" and after["ai"]["id"] == request["id"]
    assert len(jobs(sql, item["id"])) == 1  # новый запрос не появился


def test_unknown_mode_is_refused(client, ai_user, sql):
    _, phone = ai_user
    item = new_item(ai=ask("Разбери подробно", mode="turbo"))
    response = client.post("/api/v1/sync", headers=phone, json={"changes": [change(item)]})
    assert response.status_code == 422
    assert jobs(sql, item["id"]) == []
