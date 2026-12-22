package com.programulsky.forgetmenot.domain

import java.util.Locale
import java.util.UUID

/**
 * Содержимое записи этапа 4 — категории, теги, чек-лист, вложения — и правила
 * для него. Пороги и чистка те же, что на сервере (server/fmn/schemas.py):
 * сервер отвергает весь обмен, если что-то в нём не проходит, поэтому всё
 * чистится здесь, до записи в базу.
 */
object ContentRules {
    const val MAX_TAG = 64
    const val MAX_TAGS = 20
    const val MAX_ITEM_CATEGORIES = 20
    const val MAX_CATEGORY_NAME = 60
    const val MAX_CATEGORY_POSITION = 10_000
    const val MAX_CHECKLIST = 200
    const val MAX_CHECKLIST_TEXT = 500
    const val MAX_ATTACHMENTS = 20
    const val MAX_FILENAME = 255
    const val MAX_ATTACHMENT_BYTES = 25L * 1024 * 1024
    const val DEFAULT_COLOR = "#2F5FC4"

    /** Цвета категорий на выбор — из палитры приложения. */
    val COLORS = listOf("#2F5FC4", "#D9A422", "#2A8A5F", "#8FB4E8", "#C63B33", "#D97A1E", "#7A5BC4", "#4A5869")

    private val HEX_COLOR = Regex("^#[0-9A-Fa-f]{6}$")

    /** Обрезка по символам, а не по половинкам: эмодзи не рвётся посередине. */
    fun take(text: String, limit: Int): String =
        if (text.codePointCount(0, text.length) <= limit) text else text.substring(0, text.offsetByCodePoints(0, limit))

    /** Одна строка: управляющие символы — пробелы, пробелы подряд — один, по краям — ничего. */
    fun cleanLine(text: String, limit: Int): String {
        val out = StringBuilder(text.length)
        var space = false
        for (ch in text) {
            if (ch.isWhitespace() || Character.isISOControl(ch)) {
                space = out.isNotEmpty()
            } else {
                if (space) out.append(' ')
                space = false
                out.append(ch)
            }
        }
        return take(out.toString(), limit).trimEnd()
    }

    /** Цвет категории — «#RRGGBB»; всё остальное заменяется цветом по умолчанию. */
    fun cleanColor(color: String): String {
        val c = color.trim()
        return if (HEX_COLOR.matches(c)) c.uppercase(Locale.ROOT) else DEFAULT_COLOR
    }

    /** Имя файла без пути — для показа и для сохранения. */
    fun cleanFileName(name: String): String {
        val base = name.replace('\\', '/').substringAfterLast('/')
        return cleanLine(base, MAX_FILENAME).ifEmpty { "file" }
    }

    /** Цвет новой категории: первый из палитры, которого ещё нет, — иначе по кругу. */
    fun nextColor(existing: List<Category>): String {
        val used = existing.map { it.color.uppercase(Locale.ROOT) }.toSet()
        return COLORS.firstOrNull { it !in used } ?: COLORS[existing.size % COLORS.size]
    }

    /** Теги без повторов без учёта регистра: «ПК» и «пк» — один тег. */
    fun cleanTags(tags: List<String>): List<String> {
        val seen = HashSet<String>()
        return tags.asSequence()
            .map { cleanLine(it.removePrefix("#"), MAX_TAG) }
            .filter { it.isNotEmpty() && seen.add(it.lowercase(Locale.ROOT)) }
            .take(MAX_TAGS)
            .toList()
    }

    /** Пункты по порядку, места подряд с нуля; пустые и повторы — прочь. */
    fun cleanChecklist(entries: List<ChecklistEntry>): List<ChecklistEntry> {
        val seen = HashSet<String>()
        return entries.asSequence()
            .map { it.copy(text = cleanLine(it.text, MAX_CHECKLIST_TEXT)) }
            .filter { it.text.isNotEmpty() && it.id.isNotEmpty() }
            .sortedWith(compareBy<ChecklistEntry> { it.position }.thenBy { it.id })
            .filter { seen.add(it.id) }
            .take(MAX_CHECKLIST)
            .mapIndexed { index, entry -> entry.copy(position = index) }
            .toList()
    }

    /** Привести содержимое записи к правилам сервера. */
    fun clean(item: Item): Item {
        val categories = item.categoryIds.filter { it.isNotEmpty() }.distinct().take(MAX_ITEM_CATEGORIES)
        val files = item.attachments.distinctBy { it.id }.take(MAX_ATTACHMENTS)
        return item.copy(
            categoryIds = categories,
            tags = cleanTags(item.tags),
            checklist = cleanChecklist(item.checklist),
            attachments = files,
            // Без срока повтора не бывает — так же считает и сервер.
            repeat = if (item.deadlineAt == null) null else item.repeat?.let { RepeatRules.clean(it) },
            history = RepeatRules.cleanHistory(item.history),
            money = MoneyRules.clean(item.money),
            ai = AiRules.clean(item.ai),
            server = item.server?.let { ServerRules.clean(it) },
        )
    }

    // ---------------------------------------------------------------- чек-лист

    fun addEntry(list: List<ChecklistEntry>, text: String, id: String = UUID.randomUUID().toString()): List<ChecklistEntry> {
        val clean = cleanLine(text, MAX_CHECKLIST_TEXT)
        if (clean.isEmpty() || list.size >= MAX_CHECKLIST) return list
        return cleanChecklist(list + ChecklistEntry(id = id, text = clean, position = Int.MAX_VALUE))
    }

    fun setEntry(list: List<ChecklistEntry>, entryId: String, text: String? = null, done: Boolean? = null): List<ChecklistEntry> =
        list.map { e ->
            if (e.id != entryId) {
                e
            } else {
                val nextText = text?.let { cleanLine(it, MAX_CHECKLIST_TEXT) }?.takeIf { it.isNotEmpty() } ?: e.text
                e.copy(text = nextText, done = done ?: e.done)
            }
        }

    fun removeEntry(list: List<ChecklistEntry>, entryId: String): List<ChecklistEntry> =
        cleanChecklist(list.filter { it.id != entryId })

    /** Переставить пункт на место [index] (считая с нуля). */
    fun moveEntry(list: List<ChecklistEntry>, entryId: String, index: Int): List<ChecklistEntry> {
        val ordered = cleanChecklist(list).toMutableList()
        val from = ordered.indexOfFirst { it.id == entryId }
        if (from < 0) return ordered
        val entry = ordered.removeAt(from)
        ordered.add(index.coerceIn(0, ordered.size), entry)
        return ordered.mapIndexed { position, e -> e.copy(position = position) }
    }

    /** «чек-лист 1/3» в строке списка. */
    fun progress(item: Item): Pair<Int, Int> = item.checklist.count { it.done } to item.checklist.size

    // ----------------------------------------------------------------- вложения

    private val MIME = mapOf(
        "pdf" to "application/pdf",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "heic" to "image/heic",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "csv" to "text/csv",
        "json" to "application/json",
        "zip" to "application/zip",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "ogg" to "audio/ogg",
        "wav" to "audio/wav",
        "mp4" to "video/mp4",
        "mov" to "video/quicktime",
    )

    /** Тип файла по расширению — если система его не назвала. */
    fun mimeFor(name: String): String =
        MIME[name.substringAfterLast('.', "").lowercase(Locale.ROOT)] ?: "application/octet-stream"

    /** Тип, который примет сервер: «вид/подвид» без пробелов, иначе — просто байты. */
    fun cleanMime(mime: String?): String {
        val m = mime?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (m.isEmpty() || m.length > 127 || m.any { it.isWhitespace() } || '/' !in m) "application/octet-stream" else m
    }
}
