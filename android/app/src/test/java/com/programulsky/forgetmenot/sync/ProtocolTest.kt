package com.programulsky.forgetmenot.sync

import com.programulsky.forgetmenot.domain.AiProviderChange
import com.programulsky.forgetmenot.domain.AiRequest
import com.programulsky.forgetmenot.domain.AiResult
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.HistoryEntry
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.ServerInfo
import com.programulsky.forgetmenot.domain.Status
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalTime

/**
 * Формат обмена с сервером. Образец ответа снят с настоящего сервера
 * (server/fmn/schemas.py: SyncResponse) — с кириллицей, кавычками,
 * переносом строки, микросекундами во времени и пустыми полями.
 */
class ProtocolTest {
    private val reply = """
        {"instance_id": "7b057bde-f021-470f-8aef-b4f8d1fc5916", "reset": false,
         "results": [
           {"id": "abc2bb03-3977-44bb-b5a7-9c6f6136dca2", "result": "ok", "rev": 4, "item": null, "detail": null},
           {"id": "11111111-2222-4333-8444-555555555555", "result": "conflict", "rev": 7,
            "item": {"id": "11111111-2222-4333-8444-555555555555", "title": "Версия ПК", "body": "", "deadline_at": null,
                     "status": "planned", "priority": "normal", "reminders": [], "created_at": "2026-12-17T10:00:00Z",
                     "updated_at": "2026-12-17T11:00:00.500000Z", "completed_at": null, "deleted_at": null, "rev": 7, "updated_by": "ПК"},
            "detail": "title"},
           {"id": "99999999-2222-4333-8444-555555555555", "result": "conflict", "rev": null, "item": null,
            "detail": "удалена навсегда на другом устройстве"}],
         "deletion_results": [{"id": "5da42f30-d3fe-416f-83f3-3af7e0d7ff57", "result": "gone", "rev": null, "item": null, "detail": null}],
         "items": [{"id": "abc2bb03-3977-44bb-b5a7-9c6f6136dca2", "title": "Сдать отчёт «Q4» / \"срочно\"",
                    "body": "строка 1\nстрока 2", "deadline_at": "2026-12-18T09:00:00Z", "status": "active",
                    "priority": "critical", "reminders": [60, 15, 0], "created_at": "2026-12-17T10:15:30.123000Z",
                    "updated_at": "2026-12-17T23:35:43.438552Z", "completed_at": null, "deleted_at": null,
                    "rev": 4, "updated_by": "Телефон"}],
         "deleted": ["0e5b6c1a-1111-4222-8333-944455556666"],
         "cursor": "2026-12-17T23:33:36.203917+00:00|00000000-0000-0000-0000-000000000000",
         "more": false,
         "settings": {"timezone": "Europe/Moscow", "quiet_enabled": true, "quiet_from": "23:30:00", "quiet_to": "06:45:00"}}
    """.trimIndent()

    @Test
    fun replyIsParsedCompletely() {
        val r = Protocol.parseReply(JSONObject(reply))
        assertEquals("7b057bde-f021-470f-8aef-b4f8d1fc5916", r.instanceId)
        assertFalse(r.reset)
        assertFalse(r.more)
        assertEquals(3, r.results.size)
        assertEquals("ok", r.results[0].result)
        assertEquals(4L, r.results[0].rev)
        assertNull(r.results[0].item)
        assertNull(r.results[0].detail)
        assertEquals("Версия ПК", r.results[1].item?.title)
        assertEquals("ПК", r.results[1].item?.updatedBy)
        assertEquals("title", r.results[1].detail)
        // Удалена навсегда на другом устройстве: ни ревизии, ни записи.
        assertNull(r.results[2].rev)
        assertNull(r.results[2].item)
        assertEquals("gone", r.deletionResults.single().result)
        assertEquals(listOf("0e5b6c1a-1111-4222-8333-944455556666"), r.deleted)
        assertTrue(r.cursor.endsWith("|00000000-0000-0000-0000-000000000000"))
        assertEquals(QuietSettings(true, LocalTime.of(23, 30), LocalTime.of(6, 45)), r.quiet)
    }

    @Test
    fun serverItemKeepsTextAndTime() {
        val item = Protocol.parseReply(JSONObject(reply)).items.single()
        assertEquals("Сдать отчёт «Q4» / \"срочно\"", item.title)
        assertEquals("строка 1\nстрока 2", item.body)
        assertEquals(Instant.parse("2026-12-18T09:00:00Z"), item.deadlineAt)
        assertEquals(Instant.parse("2026-12-17T10:15:30.123Z"), item.createdAt)
        assertEquals(Status.ACTIVE, item.status)
        assertEquals(Priority.CRITICAL, item.priority)
        assertEquals(listOf(60, 15, 0), item.reminders)
        assertEquals(4L, item.rev)
        assertNull(item.completedAt)
        // Исходный текст сохраняется: он станет базой следующей правки.
        // (Порядок ключей в тексте у разных реализаций org.json разный — сравниваются поля.)
        assertEquals(item.copy(json = ""), Protocol.parseItem(item.json).copy(json = ""))
    }

    @Test
    fun phoneItemGoesOutInServerFormat() {
        val item = Item(
            id = "abc2bb03-3977-44bb-b5a7-9c6f6136dca2",
            title = "Купить хлеб",
            deadlineAt = Instant.parse("2026-12-18T09:00:00Z"),
            priority = Priority.HIGH,
            reminders = listOf(60, 0),
            createdAt = Instant.parse("2026-12-17T10:15:30.123Z"),
            snoozeAt = Instant.parse("2026-12-18T09:10:00Z"),
        )
        val json = Protocol.itemJson(item)
        assertEquals("2026-12-18T09:00:00Z", json.getString("deadline_at"))
        assertEquals("2026-12-17T10:15:30.123Z", json.getString("created_at"))
        assertEquals("high", json.getString("priority"))
        assertEquals("planned", json.getString("status"))
        assertEquals(2, json.getJSONArray("reminders").length())
        assertTrue(json.isNull("completed_at"))
        assertTrue(json.isNull("deleted_at"))
        // Повтор звонка — только на этом устройстве, на сервер не уходит.
        assertFalse(json.has("snooze_at"))
        assertFalse(json.has("snoozeAt"))
    }

    @Test
    fun pinnedGoesOutAndComesBack() {
        val item = Item(
            id = "abc2bb03-3977-44bb-b5a7-9c6f6136dca2",
            title = "Сдать отчёт",
            createdAt = Instant.parse("2026-12-17T10:15:30.123Z"),
            pinned = true,
        )
        val json = Protocol.itemJson(item)
        assertTrue(json.getBoolean("pinned"))
        assertFalse(Protocol.itemJson(item.copy(pinned = false)).getBoolean("pinned"))
        assertTrue(Protocol.contentOf(json).pinned)
        // Сервер до 0.10.0 поля не присылает — не закреплена.
        assertFalse(Protocol.contentOf(JSONObject("""{"title":"x"}""")).pinned)
    }

    @Test
    fun moneyAndAlertGoOutAndComeBack() {
        val item = Item(
            id = "p",
            title = "VPS Timeweb",
            deadlineAt = Instant.parse("2026-12-24T07:00:00Z"),
            reminders = listOf(4320, 1440, 0),
            createdAt = Instant.EPOCH,
            money = Money(59000, "RUB", "server"),
            alert = Alert.QUIET,
        )
        val json = Protocol.itemJson(item)
        assertEquals(59000L, json.getJSONObject("money").getLong("amount"))
        assertEquals("server", json.getJSONObject("money").getString("category"))
        assertTrue(json.getJSONObject("money").isNull("of"))
        assertEquals("quiet", json.getString("alert"))
        val back = Protocol.contentOf(json)
        assertEquals(Money(59000, "RUB", "server"), back.money)
        assertEquals(Alert.QUIET, back.alert)
        // Без суммы — null, от сервера до этапа 6 — ни суммы, ни «тихо».
        assertTrue(Protocol.itemJson(item.copy(money = null)).isNull("money"))
        val old = Protocol.contentOf(JSONObject("""{"title":"x"}"""))
        assertEquals(null, old.money)
        assertEquals(Alert.RING, old.alert)
    }

    @Test
    fun serverGoesOutAndComesBack() {
        val info = ServerInfo("ВПН", "Hostoff", "Нидерланды", "203.0.113.10", "2 CPU", "https://my.example.com/vps/1")
        val item = Item(
            id = "s",
            title = "NL-1 Remnawave",
            deadlineAt = Instant.parse("2026-12-24T07:00:00Z"),
            createdAt = Instant.EPOCH,
            money = Money(90000, "RUB", "server"),
            server = info,
        )
        val json = Protocol.itemJson(item)
        assertEquals("Hostoff", json.getJSONObject("server").getString("hosting"))
        assertEquals("https://my.example.com/vps/1", json.getJSONObject("server").getString("panel"))
        assertEquals(info, Protocol.contentOf(json).server)
        // Не сервер — null: поле шлётся всегда, иначе сервер решит, что телефон о серверах не знает.
        val plain = Protocol.itemJson(item.copy(server = null))
        assertTrue(plain.has("server") && plain.isNull("server"))
        // Ссылку, которую не примет сервер, телефон не шлёт; строки — одной строкой.
        val dirty = Protocol.itemJson(item.copy(server = info.copy(group = "ВПН\n", panel = "javascript:alert(1)")))
        assertEquals("ВПН", dirty.getJSONObject("server").getString("group"))
        assertEquals("", dirty.getJSONObject("server").getString("panel"))
        // Запись от сервера до этапа 8 — не сервер.
        assertNull(Protocol.contentOf(JSONObject("""{"title":"x"}""")).server)
        assertEquals(info, Protocol.parseItem(json.put("rev", 1).put("updated_at", "2026-12-21T09:00:00Z")).toItem(null).server)
    }

    @Test
    fun noteSendsNoReminders() {
        val note = Item(id = "n", title = "Заметка", reminders = listOf(15), createdAt = Instant.EPOCH)
        val json = Protocol.itemJson(note)
        assertTrue(json.isNull("deadline_at"))
        assertEquals(0, json.getJSONArray("reminders").length())
    }

    @Test
    fun serverVersionKeepsLocalSnooze() {
        val server = Protocol.parseReply(JSONObject(reply)).items.single()
        val snooze = Instant.parse("2026-12-18T08:40:00Z")
        val local = server.toItem(null).copy(snoozeAt = snooze)
        assertEquals(snooze, server.toItem(local).snoozeAt)
        assertNull(server.toItem(null).snoozeAt)
    }

    @Test
    fun ringIsAnsweredElsewhereOnlyByRealAnswers() {
        val open = AckState(gone = false, status = Status.PLANNED, deleted = false, acks = emptyList())
        assertFalse(open.answeredElsewhere(knownToServer = true))
        assertFalse(open.copy(acks = listOf(RemoteAck("shown", "ПК"))).answeredElsewhere(true))
        assertTrue(open.copy(acks = listOf(RemoteAck("snooze", "ПК"))).answeredElsewhere(true))
        assertTrue(open.copy(status = Status.DONE).answeredElsewhere(true))
        assertTrue(open.copy(deleted = true).answeredElsewhere(true))
        // Нет на сервере: гасит, только если сервер эту запись уже видел.
        val gone = AckState(gone = true, status = null, deleted = false, acks = emptyList())
        assertTrue(gone.answeredElsewhere(knownToServer = true))
        assertFalse(gone.answeredElsewhere(knownToServer = false))
    }

    @Test
    fun ackStateIsParsed() {
        val state = Protocol.parseAckState(
            JSONObject(
                """{"gone": false, "status": "done", "deleted": false, "rev": 5,
                   "acks": [{"action": "done", "acted_at": "2026-12-17T10:00:00Z", "snooze_until": null, "device": "ПК"}]}""",
            ),
        )
        assertEquals(Status.DONE, state.status)
        assertEquals(RemoteAck("done", "ПК"), state.acks.single())
    }

    @Test
    fun contentGoesOutAndComesBack() {
        val now = Instant.parse("2026-12-18T09:00:00Z")
        val item = Item(
            id = "abc2bb03-3977-44bb-b5a7-9c6f6136dca2",
            title = "Сборка",
            createdAt = now,
            categoryIds = listOf("c1"),
            tags = listOf("ПК", "пк"),
            checklist = listOf(ChecklistEntry("e1", "Проверить БП", done = true, position = 3)),
            attachments = listOf(Attachment("a1", "смета.pdf", "application/pdf", 1024, "a".repeat(64), now)),
        )
        val json = Protocol.itemJson(item)
        val tags = json.getJSONArray("tags")
        assertEquals(listOf("ПК"), List(tags.length()) { tags.getString(it) })
        // Места пунктов — подряд с нуля, как их хранит сервер.
        val entry = json.getJSONArray("checklist").getJSONObject(0)
        assertEquals(0, entry.getInt("position"))
        assertTrue(entry.getBoolean("done"))
        val file = json.getJSONArray("attachments").getJSONObject(0)
        assertEquals("2026-12-18T09:00:00Z", file.getString("created_at"))
        // «Загружено» говорит только сервер.
        assertFalse(file.has("uploaded"))

        // Ответ сервера: то же плюс ревизия и отметка о загрузке.
        json.put("updated_at", "2026-12-18T09:00:01Z").put("rev", 3)
        json.getJSONArray("attachments").getJSONObject(0).put("uploaded", true)
        val back = Protocol.parseItem(json).toItem(null)
        assertEquals(listOf("c1"), back.categoryIds)
        assertEquals(listOf("ПК"), back.tags)
        assertEquals("Проверить БП", back.checklist.single().text)
        assertTrue(back.attachments.single().uploaded)
        assertEquals(1024L, back.attachments.single().size)
    }

    @Test
    fun itemFromOldServerHasNoContent() {
        val server = Protocol.parseReply(JSONObject(reply)).items.single()
        assertTrue(server.categoryIds.isEmpty())
        assertTrue(server.tags.isEmpty())
        assertTrue(server.checklist.isEmpty())
        assertTrue(server.attachments.isEmpty())
        // Повтора и истории у сервера до этапа 5 тоже нет.
        assertNull(server.repeat)
        assertTrue(server.history.isEmpty())
        // Список категорий не менялся (или сервер до этапа 4) — его нет.
        assertNull(Protocol.parseReply(JSONObject(reply)).categories)
    }

    @Test
    fun repeatAndHistoryGoOutAndComeBack() {
        val now = Instant.parse("2026-12-21T06:00:00Z")
        val item = Item(
            id = "abc2bb03-3977-44bb-b5a7-9c6f6136dca2",
            title = "Полить цветы",
            createdAt = now,
            deadlineAt = now,
            repeat = Repeat(Freq.WEEK, 2, listOf(5, 1, 1), now),
            history = listOf(HistoryEntry(now.minusSeconds(14 * 86_400L), done = false, whenMarked = now.minusSeconds(1_000_000))),
        )
        val json = Protocol.itemJson(item)
        val rule = json.getJSONObject("repeat")
        assertEquals("week", rule.getString("freq"))
        assertEquals(2, rule.getInt("every"))
        // Дни — по порядку и без повторов, как их хранит сервер.
        assertEquals("[1,5]", rule.getJSONArray("days").toString())
        assertEquals("2026-12-21T06:00:00Z", rule.getString("anchor"))
        val entry = json.getJSONArray("history").getJSONObject(0)
        assertEquals("2026-12-07T06:00:00Z", entry.getString("at"))
        assertFalse(entry.getBoolean("done"))

        json.put("updated_at", "2026-12-21T06:00:01Z").put("rev", 2)
        val back = Protocol.parseItem(json).toItem(null)
        assertEquals(Repeat(Freq.WEEK, 2, listOf(1, 5), now), back.repeat)
        assertEquals(item.history, back.history)

        // Без срока повтора нет: уходит null — «повтора нет», а не «поле неизвестно».
        val note = Protocol.itemJson(item.copy(deadlineAt = null))
        assertTrue(note.has("repeat"))
        assertTrue(note.isNull("repeat"))
    }

    @Test
    fun unknownRepeatFromServerIsDropped() {
        val json = JSONObject(reply).getJSONArray("items").getJSONObject(0)
        json.put("repeat", JSONObject().put("freq", "hourly").put("every", 1).put("anchor", "2026-12-18T09:00:00Z"))
        json.put("history", org.json.JSONArray().put(JSONObject().put("at", "не время").put("done", true).put("when", "2026-12-18T09:00:00Z")))
        val server = Protocol.parseItem(json)
        assertNull(server.repeat)
        assertTrue(server.history.isEmpty())
    }

    @Test
    fun feedStateIsParsed() {
        val on = Protocol.parseFeedState(
            JSONObject(
                """{"enabled": true, "created_at": "2026-12-19T10:00:00.123456Z", "last_fetched_at": "2026-12-19T10:05:00Z",
                   "last_fetched_from": "203.0.113.7", "fetch_count": 3}""",
            ),
        )
        assertTrue(on.enabled)
        assertEquals(Instant.parse("2026-12-19T10:00:00.123456Z"), on.createdAt)
        assertEquals(Instant.parse("2026-12-19T10:05:00Z"), on.lastFetchedAt)
        assertEquals("203.0.113.7", on.lastFetchedFrom)
        assertEquals(3L, on.fetchCount)
        val off = Protocol.parseFeedState(JSONObject("""{"enabled": false, "created_at": null, "last_fetched_at": null, "last_fetched_from": null, "fetch_count": 0}"""))
        assertFalse(off.enabled)
        assertNull(off.createdAt)
        assertNull(off.lastFetchedFrom)
    }

    @Test
    fun contentIsReadFromBasesOfAnyShape() {
        val item = Item(
            id = "x",
            title = "t",
            createdAt = Instant.EPOCH,
            tags = listOf("ПК"),
            checklist = listOf(ChecklistEntry("e", "пункт")),
        )
        // База в виде телефона (после «принято как есть»).
        val fromPhone = Protocol.contentOf(Protocol.itemJson(item))
        assertEquals(listOf("ПК"), fromPhone.tags)
        assertEquals("пункт", fromPhone.checklist.single().text)
        // База прежней версии — без полей этапа 4.
        assertTrue(Protocol.contentOf(JSONObject("""{"id": "x", "title": "t"}""")).isEmpty)
    }

    @Test
    fun categoriesInReply() {
        val r = Protocol.parseReply(
            JSONObject(
                """
                {"instance_id": "i", "cursor": "c", "results": [], "deletion_results": [], "items": [], "deleted": [],
                 "more": false,
                 "category_results": [
                   {"id": "k1", "result": "duplicate",
                    "category": {"id": "k0", "name": "Магазин", "color": "#d9a422", "position": 1}, "detail": null},
                   {"id": "k2", "result": "gone", "category": null, "detail": null}],
                 "categories": [{"id": "k0", "name": "Магазин", "color": "#d9a422", "position": 1}],
                 "categories_tag": "v7"}
                """.trimIndent(),
            ),
        )
        assertEquals("duplicate", r.categoryResults[0].result)
        assertEquals("k0", r.categoryResults[0].category?.id)
        assertEquals("#D9A422", r.categoryResults[0].category?.color)
        assertNull(r.categoryResults[1].category)
        assertEquals(listOf("k0"), r.categories?.map { it.id })
        assertEquals("v7", r.categoriesTag)
    }

    /** Образец полей этапа 7 снят с сервера (server/fmn/schemas.py: AiRequest, AiResult). */
    private val aiFields = """
        "ai": {"prompt":"Составь план «на сегодня»","provider":null,"id":"6f1c2d3e-4b5a-4c6d-8e7f-901234567890","at":"2026-12-21T09:00:00.123456Z"},
        "ai_result": {"request_id":"6f1c2d3e-4b5a-4c6d-8e7f-901234567890","status":"done","error":null,"provider":"home",
          "updated_at":"2026-12-21T09:00:41.123456Z","answer":{"request_id":"6f1c2d3e-4b5a-4c6d-8e7f-901234567890",
          "prompt":"Составь план «на сегодня»","text":"### План\n- раз","provider":"home","model":"qwen4-notes","finish":"stop",
          "at":"2026-12-21T09:00:40.123456Z","tokens_in":812,"tokens_out":356}}
    """.trimIndent()

    @Test
    fun aiRequestGoesOutAndAnswerComesBack() {
        val at = Instant.parse("2026-12-21T09:00:00.123Z")
        val item = Item(id = "x", title = "Сборка", createdAt = Instant.EPOCH, ai = AiRequest("  Составь план  ", "claude", "r1", at))
        val json = Protocol.itemJson(item)
        val ai = json.getJSONObject("ai")
        assertEquals("Составь план", ai.getString("prompt"))
        assertEquals("claude", ai.getString("provider"))
        assertEquals("r1", ai.getString("id"))
        assertEquals("2026-12-21T09:00:00.123Z", ai.getString("at"))
        // Ответ пишет только сервер — его не шлём; без запроса — null («запроса нет»).
        val answered = item.copy(aiResult = AiResult("r1", "done", updatedAt = at))
        assertFalse(Protocol.itemJson(answered).has("ai_result"))
        assertTrue(Protocol.itemJson(item.copy(ai = null)).isNull("ai"))
        assertTrue(Protocol.itemJson(item.copy(ai = AiRequest(" ", null, "r1", at))).isNull("ai"))

        val server = Protocol.parseItem(
            JSONObject(
                """{"id": "x", "title": "Сборка", "body": "", "deadline_at": null, "status": "planned", "priority": "normal",
                   "reminders": [], "created_at": "2026-12-17T10:00:00Z", "updated_at": "2026-12-21T09:00:41Z",
                   "completed_at": null, "deleted_at": null, "rev": 3, "updated_by": null, $aiFields}""",
            ),
        )
        assertEquals("6f1c2d3e-4b5a-4c6d-8e7f-901234567890", server.ai?.id)
        assertNull(server.ai?.provider)
        assertEquals(Instant.parse("2026-12-21T09:00:00.123456Z"), server.ai?.at)
        val result = server.aiResult!!
        assertEquals("done", result.status)
        assertEquals("### План\n- раз", result.answer?.text)
        assertEquals("qwen4-notes", result.answer?.model)
        assertEquals(812L, result.answer?.tokensIn)
        assertEquals(Instant.parse("2026-12-21T09:00:41.123456Z"), result.updatedAt)
        // В запись телефона и в содержимое — вместе с ответом.
        assertEquals(result, server.toItem(null).aiResult)
        assertEquals(server.ai, server.content.ai)
        // Сервер до этапа 7 и запись без запроса — пусто.
        assertNull(Protocol.contentOf(JSONObject("""{"title":"x"}""")).ai)
        assertNull(Protocol.contentOf(JSONObject("""{"title":"x","ai":null,"ai_result":null}""")).aiResult)
    }

    @Test
    fun releaseFromTheUpdateChannel() {
        // Образец ответа GET /api/v1/updates/android (server/fmn/releases.py: describe).
        val sha = "ab".repeat(32)
        val reply = JSONObject(
            """{"platform": "android", "version": "0.9.1", "build": 512, "size": 15728640, "sha256": "$sha",
               "notes": "0.9.1: правки", "pub_date": "2026-12-23T10:00:00Z",
               "url": "https://forgetmenot.example.com/api/v1/updates/android/512"}""",
        )
        val release = Protocol.parseRelease(reply)!!
        assertEquals("0.9.1", release.version)
        assertEquals(512L, release.build)
        assertEquals(15728640L, release.size)
        assertEquals(sha, release.sha256)
        assertEquals("0.9.1: правки", release.notes)
        // Без версии из трёх чисел, сборки, sha256 или адреса — не выпуск.
        for (broken in listOf(
            """{"version": "0.9", "build": 1, "sha256": "$sha", "url": "https://x"}""",
            """{"version": "0.9.1", "sha256": "$sha", "url": "https://x"}""",
            """{"version": "0.9.1", "build": 1, "sha256": "abc", "url": "https://x"}""",
            """{"version": "0.9.1", "build": 1, "sha256": "$sha", "url": "file:///sdcard/evil.apk"}""",
        )) {
            assertNull(broken, Protocol.parseRelease(JSONObject(broken)))
        }
    }

    @Test
    fun deepAnalysisModeGoesBothWays() {
        val at = Instant.parse("2026-12-21T09:00:00Z")
        val request = AiRequest("План", "home", "r1", at, mode = AiRules.DEEP)
        val item = Item(id = "x", title = "Сборка", createdAt = Instant.EPOCH, ai = request)
        assertEquals("deep", Protocol.itemJson(item).getJSONObject("ai").getString("mode"))
        val standard = item.copy(ai = request.copy(mode = AiRules.STANDARD))
        assertEquals("standard", Protocol.itemJson(standard).getJSONObject("ai").getString("mode"))
        // Сервер 0.8.1 присылает режим, сервер до 0.8.1 — нет: обычный. Неизвестный — обычный.
        fun parsed(extra: String) = Protocol.contentOf(
            JSONObject("{\"title\":\"x\",\"ai\":{\"prompt\":\"План\",\"id\":\"r1\",\"at\":\"2026-12-21T09:00:00Z\"$extra}}"),
        ).ai
        assertEquals(AiRules.DEEP, parsed(",\"mode\":\"deep\"")?.mode)
        assertEquals(AiRules.STANDARD, parsed("")?.mode)
        assertEquals(AiRules.STANDARD, parsed(",\"mode\":\"turbo\"")?.mode)
    }

    @Test
    fun aiSettingsFromTheServer() {
        val state = Protocol.parseAiState(
            JSONObject(
                """{"enabled": true, "default_provider": "claude", "per_hour": 30, "providers": [
                     {"id": "home", "kind": "openai", "title": "Qwen дома", "base_url": "https://ai.example.com/v1",
                      "model": "qwen4-notes", "key_set": true, "ready": true, "custom": true, "updated_at": "2026-12-21T09:00:00Z"},
                     {"id": "deepseek", "kind": "openai", "title": "DeepSeek", "base_url": "https://api.deepseek.com",
                      "model": "deepseek-v4-pro", "key_set": false, "ready": false, "custom": false, "updated_at": null},
                     {"id": "что-то", "kind": "openai", "title": "?", "base_url": "", "model": "", "key_set": false,
                      "ready": false, "custom": false}]}""",
            ),
        )
        assertTrue(state.enabled)
        assertEquals("claude", state.defaultProvider)
        assertEquals(30, state.perHour)
        // Неизвестные модели не показываются.
        assertEquals(listOf("home", "deepseek"), state.providers.map { it.id })
        assertTrue(state.providers[0].custom && state.providers[0].keySet && state.providers[0].ready)
        assertEquals("https://ai.example.com/v1", state.providers[0].baseUrl)
        // ИИ не включён — пусто.
        val off = Protocol.parseAiState(JSONObject("""{"enabled": false, "default_provider": "home", "providers": [], "per_hour": 0}"""))
        assertFalse(off.enabled)
        assertTrue(off.providers.isEmpty())
        // Правка — только то, что меняется; ключ "" — убрать.
        assertEquals("""{"model":"glm-5.3"}""", Protocol.aiProviderJson(AiProviderChange(model = "glm-5.3")).toString())
        assertEquals("", Protocol.aiProviderJson(AiProviderChange(key = "")).getString("key"))
        assertFalse(Protocol.aiProviderJson(AiProviderChange(title = "x")).has("key"))
        val test = Protocol.parseAiTest(JSONObject("""{"ok": true, "text": "Работает", "model": "qwen4-notes", "ms": 1400, "error": null}"""))
        assertTrue(test.ok)
        assertEquals(1400L, test.ms)
        assertNull(test.error)
        // Telegram: ответы ИИ включены по умолчанию и уходят в настройках.
        assertTrue(Protocol.parseTelegramState(JSONObject("""{"available": true, "settings": {}}""")).settings.ai)
        assertFalse(Protocol.parseTelegramState(JSONObject("""{"available": true, "settings": {"ai": false}}""")).settings.ai)
        assertFalse(Protocol.telegramSettingsJson(TelegramSettings(ai = false)).getBoolean("ai"))
    }

    @Test
    fun serverAddressIsHttpsOnly() {
        assertEquals("https://forgetmenot.programulsky.com", Api.normalizeServer(" forgetmenot.programulsky.com/ "))
        assertEquals("https://example.com:8443", Api.normalizeServer("https://example.com:8443/"))
        assertNull(Api.normalizeServer("http://example.com"))
        assertNull(Api.normalizeServer(""))
        assertNull(Api.normalizeServer("https://"))
        assertEquals("https://example.com", Api.normalizeServer("HTTPS://Example.COM"))
        assertNull(Api.normalizeServer("https://user:secret@example.com"))
        assertNull(Api.normalizeServer("https://example.com/?x=1"))
    }
}
