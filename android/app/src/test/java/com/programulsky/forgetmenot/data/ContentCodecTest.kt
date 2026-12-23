package com.programulsky.forgetmenot.data

import com.programulsky.forgetmenot.domain.AiAnswer
import com.programulsky.forgetmenot.domain.AiRequest
import com.programulsky.forgetmenot.domain.AiResult
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.HistoryEntry
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.ServerInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Содержимое этапа 4 в базе телефона: туда и обратно без потерь, испорченное — пусто. */
class ContentCodecTest {
    @Test
    fun roundTrip() {
        val now = Instant.parse("2026-12-18T09:00:00Z")
        val parts = ContentParts(
            categoryIds = listOf("c1", "c2"),
            tags = listOf("ПК", "клиент"),
            checklist = listOf(ChecklistEntry("e", "текст «в кавычках» и \"так\"", done = true, position = 0)),
            attachments = listOf(Attachment("a", "файл.pdf", "application/pdf", 5, "b".repeat(64), now, uploaded = true)),
            repeat = Repeat(Freq.WEEK, 2, listOf(1, 5), now),
            history = listOf(HistoryEntry(now.minusSeconds(604_800), done = true, whenMarked = now.minusSeconds(600_000))),
        )
        assertEquals(parts, ContentCodec.decode(ContentCodec.encode(parts)))
        assertEquals(ContentParts(tags = listOf("x")), ContentCodec.decode(ContentCodec.encode(ContentParts(tags = listOf("x")))))
        assertEquals(ContentParts.EMPTY, ContentCodec.decode(null))
        assertEquals(ContentParts.EMPTY, ContentCodec.decode(""))
        assertEquals(ContentParts.EMPTY, ContentCodec.decode("не json"))
    }

    @Test
    fun moneyAndAlertRoundTrip() {
        val parts = ContentParts(money = Money(59000, "RUB", "server", of = "p1"), alert = Alert.QUIET)
        assertEquals(parts, ContentCodec.decode(ContentCodec.encode(parts)))
        // Запись до этапа 6: без суммы и «звонком».
        val old = ContentCodec.decode("""{"tags":["x"]}""")
        assertEquals(null, old.money)
        assertEquals(Alert.RING, old.alert)
        // Сумма, которую сервер уже знал, не теряется при переходе; своя — главнее.
        val server = ContentParts(money = Money(59000), alert = Alert.QUIET)
        assertEquals(server, mergeContent(server, ContentParts.EMPTY))
        assertEquals(Money(100), mergeContent(server, ContentParts(money = Money(100))).money)
    }

    @Test
    fun serverContentIsMergedWithOwnAdditions() {
        val server = ContentParts(
            categoryIds = listOf("cat"),
            tags = listOf("ПК"),
            checklist = listOf(ChecklistEntry("s1", "Память", done = true, position = 0), ChecklistEntry("s2", "Блок питания", position = 1)),
        )
        // После обновления здесь успели добавить свой пункт и тег.
        val local = ContentParts(tags = listOf("пк", "клиент"), checklist = listOf(ChecklistEntry("own", "Свой пункт", position = 0)))
        val merged = mergeContent(server, local)
        assertEquals(listOf("Память", "Блок питания", "Свой пункт"), merged.checklist.map { it.text })
        assertEquals(listOf(0, 1, 2), merged.checklist.map { it.position })
        assertEquals(listOf("cat"), merged.categoryIds)
        assertEquals(listOf("ПК", "клиент"), merged.tags)
        // Повторно — то же самое.
        assertEquals(merged, mergeContent(server, merged))
        // Своего ничего — остаётся серверное.
        assertEquals(server.checklist, mergeContent(server, ContentParts.EMPTY).checklist)
    }

    @Test
    fun repeatAndHistoryAreMergedOnUpgrade() {
        val monday = Instant.parse("2026-12-21T06:00:00Z")
        val week = 7 * 86_400L
        val server = ContentParts(
            repeat = Repeat(Freq.WEEK, 1, listOf(1), monday),
            history = listOf(HistoryEntry(monday.minusSeconds(week), done = false, whenMarked = monday)),
        )
        // Свой повтор — свой, своё «сделано» сильнее серверного «пропущено».
        val local = ContentParts(
            repeat = Repeat(Freq.DAY, 1, emptyList(), monday),
            history = listOf(
                HistoryEntry(monday.minusSeconds(week), done = true, whenMarked = monday.minusSeconds(week)),
                HistoryEntry(monday.minusSeconds(2 * week), done = true, whenMarked = monday.minusSeconds(2 * week)),
            ),
        )
        val merged = mergeContent(server, local)
        assertEquals(local.repeat, merged.repeat)
        assertEquals(listOf(monday.minusSeconds(2 * week), monday.minusSeconds(week)), merged.history.map { it.at })
        assertEquals(listOf(true, true), merged.history.map { it.done })
        // Своего повтора нет — остаётся серверный.
        assertEquals(server.repeat, mergeContent(server, ContentParts.EMPTY).repeat)
    }

    @Test
    fun aiRequestAndAnswerRoundTrip() {
        val at = Instant.parse("2026-12-21T09:00:00Z")
        val request = AiRequest("Составь план «на сегодня»\nи оцени время", "claude", "r1", at)
        val answer = AiAnswer("r1", request.prompt, "### План\n- раз\n- два", "claude", "claude-opus-5-5", "length", at.plusSeconds(30), 812, null)
        val parts = ContentParts(ai = request, aiResult = AiResult("r1", "done", null, "claude", at.plusSeconds(31), answer))
        assertEquals(parts, ContentCodec.decode(ContentCodec.encode(parts)))
        // Ждём компьютер: объяснение сервера и прежний ответ.
        val waiting = ContentParts(
            ai = request.copy(id = "r2", provider = null),
            aiResult = AiResult("r2", "waiting", "Компьютер выключен", "home", at, answer),
        )
        assertEquals(waiting, ContentCodec.decode(ContentCodec.encode(waiting)))
        // Запись до этапа 7 — без запроса; запрос без id или текста не читается.
        assertEquals(null, ContentCodec.decode("""{"tags":["x"]}""").ai)
        assertEquals(null, ContentCodec.decode("""{"ai":{"prompt":"x","id":"","at":1}}""").ai)
        assertEquals(null, ContentCodec.decode("""{"ai":{"prompt":"  ","id":"r","at":1}}""").ai)
        assertFalse(parts.isEmpty)
    }

    @Test
    fun aiModeRoundTripAndUpgrade() {
        val at = Instant.parse("2026-12-21T09:00:00Z")
        val deep = ContentParts(ai = AiRequest("Разбери план", "home", "r1", at, mode = AiRules.DEEP))
        assertEquals(deep, ContentCodec.decode(ContentCodec.encode(deep)))
        // Запись до 0.8.1 режима не знает — обычный.
        assertEquals(AiRules.STANDARD, ContentCodec.decode("""{"ai":{"prompt":"x","id":"r","at":1}}""").ai?.mode)
        // Переход на 0.8.1: тот же запрос — режим с сервера (прежнее приложение его
        // не знало и считало обычным), другой запрос — свой.
        val local = ContentParts(ai = AiRequest("Разбери план", "home", "r1", at))
        assertEquals(AiRules.DEEP, mergeContent(deep, local).ai?.mode)
        val mine = ContentParts(ai = AiRequest("Новый вопрос", "home", "r2", at))
        assertEquals(mine.ai, mergeContent(deep, mine).ai)
    }

    @Test
    fun aiOnUpgradeOwnRequestServerAnswer() {
        val at = Instant.parse("2026-12-21T09:00:00Z")
        val server = ContentParts(ai = AiRequest("серверный", null, "s", at), aiResult = AiResult("s", "queued", updatedAt = at))
        val local = ContentParts(ai = AiRequest("свой", null, "l", at))
        val merged = mergeContent(server, local)
        assertEquals("l", merged.ai?.id)
        // Ответ пишет только сервер.
        assertEquals("s", merged.aiResult?.requestId)
        assertEquals(server, mergeContent(server, ContentParts.EMPTY))
    }

    @Test
    fun serverRoundTripAndUpgrade() {
        val info = ServerInfo("ВПН", "Hostoff", "Нидерланды", "203.0.113.10", "2 CPU / 4 RAM / 60 SSD", "https://my.example.com/vps/1")
        val parts = ContentParts(server = info)
        assertEquals(parts, ContentCodec.decode(ContentCodec.encode(parts)))
        assertFalse(parts.isEmpty)
        // Пустые сведения — всё равно сервер; до этапа 8 — не сервер.
        assertEquals(ServerInfo(), ContentCodec.decode("""{"server":{}}""").server)
        assertEquals(null, ContentCodec.decode("""{"tags":["x"]}""").server)
        // Неподходящая ссылка не читается, строки — одной строкой.
        val dirty = ContentCodec.decode("""{"server":{"group":"ВПН\t","ip":" 203.0.113.10\n2001:db8::1 ","panel":"javascript:alert(1)"}}""").server
        assertEquals(ServerInfo(group = "ВПН", ip = "203.0.113.10 2001:db8::1"), dirty)
        // Переход на этап 8: свой сервер важнее серверного, без своего — серверный.
        val server = ContentParts(server = info)
        assertEquals(info, mergeContent(server, ContentParts.EMPTY).server)
        assertEquals("NL-2", mergeContent(server, ContentParts(server = info.copy(group = "NL-2"))).server?.group)
    }

    @Test
    fun pinnedIsStoredAndMergedOnUpgrade() {
        val parts = ContentParts(pinned = true)
        assertEquals(parts, ContentCodec.decode(ContentCodec.encode(parts)))
        assertFalse(parts.isEmpty)
        assertFalse(ContentCodec.decode("""{"tags":["x"]}""").pinned)
        // Переход на 0.10.0: закрепили здесь или на другом устройстве — закреплена.
        assertTrue(mergeContent(ContentParts(pinned = true), ContentParts.EMPTY).pinned)
        assertTrue(mergeContent(ContentParts.EMPTY, ContentParts(pinned = true)).pinned)
        assertFalse(mergeContent(ContentParts.EMPTY, ContentParts.EMPTY).pinned)
    }
}
