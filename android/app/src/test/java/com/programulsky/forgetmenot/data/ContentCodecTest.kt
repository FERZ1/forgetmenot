package com.programulsky.forgetmenot.data

import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.ChecklistEntry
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
        )
        assertEquals(parts, ContentCodec.decode(ContentCodec.encode(parts)))
        assertEquals(ContentParts.EMPTY, ContentCodec.decode(null))
        assertEquals(ContentParts.EMPTY, ContentCodec.decode(""))
        assertEquals(ContentParts.EMPTY, ContentCodec.decode("не json"))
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
}
