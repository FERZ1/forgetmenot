package com.programulsky.forgetmenot.data

import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.HistoryEntry
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.Repeat
import org.junit.Assert.assertEquals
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
}
