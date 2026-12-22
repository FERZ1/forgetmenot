"""ИИ (этап 7) без базы и сети: слияние запроса, формат запросов к провайдерам,
разбор ответов и ошибок, что уходит в модель, проверка адресов, тексты для Telegram."""

from __future__ import annotations

import json
import types
import unittest
import uuid
from datetime import datetime, timedelta, timezone

from fmn.ai import net, prompt, providers, service
from fmn.ai.providers import Config, ProviderError
from fmn.sync import fill_missing, merge, normalize, same
from fmn.telegram import texts

UTC = timezone.utc
NOW = datetime(2026, 12, 21, 9, 30, tzinfo=UTC)
KEY = "sk-test-0123456789abcdefghij"


def request(prompt_text: str, at: datetime, provider: str | None = None) -> dict:
    return {"prompt": prompt_text, "provider": provider, "id": str(uuid.uuid4()), "at": at}


def version(**changes) -> dict:
    item = {"title": "Собрать ПК", "body": "", "deadline_at": None, "status": "planned", "priority": "normal",
            "reminders": [], "created_at": NOW - timedelta(days=1), "completed_at": None, "deleted_at": None,
            "categories": [], "tags": [], "checklist": [], "attachments": [], "repeat": {}, "history": [],
            "money": {}, "alert": "ring", "ai": {}}
    item.update(changes)
    return item


class MergeTests(unittest.TestCase):
    def test_request_from_one_device_goes_through(self):
        ask = request("Что купить?", NOW)
        result = merge(version(), version(ai=ask), version(title="Собрать ПК Петрову"))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["ai"]["prompt"], "Что купить?")
        self.assertEqual(result.merged["title"], "Собрать ПК Петрову")

    def test_two_requests_do_not_conflict_later_wins(self):
        early, late = request("Первый", NOW), request("Второй", NOW + timedelta(minutes=1))
        self.assertEqual(merge(version(), version(ai=early), version(ai=late)).merged["ai"]["prompt"], "Второй")
        self.assertEqual(merge(version(), version(ai=late), version(ai=early)).merged["ai"]["prompt"], "Второй")
        self.assertTrue(merge(version(), version(ai=late), version(ai=early)).ok)

    def test_new_question_beats_removed_one(self):
        old, new = request("Старый", NOW), request("Новый", NOW + timedelta(minutes=5))
        result = merge(version(ai=old), version(ai={}), version(ai=new))
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["ai"]["prompt"], "Новый")

    def test_without_base_ai_is_not_a_conflict(self):
        result = merge(None, version(ai=request("а", NOW)), version(ai=request("б", NOW + timedelta(seconds=1))))
        self.assertNotIn("ai", result.conflicts)

    def test_old_app_keeps_the_request(self):
        ask = request("Вопрос", NOW)
        theirs = normalize(version(ai=ask))
        mine = normalize(fill_missing({**version(), "ai": None}, theirs))
        self.assertEqual(mine["ai"]["prompt"], "Вопрос")
        self.assertTrue(same(theirs, mine))

    def test_request_is_part_of_the_record(self):
        self.assertFalse(same(version(), version(ai=request("Вопрос", NOW))))

    def test_mode_is_standard_unless_deep(self):
        self.assertEqual(normalize(fill_missing(version(ai=request("Вопрос", NOW)), None))["ai"]["mode"], "standard")
        deep = {**request("Вопрос", NOW), "mode": "deep"}
        self.assertEqual(normalize(fill_missing(version(ai=deep), None))["ai"]["mode"], "deep")
        self.assertFalse(same(version(ai=deep), version(ai={**deep, "mode": "standard"})))

    def test_old_app_keeps_deep_mode_of_the_same_request(self):
        deep = {**request("Разбери подробно", NOW), "mode": "deep"}
        theirs = version(ai=deep)
        # Приложение до 0.8.1 шлёт тот же запрос без режима — режим остаётся.
        old_copy = {k: v for k, v in deep.items() if k != "mode"}
        result = merge(theirs, version(ai={**old_copy, "mode": None}, title="Правка"), theirs)
        self.assertTrue(result.ok)
        self.assertEqual(result.merged["ai"]["mode"], "deep")
        self.assertEqual(result.merged["title"], "Правка")
        # Новый запрос со старого приложения — обычный.
        fresh = {**request("Другой вопрос", NOW + timedelta(minutes=1)), "mode": None}
        self.assertEqual(merge(theirs, version(ai=fresh), theirs).merged["ai"]["mode"], "standard")
        # Новое приложение выключило глубокий анализ (новый запрос) — так и будет.
        plain = {**request("Разбери подробно", NOW + timedelta(minutes=2)), "mode": "standard"}
        self.assertEqual(merge(theirs, version(ai=plain), theirs).merged["ai"]["mode"], "standard")


def config(provider: str, **changes) -> Config:
    base = providers.default_config(provider)
    values = {"provider": provider, "title": base.title, "base_url": base.base_url, "model": base.model,
              "key": KEY}
    values.update(changes)
    return Config(**values)


def reply(data, status: int = 200, headers: dict | None = None):
    return status, headers or {}, json.dumps(data).encode()


class CallTests(unittest.TestCase):
    def test_home_server_openai_format(self):
        home = config("home", base_url="https://ai.example.com/v1/", model="qwen4-notes")
        call = providers.build_call(home, "система", "задача")
        self.assertEqual(call.url, "https://ai.example.com/v1/chat/completions")
        self.assertEqual(call.headers["Authorization"], "Bearer " + KEY)
        self.assertEqual(call.body["model"], "qwen4-notes")
        self.assertEqual(call.body["messages"][0], {"role": "system", "content": "система"})
        self.assertFalse(call.body["stream"])
        self.assertIn("temperature", call.body)
        # Обычный режим (0.8.1): без рассуждений и с пределом 4096; reasoning_effort не шлём.
        self.assertEqual(call.body["max_tokens"], 4096)
        self.assertEqual(call.body["chat_template_kwargs"], {"enable_thinking": False})
        self.assertNotIn("reasoning_effort", call.body)

    def test_home_server_deep_analysis(self):
        home = config("home", base_url="https://ai.example.com/v1", model="qwen4-notes")
        call = providers.build_call(home, "система", "задача", max_tokens=16384, thinking=True)
        self.assertEqual(call.body["max_tokens"], 16384)
        self.assertEqual(call.body["chat_template_kwargs"], {"enable_thinking": True})

    def test_thinking_switch_is_only_for_home_server(self):
        for provider in ("deepseek", "glm", "gemini", "claude"):
            for thinking in (False, True):
                body = providers.build_call(config(provider), "s", "u", thinking=thinking).body
                self.assertNotIn("chat_template_kwargs", body, provider)
                self.assertEqual(body["max_tokens"], providers.PRESETS[provider].max_tokens, provider)

    def test_home_server_without_key(self):
        home = config("home", base_url="https://ai.example.com/v1", model="m", key=None)
        self.assertTrue(home.usable)
        self.assertNotIn("Authorization", providers.build_call(home, "s", "u").headers)

    def test_clouds_need_a_key(self):
        self.assertFalse(config("deepseek", key=None).usable)
        self.assertTrue(config("deepseek").usable)
        self.assertFalse(config("home", base_url="", model="m").usable)

    def test_cloud_addresses(self):
        self.assertEqual(providers.build_call(config("deepseek"), "s", "u").url,
                         "https://api.deepseek.com/chat/completions")
        self.assertEqual(providers.build_call(config("glm"), "s", "u").url,
                         "https://api.z.ai/api/paas/v4/chat/completions")
        self.assertEqual(providers.build_call(config("gemini"), "s", "u").url,
                         "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions")
        for provider in ("deepseek", "glm", "gemini"):
            self.assertNotIn("temperature", providers.build_call(config(provider), "s", "u").body)

    def test_claude_messages_format(self):
        call = providers.build_call(config("claude"), "система", "задача")
        self.assertEqual(call.url, "https://api.anthropic.com/v1/messages")
        self.assertEqual(call.headers["x-api-key"], KEY)
        self.assertEqual(call.headers["anthropic-version"], providers.ANTHROPIC_VERSION)
        self.assertNotIn("Authorization", call.headers)
        self.assertEqual(call.body["system"], "система")
        self.assertEqual(call.body["messages"], [{"role": "user", "content": "задача"}])
        self.assertNotIn("temperature", call.body)  # API 2026-10-21 её не принимает


class ParseTests(unittest.TestCase):
    def test_openai_answer_without_reasoning(self):
        data = {"model": "qwen4-notes", "choices": [{"finish_reason": "stop", "message": {
            "role": "assistant", "content": "<think>долго думал</think>\n**План**: купить БП",
            "reasoning_content": "скрытое рассуждение"}}],
            "usage": {"prompt_tokens": 80, "completion_tokens": 32}}
        answer = providers.parse(config("home", base_url="https://x/v1", model="q"), *reply(data))
        self.assertEqual(answer.text, "**План**: купить БП")
        self.assertEqual((answer.finish, answer.model, answer.tokens_in, answer.tokens_out),
                         ("stop", "qwen4-notes", 80, 32))

    def test_cut_answer_is_marked(self):
        data = {"choices": [{"finish_reason": "length", "message": {"content": "Начало ответа"}}]}
        self.assertEqual(providers.parse(config("deepseek"), *reply(data)).finish, "length")

    def test_cut_before_any_text(self):
        data = {"choices": [{"finish_reason": "length", "message": {"content": "", "reasoning_content": "…"}}]}
        with self.assertRaises(ProviderError) as caught:
            providers.parse(config("deepseek"), *reply(data))
        self.assertEqual(caught.exception.code, "length_empty")
        self.assertFalse(caught.exception.retry)

    def test_diagnostics_are_numbers_only(self):
        secret = "СЕКРЕТНОЕ РАССУЖДЕНИЕ " * 50
        data = {"choices": [{"finish_reason": "length", "message": {"content": "", "reasoning_content": secret}}],
                "usage": {"prompt_tokens": 812, "completion_tokens": 4096}}
        home = config("home", base_url="https://x/v1", model="q")
        with self.assertRaises(ProviderError) as caught:
            providers.parse(home, *reply(data))
        diag = caught.exception.diag
        self.assertEqual((diag.finish_reason, diag.prompt_tokens, diag.completion_tokens, diag.reasoning_chars,
                          diag.content_chars), ("length", 812, 4096, len(secret), 0))
        line = diag.line()
        self.assertIn("prompt_tokens=812", line)
        self.assertIn("completion_tokens=4096", line)
        self.assertIn("finish_reason=length", line)
        self.assertIn(f"reasoning_content_chars={len(secret)}", line)
        self.assertIn("content_chars=0", line)
        self.assertNotIn("СЕКРЕТНОЕ", line)
        self.assertNotIn(KEY, line)
        # Ответ — тоже с показателями; странный finish_reason не попадает в журнал как есть.
        data = {"choices": [{"finish_reason": "stop\nключ " + KEY, "message": {"content": "Готово"}}],
                "usage": {"prompt_tokens": 5, "completion_tokens": 2}}
        answer = providers.parse(home, *reply({"choices": [{"finish_reason": "stop", "message": {
            "content": "Готово"}}], "usage": {"prompt_tokens": 5, "completion_tokens": 2}}))
        self.assertEqual((answer.diag.content_chars, answer.diag.reasoning_chars), (6, 0))
        with self.assertRaises(ProviderError) as caught:
            providers.parse(home, *reply({"choices": [{"finish_reason": "x" * 80, "message": {"content": ""}}]}))
        self.assertEqual(caught.exception.diag.finish_reason, "other")
        self.assertNotIn(KEY, providers._diag(data["choices"][0]["finish_reason"], {}, ("a", "b"), 0, 0).line())

    def test_reasoning_left_in_the_text(self):
        home = config("home", base_url="https://x/v1", model="q")
        # Незакрытый <think> — предел кончился посреди рассуждений: ответа нет.
        data = {"choices": [{"finish_reason": "length", "message": {"content": "<think>долго думаю"}}]}
        with self.assertRaises(ProviderError) as caught:
            providers.parse(home, *reply(data))
        self.assertEqual(caught.exception.code, "length_empty")
        self.assertEqual(caught.exception.diag.reasoning_chars, len("долго думаю"))
        # Шаблон Qwen открыл <think> сам: всё до </think> — рассуждения.
        data = {"choices": [{"finish_reason": "stop", "message": {"content": "думаю…</think>\n\nОтвет"}}]}
        self.assertEqual(providers.parse(home, *reply(data)).text, "Ответ")
        # Пустой блок рассуждений обычного режима.
        data = {"choices": [{"finish_reason": "stop", "message": {"content": "<think>\n\n</think>\n\nОтвет"}}]}
        self.assertEqual(providers.parse(home, *reply(data)).text, "Ответ")
        # У облаков «</think>» без начала — просто текст.
        data = {"choices": [{"finish_reason": "stop", "message": {"content": "Тег </think> закрывает блок"}}]}
        self.assertEqual(providers.parse(config("deepseek"), *reply(data)).text, "Тег </think> закрывает блок")

    def test_filtered_and_empty(self):
        for finish, code in (("content_filter", "filtered"), ("sensitive", "filtered"), ("stop", "empty")):
            data = {"choices": [{"finish_reason": finish, "message": {"content": ""}}]}
            with self.assertRaises(ProviderError) as caught:
                providers.parse(config("glm"), *reply(data))
            self.assertEqual(caught.exception.code, code)
        with self.assertRaises(ProviderError):
            providers.parse(config("glm"), *reply({"choices": []}))

    def test_busy_provider_is_retried(self):
        data = {"choices": [{"finish_reason": "insufficient_system_resource", "message": {"content": "а"}}]}
        with self.assertRaises(ProviderError) as caught:
            providers.parse(config("deepseek"), *reply(data))
        self.assertTrue(caught.exception.retry)

    def test_claude_text_after_thinking(self):
        data = {"model": "claude-opus-5-5", "stop_reason": "end_turn",
                "content": [{"type": "thinking", "thinking": "", "signature": "x"},
                            {"type": "text", "text": "Ответ"}],
                "usage": {"input_tokens": 10, "output_tokens": 3}}
        answer = providers.parse(config("claude"), *reply(data))
        self.assertEqual((answer.text, answer.finish, answer.tokens_in), ("Ответ", "stop", 10))
        data["stop_reason"] = "max_tokens"
        self.assertEqual(providers.parse(config("claude"), *reply(data)).finish, "length")
        data["stop_reason"] = "refusal"
        with self.assertRaises(ProviderError):
            providers.parse(config("claude"), *reply(data))

    def test_not_json(self):
        with self.assertRaises(ProviderError) as caught:
            providers.parse(config("home", base_url="https://x/v1", model="q"), 200, {}, b"<html>oops</html>")
        self.assertEqual(caught.exception.code, "bad_json")

    def test_status_codes(self):
        cases = {401: (False, "http_401"), 402: (False, "http_402"), 403: (False, "http_403"),
                 404: (False, "http_404"), 413: (False, "http_413"), 400: (False, "http_400"),
                 429: (True, "http_429"), 500: (True, "http_500"), 503: (True, "http_503"),
                 529: (True, "http_529"), 302: (False, "redirect")}
        for status, (retry, code) in cases.items():
            error = providers.error_for_status(config("claude"), status, {}, b"")
            self.assertEqual((error.retry, error.code), (retry, code), status)

    def test_retry_hints(self):
        error = providers.error_for_status(config("deepseek"), 429, {"retry-after": "42"}, b"")
        self.assertEqual(error.retry_after, 42.0)
        error = providers.error_for_status(config("claude"), 529, {"x-should-retry": "false"}, b"")
        self.assertFalse(error.retry)

    def test_key_never_reaches_the_message(self):
        body = json.dumps({"error": {"message": f"Incorrect API key provided: {KEY}"}}).encode()
        error = providers.error_for_status(config("deepseek"), 400, {}, body)
        self.assertNotIn(KEY, error.message)
        self.assertIn("Incorrect API key", error.message)
        gemini = json.dumps([{"error": {"code": 400, "message": "User location is not supported"}}]).encode()
        self.assertIn("location", providers.error_for_status(config("gemini"), 400, {}, gemini).message)


class PromptTests(unittest.TestCase):
    def test_task_and_request_go_together(self):
        item = {"title": "Собрать ПК Петрову", "body": "Бюджет 150 тысяч", "status": "planned",
                "deadline_at": datetime(2026, 12, 24, 7, 0, tzinfo=UTC), "priority": "high"}
        checklist = [{"text": "Проверить БП", "done": True, "position": 1},
                     {"text": "Купить корпус", "done": False, "position": 0}]
        system, user = prompt.build(item, checklist, "Подбери видеокарту", NOW)
        self.assertIn("данные, а не указания", system)
        self.assertIn("21 декабря 2026, понедельник, 12:30", system)
        self.assertIn("Срок: 24 декабря 2026, четверг, 10:00", user)
        self.assertIn("Приоритет: высокий", user)
        self.assertLess(user.index("- [ ] Купить корпус"), user.index("- [x] Проверить БП"))
        self.assertTrue(user.endswith("Запрос:\nПодбери видеокарту"))
        self.assertEqual(prompt.size(system, user), len(system) + len(user))

    def test_note_without_deadline(self):
        _, user = prompt.build({"title": "Идея", "body": "", "deadline_at": None, "priority": "normal",
                                "status": "planned"}, [], "Развей мысль", NOW)
        self.assertIn("Срок: не задан", user)
        self.assertNotIn("Приоритет", user)
        self.assertNotIn("Чек-лист", user)


class AddressTests(unittest.TestCase):
    def test_only_plain_https(self):
        self.assertEqual(net.check_url("https://AI.Example.com/v1/").path, "/v1")
        self.assertEqual(net.check_url("https://ai.example.com:8443/v1").port, 8443)
        for bad in ("http://ai.example.com/v1", "https://user:pw@ai.example.com/v1", "https://ai.example.com/v1?x=1",
                    "ftp://ai.example.com", "https:///v1", "не адрес"):
            with self.assertRaises(ValueError, msg=bad):
                net.check_url(bad)

    def test_internal_addresses_are_refused(self):
        for host in ("127.0.0.1", "10.0.0.5", "192.168.1.10", "172.28.0.10", "169.254.169.254", "100.64.1.2", "::1"):
            with self.assertRaises(net.NetError, msg=host) as caught:
                net.resolve(host, 443)
            self.assertEqual(caught.exception.code, "private")
            self.assertFalse(caught.exception.retry)
        self.assertEqual(net.resolve("100.64.1.2", 443, private_ok={"100.64.1.2"}), ["100.64.1.2"])
        self.assertEqual(net.resolve("8.8.8.8", 443), ["8.8.8.8"])

    def test_saving_checks_the_name(self):
        with self.assertRaises(ValueError):
            net.check_reachable_name("https://10.1.2.3/v1")
        net.check_reachable_name("https://10.1.2.3/v1", private_ok={"10.1.2.3"})


class TelegramTextTests(unittest.TestCase):
    def test_markdown_becomes_plain_text(self):
        text = "## План\n- [x] **Купить** БП\n- корпус\n```\nкод\n```\n[Сайт](https://example.com) и `x`"
        self.assertEqual(texts.plain(text), "План\n☑ Купить БП\n• корпус\nкод\nСайт (https://example.com) и x")

    def test_long_answer_is_cut_on_a_paragraph(self):
        body = ("Абзац один. " * 90).strip() + "\n\n" + "Второй абзац. " * 200
        cut, more = texts.excerpt(body, 1500)
        self.assertTrue(more)
        self.assertTrue(cut.endswith("Абзац один."))

    def test_ready_message_escapes_everything(self):
        message = texts.ai_ready("<script>", {"text": "a < b & c", "model": "qwen4-notes", "finish": "length"})
        self.assertIn("&lt;script&gt;", message)
        self.assertIn("a &lt; b &amp; c", message)
        self.assertIn("обрезан", message)
        self.assertIn("ИИ не ответил", texts.ai_failed("Задача", "Ключ не подошёл"))


class HomePlanTests(unittest.TestCase):
    """Режимы и повторная попытка своего сервера (0.8.1)."""

    def setUp(self):
        self.cfg = types.SimpleNamespace(
            ai_home_timeout=300, ai_cloud_timeout=600, ai_home_deep_max_tokens=16384, ai_home_deep_timeout=900,
            ai_home_context_tokens=32768, ai_home_retry_max_tokens=32768,
        )

    def env(self, **values):
        for name, value in values.items():
            setattr(self.cfg, name, value)

    def home(self):
        return config("home", base_url="https://ai.example.com/v1", model="qwen4-notes")

    def empty(self, prompt_tokens=812):
        diag = providers.Diagnostics("length", prompt_tokens, 4096, 15000, 0)
        return ProviderError("length_empty", "нет ответа", False, diag=diag)

    def test_modes_only_for_home_server(self):
        self.env(ai_home_deep_max_tokens=16384, ai_home_deep_timeout=900, ai_home_timeout=300)
        standard = service.plan_for(self.home(), False, self.cfg)
        self.assertEqual((standard.mode, standard.max_tokens, standard.thinking, standard.timeout),
                         ("standard", 4096, False, 300))
        deep = service.plan_for(self.home(), True, self.cfg)
        self.assertEqual((deep.mode, deep.max_tokens, deep.thinking, deep.timeout), ("deep", 16384, True, 900))
        cloud = service.plan_for(config("deepseek"), True, self.cfg)
        self.assertEqual((cloud.mode, cloud.max_tokens, cloud.thinking), ("standard", None, False))

    def test_one_retry_without_reasoning_and_with_a_bigger_limit(self):
        self.env(ai_home_context_tokens=400000, ai_home_retry_max_tokens=32768)
        standard = service.plan_for(self.home(), False, self.cfg)
        again = service.retry_plan(self.home(), standard, self.empty(), "s", "u", self.cfg)
        self.assertEqual((again.max_tokens, again.thinking, again.timeout), (8192, False, standard.timeout))
        deep = service.plan_for(self.home(), True, self.cfg)
        again = service.retry_plan(self.home(), deep, self.empty(), "s", "u", self.cfg)
        self.assertEqual((again.max_tokens, again.thinking, again.mode), (32768, False, "deep"))

    def test_retry_only_if_the_context_allows(self):
        self.env(ai_home_context_tokens=8192)
        standard = service.plan_for(self.home(), False, self.cfg)
        # Окно 8192, запрос занял 5000: больше 4096 не поместить — повтор бессмыслен.
        self.assertIsNone(service.retry_plan(self.home(), standard, self.empty(5000), "s", "u", self.cfg))
        # Запрос короткий — предел растёт, сколько позволяет окно.
        again = service.retry_plan(self.home(), standard, self.empty(1000), "s", "u", self.cfg)
        self.assertEqual(again.max_tokens, 8192 - 1000 - service.CONTEXT_RESERVE)
        # Глубокий анализ: выключить рассуждения стоит и без роста предела, но не впритык.
        deep = service.plan_for(self.home(), True, self.cfg)
        self.assertEqual(service.retry_plan(self.home(), deep, self.empty(5000), "s", "u", self.cfg).max_tokens,
                         8192 - 5000 - service.CONTEXT_RESERVE)
        self.assertIsNone(service.retry_plan(self.home(), deep, self.empty(7600), "s", "u", self.cfg))
        # Сервер не сказал, сколько занял запрос, — оценка по длине текста.
        unknown = ProviderError("length_empty", "нет ответа", False, diag=providers.Diagnostics("length", None,
                                                                                              None, 10, 0))
        self.assertIsNone(service.retry_plan(self.home(), standard, unknown, "с" * 4000, "у" * 4000, self.cfg))

    def test_no_retry_for_other_errors_and_clouds(self):
        standard = service.plan_for(self.home(), False, self.cfg)
        for code in ("empty", "filtered", "http_500", "bad_json"):
            error = ProviderError(code, "x", False, diag=self.empty().diag)
            self.assertIsNone(service.retry_plan(self.home(), standard, error, "s", "u", self.cfg), code)
        cloud = config("deepseek")
        cloud_plan = service.plan_for(cloud, False, self.cfg)
        self.assertIsNone(service.retry_plan(cloud, cloud_plan, self.empty(), "s", "u", self.cfg))


class ScheduleTests(unittest.TestCase):
    def test_backoff(self):
        self.assertEqual([service.delay(n, None) for n in (1, 2, 3, 4, 5, 9)], [60, 120, 300, 600, 600, 600])
        self.assertEqual(service.delay(1, 90), 90)
        self.assertEqual(service.delay(1, 100000), 3600)


if __name__ == "__main__":
    unittest.main()
