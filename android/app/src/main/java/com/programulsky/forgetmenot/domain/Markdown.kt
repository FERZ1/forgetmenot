package com.programulsky.forgetmenot.domain

/**
 * Разметка текста задачи (markdown) — без HTML: разбор в дерево, а рисует его
 * экран обычным текстом. «<script>» в задаче так и остаётся текстом. Тот же
 * разбор, что у компьютера (windows/src/lib/markdown.ts): заголовки, списки
 * (и «- [ ]»), цитаты, код, жирный, курсив, зачёркнутый, ссылки и голые адреса.
 */
sealed interface Inline {
    data class Text(val v: String) : Inline

    data class Code(val v: String) : Inline

    data class Bold(val c: List<Inline>) : Inline

    data class Italic(val c: List<Inline>) : Inline

    data class Strike(val c: List<Inline>) : Inline

    data class Link(val url: String, val c: List<Inline>) : Inline
}

/** Пункт списка: [task] — null для обычного пункта, иначе отмечен ли «[x]». */
data class ListEntry(val c: List<Inline>, val task: Boolean?, val depth: Int)

sealed interface Block {
    data class Paragraph(val lines: List<List<Inline>>) : Block

    data class Heading(val level: Int, val c: List<Inline>) : Block

    data class Bullets(val ordered: Boolean, val start: Int, val items: List<ListEntry>) : Block

    data class Quote(val lines: List<List<Inline>>) : Block

    data class CodeBlock(val v: String) : Block

    data object Rule : Block
}

object Markdown {
    private val SAFE_WEB = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)
    private val SAFE_MAIL = Regex("^mailto:\\S+$", RegexOption.IGNORE_CASE)

    /** Ссылка, которую можно открыть: только веб и почта. */
    fun safeUrl(url: String): String? {
        val u = url.trim()
        return if (SAFE_WEB.matches(u) || SAFE_MAIL.matches(u)) u else null
    }

    // Группы: 1 — экранированный знак, 2 — код, 3/4 — жирный, 5 — зачёркнутый,
    // 6/7 — курсив, 8/9 — [текст](адрес), 10 — голый адрес.
    private val INLINE = Regex(
        listOf(
            """\\([\\`*_~\[\]()#+\-.!>])""",
            """`([^`]+)`""",
            """\*\*([^*]+?)\*\*|__([^_]+?)__""",
            """~~([^~]+?)~~""",
            """\*([^*\s](?:[^*]*?[^*\s])?)\*|(?<![\p{L}\p{N}_])_([^_\s](?:[^_]*?[^_\s])?)_(?![\p{L}\p{N}_])""",
            """\[([^\]]+)\]\(([^)\s]+)\)""",
            """((?:https?://|mailto:)[^\s<>()]*[^\s<>().,;:!?'"»)])""",
        ).joinToString("|"),
    )

    fun parseInline(text: String, depth: Int = 0): List<Inline> {
        val out = mutableListOf<Inline>()
        fun push(node: Inline) {
            val last = out.lastOrNull()
            if (node is Inline.Text && last is Inline.Text) out[out.size - 1] = Inline.Text(last.v + node.v) else out += node
        }
        fun inner(s: String): List<Inline> = if (depth < 4) parseInline(s, depth + 1) else listOf(Inline.Text(s))

        var at = 0
        for (m in INLINE.findAll(text)) {
            if (m.range.first > at) push(Inline.Text(text.substring(at, m.range.first)))
            at = m.range.last + 1
            val g = m.groupValues
            val has = { i: Int -> m.groups[i] != null }
            when {
                has(1) -> push(Inline.Text(g[1]))
                has(2) -> push(Inline.Code(g[2]))
                has(3) -> push(Inline.Bold(inner(g[3])))
                has(4) -> push(Inline.Bold(inner(g[4])))
                has(5) -> push(Inline.Strike(inner(g[5])))
                has(6) -> push(Inline.Italic(inner(g[6])))
                has(7) -> push(Inline.Italic(inner(g[7])))
                has(8) -> {
                    val url = safeUrl(g[9])
                    push(if (url != null) Inline.Link(url, inner(g[8])) else Inline.Text(m.value))
                }
                has(10) -> push(Inline.Link(g[10], listOf(Inline.Text(g[10]))))
            }
        }
        if (at < text.length) push(Inline.Text(text.substring(at)))
        return out
    }

    private val FENCE = Regex("""^\s*```""")
    private val HEADING = Regex("""^(#{1,3})\s+(.*?)\s*#*\s*$""")
    private val RULE = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")
    private val QUOTE = Regex("""^\s*>\s?(.*)$""")
    private val LIST = Regex("""^(\s*)([-*+]|(\d{1,9})[.)])\s+(.*)$""")
    private val TASK = Regex("""^\[([ xXхХ])\]\s+(.*)$""")

    private fun isBreak(line: String): Boolean =
        line.isBlank() || FENCE.containsMatchIn(line) || HEADING.containsMatchIn(line) ||
            QUOTE.containsMatchIn(line) || LIST.containsMatchIn(line) || RULE.containsMatchIn(line)

    fun parseBlocks(text: String): List<Block> {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = mutableListOf<Block>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) {
                i++
                continue
            }
            if (FENCE.containsMatchIn(line)) {
                val body = mutableListOf<String>()
                i++
                while (i < lines.size && !FENCE.containsMatchIn(lines[i])) body += lines[i++]
                i++ // закрывающая
                blocks += Block.CodeBlock(body.joinToString("\n"))
                continue
            }
            val heading = HEADING.find(line)
            if (heading != null) {
                blocks += Block.Heading(heading.groupValues[1].length, parseInline(heading.groupValues[2]))
                i++
                continue
            }
            if (RULE.containsMatchIn(line)) {
                blocks += Block.Rule
                i++
                continue
            }
            if (QUOTE.containsMatchIn(line)) {
                val quoted = mutableListOf<List<Inline>>()
                while (i < lines.size) {
                    val q = QUOTE.find(lines[i]) ?: break
                    quoted += parseInline(q.groupValues[1])
                    i++
                }
                blocks += Block.Quote(quoted)
                continue
            }
            val first = LIST.find(line)
            if (first != null) {
                val ordered = first.groups[3] != null
                val entries = mutableListOf<ListEntry>()
                while (i < lines.size) {
                    val m = LIST.find(lines[i]) ?: break
                    if ((m.groups[3] != null) != ordered) break
                    val task = TASK.find(m.groupValues[4])
                    entries += ListEntry(
                        c = parseInline(task?.groupValues?.get(2) ?: m.groupValues[4]),
                        task = task?.let { it.groupValues[1] != " " },
                        depth = minOf(3, m.groupValues[1].replace("\t", "  ").length / 2),
                    )
                    i++
                }
                blocks += Block.Bullets(ordered, if (ordered) first.groupValues[3].toIntOrNull() ?: 1 else 1, entries)
                continue
            }
            val para = mutableListOf<List<Inline>>()
            while (i < lines.size && !isBreak(lines[i])) {
                para += parseInline(lines[i])
                i++
            }
            blocks += Block.Paragraph(para)
        }
        return blocks
    }

    private fun flat(nodes: List<Inline>): String = nodes.joinToString("") { n ->
        when (n) {
            is Inline.Text -> n.v
            is Inline.Code -> n.v
            is Inline.Bold -> flat(n.c)
            is Inline.Italic -> flat(n.c)
            is Inline.Strike -> flat(n.c)
            is Inline.Link -> flat(n.c)
        }
    }

    /** Текст без разметки — для поиска. */
    fun plainText(text: String): String = parseBlocks(text).joinToString(" ") { b ->
        when (b) {
            is Block.Paragraph -> b.lines.joinToString(" ") { flat(it) }
            is Block.Quote -> b.lines.joinToString(" ") { flat(it) }
            is Block.Heading -> flat(b.c)
            is Block.Bullets -> b.items.joinToString(" ") { flat(it.c) }
            is Block.CodeBlock -> b.v
            Block.Rule -> ""
        }
    }.replace(Regex("\\s+"), " ").trim()
}
