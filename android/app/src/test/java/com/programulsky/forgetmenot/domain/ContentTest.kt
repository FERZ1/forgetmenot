package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Правила содержимого этапа 4 — те же, что на сервере (server/fmn/schemas.py). */
class ContentRulesTest {
    private fun entry(id: String, text: String, position: Int, done: Boolean = false) = ChecklistEntry(id, text, done, position)

    @Test
    fun linesAreCleanedLikeOnServer() {
        assertEquals("купить хлеб", ContentRules.cleanLine("  купить\t\n хлеб  ", 100))
        assertEquals("a b", ContentRules.cleanLine("a\u0007b", 100))
        // Обрезка по символам: эмодзи не рвётся пополам, пробел в конце не остаётся.
        assertEquals("ab", ContentRules.cleanLine("ab 😀", 3))
        assertEquals("ab 😀", ContentRules.cleanLine("ab 😀x", 4))
    }

    @Test
    fun tagsHaveNoDuplicatesIgnoringCase() {
        assertEquals(listOf("ПК", "клиент"), ContentRules.cleanTags(listOf("ПК", " пк ", "#клиент", "", "   ")))
        assertEquals(ContentRules.MAX_TAGS, ContentRules.cleanTags((1..30).map { "t$it" }).size)
    }

    @Test
    fun colorsAreHexOrDefault() {
        assertEquals("#D9A422", ContentRules.cleanColor("#d9a422"))
        assertEquals(ContentRules.DEFAULT_COLOR, ContentRules.cleanColor("red"))
        val used = listOf(Category("a", "A", "#2F5FC4", 0))
        assertEquals("#D9A422", ContentRules.nextColor(used))
    }

    @Test
    fun checklistKeepsOrderAndRenumbers() {
        val list = ContentRules.cleanChecklist(listOf(entry("b", "второй", 5), entry("a", "первый", 5), entry("c", "  ", 1)))
        assertEquals(listOf("a", "b"), list.map { it.id })
        assertEquals(listOf(0, 1), list.map { it.position })
    }

    @Test
    fun checklistOperations() {
        var list = ContentRules.addEntry(emptyList(), "  Проверить   БП ", id = "1")
        list = ContentRules.addEntry(list, "Упаковать", id = "2")
        list = ContentRules.addEntry(list, "Позвонить", id = "3")
        assertEquals(listOf("Проверить БП", "Упаковать", "Позвонить"), list.map { it.text })
        // Пустой пункт не добавляется.
        assertEquals(3, ContentRules.addEntry(list, "   ").size)

        list = ContentRules.setEntry(list, "2", done = true)
        assertTrue(list.first { it.id == "2" }.done)
        list = ContentRules.setEntry(list, "2", text = "  ")
        assertEquals("Упаковать", list.first { it.id == "2" }.text)

        // Перенос «Позвонить» в начало, затем «Проверить БП» — в конец.
        list = ContentRules.moveEntry(list, "3", 0)
        assertEquals(listOf("3", "1", "2"), list.map { it.id })
        list = ContentRules.moveEntry(list, "1", 2)
        assertEquals(listOf("3", "2", "1"), list.map { it.id })
        assertEquals(listOf(0, 1, 2), list.map { it.position })

        list = ContentRules.removeEntry(list, "2")
        assertEquals(listOf("3", "1"), list.map { it.id })
        assertEquals(listOf(0, 1), list.map { it.position })
    }

    @Test
    fun itemContentIsCleaned() {
        val now = Instant.parse("2026-12-18T10:00:00Z")
        val file = Attachment("f", "a.pdf", "application/pdf", 10, "0".repeat(64), now)
        val item = ContentRules.clean(
            Item(
                id = "x",
                title = "t",
                createdAt = now,
                categoryIds = listOf("c1", "c1", "", "c2"),
                tags = listOf("a", "A"),
                attachments = listOf(file, file),
            ),
        )
        assertEquals(listOf("c1", "c2"), item.categoryIds)
        assertEquals(listOf("a"), item.tags)
        assertEquals(1, item.attachments.size)
        assertEquals(0 to 0, ContentRules.progress(item))
    }

    @Test
    fun fileNamesAndTypes() {
        assertEquals("схема.pdf", ContentRules.cleanFileName("C:\\Users\\Keep Trying\\схема.pdf"))
        assertEquals("file", ContentRules.cleanFileName("  "))
        assertEquals("application/pdf", ContentRules.mimeFor("Смета.PDF"))
        assertEquals("application/octet-stream", ContentRules.mimeFor("нет_расширения"))
        assertEquals("image/png", ContentRules.cleanMime(" Image/PNG "))
        assertEquals("application/octet-stream", ContentRules.cleanMime("text plain"))
        assertEquals("application/octet-stream", ContentRules.cleanMime(null))
    }
}

/** Разметка текста задачи — тот же разбор, что у компьютера (windows/src/lib/markdown.test.ts). */
class MarkdownTest {
    @Test
    fun boldItalicCodeStrike() {
        assertEquals(
            listOf(
                Inline.Text("проверить "),
                Inline.Bold(listOf(Inline.Text("совместимость памяти"))),
                Inline.Text(" и "),
                Inline.Italic(listOf(Inline.Text("БП"))),
                Inline.Text(", "),
                Inline.Code("nvme0"),
                Inline.Text(" "),
                Inline.Strike(listOf(Inline.Text("старое"))),
            ),
            Markdown.parseInline("проверить **совместимость памяти** и *БП*, `nvme0` ~~старое~~"),
        )
    }

    @Test
    fun underscoresInsideWordsAreNotItalic() {
        assertEquals(listOf(Inline.Text("файл my_config_file.json")), Markdown.parseInline("файл my_config_file.json"))
        assertEquals(listOf(Inline.Italic(listOf(Inline.Text("важно")))), Markdown.parseInline("_важно_"))
    }

    @Test
    fun linksAreWebAndMailOnly() {
        assertEquals(
            listOf(Inline.Link("https://example.com/a?b=1", listOf(Inline.Text("схема")))),
            Markdown.parseInline("[схема](https://example.com/a?b=1)"),
        )
        assertTrue(Markdown.parseInline("[x](javascript:alert(1))").first() is Inline.Text)
        assertEquals(
            listOf(
                Inline.Text("см. "),
                Inline.Link(
                    "https://forgetmenot.programulsky.com/health",
                    listOf(Inline.Text("https://forgetmenot.programulsky.com/health")),
                ),
                Inline.Text("."),
            ),
            Markdown.parseInline("см. https://forgetmenot.programulsky.com/health."),
        )
        assertNull(Markdown.safeUrl("file:///sdcard/a"))
    }

    @Test
    fun escapesAndHtmlStayText() {
        assertEquals(listOf(Inline.Text("*не курсив*")), Markdown.parseInline("\\*не курсив\\*"))
        assertEquals(listOf(Inline.Text("<script>alert(1)</script>")), Markdown.parseInline("<script>alert(1)</script>"))
    }

    @Test
    fun blocks() {
        val blocks = Markdown.parseBlocks("# План\n- [x] память\n- [ ] БП\n\n> клиент заберёт после 15:00\n\n```\nsmartctl -a\n```\nстрока 1\nстрока 2")
        assertEquals(5, blocks.size)
        assertTrue(blocks[0] is Block.Heading)
        val list = blocks[1] as Block.Bullets
        assertEquals(listOf(true, false), list.items.map { it.task })
        assertTrue(blocks[2] is Block.Quote)
        assertEquals("smartctl -a", (blocks[3] as Block.CodeBlock).v)
        assertEquals(2, (blocks[4] as Block.Paragraph).lines.size)
    }

    @Test
    fun orderedListAndPlainText() {
        val list = Markdown.parseBlocks("3. третий\n4. четвёртый").single() as Block.Bullets
        assertTrue(list.ordered)
        assertEquals(3, list.start)
        assertFalse(Markdown.parseBlocks("- пункт").single().let { it as Block.Bullets }.ordered)
        assertEquals("Собрать ПК — схема пункт", Markdown.plainText("**Собрать** ПК — [схема](https://x.ru)\n- пункт"))
    }
}

/** Поиск на телефоне — тот же, что у компьютера (windows/src/lib/search.test.ts). */
class SearchTest {
    private val now = Instant.parse("2026-12-18T10:00:00Z")
    private val work = Category("w", "Основная работа", "#2F5FC4", 0)

    private fun item(id: String, title: String, updated: Long = 0) =
        Item(id = id, title = title, createdAt = now, updatedAt = now.plusSeconds(updated))

    @Test
    fun findsEveryWordAnywhere() {
        val items = listOf(
            item("1", "Сборка на 4070").copy(checklist = listOf(ChecklistEntry("c", "Проверить блок питания"))),
            item("2", "Позвонить клиенту").copy(categoryIds = listOf("w"), tags = listOf("ПК")),
            item("3", "Ёлка").copy(attachments = listOf(Attachment("a", "смета.pdf", "application/pdf", 1, "", now))),
            item("4", "Старое").copy(deletedAt = now, body = "питания"),
        )
        assertEquals(listOf("1", "4"), Search.search(items, listOf(work), "питания").map { it.id })
        assertEquals(listOf("2"), Search.search(items, listOf(work), "работа пк").map { it.id })
        assertEquals(listOf("3"), Search.search(items, listOf(work), "елка").map { it.id })
        assertEquals(listOf("3"), Search.search(items, listOf(work), "СМЕТА").map { it.id })
        assertTrue(Search.search(items, listOf(work), "   ").isEmpty())
    }

    @Test
    fun titleMatchesComeFirstThenFresh() {
        val items = listOf(
            item("a", "Заметка", updated = 5).copy(body = "про бэкап"),
            item("b", "Бэкап сервера", updated = 1),
            item("c", "Бэкап роутера", updated = 9),
        )
        assertEquals(listOf("c", "b", "a"), Search.search(items, emptyList(), "бэкап").map { it.id })
    }

    @Test
    fun countsAndKnownTags() {
        val items = listOf(
            item("1", "a").copy(categoryIds = listOf("w"), tags = listOf("ПК", "клиент")),
            item("2", "b").copy(categoryIds = listOf("w"), tags = listOf("пк"), status = Status.DONE),
            item("3", "c").copy(tags = listOf("ВПН"), deletedAt = now),
        )
        assertEquals(mapOf("w" to 1), Search.categoryCounts(items))
        assertEquals(listOf("ПК", "клиент"), Search.knownTags(items))
    }
}
