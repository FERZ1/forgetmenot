package com.programulsky.forgetmenot.sync

import com.programulsky.forgetmenot.data.ContentCodec
import com.programulsky.forgetmenot.data.ContentParts
import com.programulsky.forgetmenot.domain.AiAnswer
import com.programulsky.forgetmenot.domain.AiProvider
import com.programulsky.forgetmenot.domain.AiProviderChange
import com.programulsky.forgetmenot.domain.AiRequest
import com.programulsky.forgetmenot.domain.AiResult
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.AiState
import com.programulsky.forgetmenot.domain.AiTestResult
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.Category
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.HistoryEntry
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Release
import com.programulsky.forgetmenot.domain.Reminders
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.RepeatRules
import com.programulsky.forgetmenot.domain.ServerInfo
import com.programulsky.forgetmenot.domain.Status
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Формат обмена с сервером (server/fmn/schemas.py, раздел «синхронизация»).
 * Время уходит в UTC с «Z», а принимается в любом поясе: сервер может
 * отдать и «+00:00», и «+03:00».
 */

/** Запись в том виде, в каком её отдаёт сервер. [json] — исходный текст: он же база для следующей правки. */
data class ServerItem(
    val id: String,
    val title: String,
    val body: String,
    val deadlineAt: Instant?,
    val status: Status,
    val priority: Priority,
    val reminders: List<Int>,
    val createdAt: Instant,
    val updatedAt: Instant,
    val completedAt: Instant?,
    val deletedAt: Instant?,
    val rev: Long,
    val updatedBy: String?,
    val json: String,
    val categoryIds: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val checklist: List<ChecklistEntry> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val repeat: Repeat? = null,
    val history: List<HistoryEntry> = emptyList(),
    val money: Money? = null,
    val alert: Alert = Alert.RING,
    val ai: AiRequest? = null,
    val aiResult: AiResult? = null,
    val server: ServerInfo? = null,
    val pinned: Boolean = false,
) {
    /** Содержимое записи по версии сервера. */
    val content: ContentParts
        get() = ContentParts(categoryIds, tags, checklist, attachments, repeat, history, money, alert, ai, aiResult, server, pinned)

    /** Задача на телефоне по версии сервера; повтор звонка — только местный, он сохраняется. */
    fun toItem(local: Item?): Item = Item(
        id = id,
        title = title,
        body = body,
        deadlineAt = deadlineAt,
        status = status,
        priority = priority,
        reminders = if (deadlineAt == null) emptyList() else Reminders.clean(reminders),
        createdAt = createdAt,
        updatedAt = updatedAt,
        completedAt = completedAt,
        deletedAt = deletedAt,
        snoozeAt = local?.snoozeAt,
        categoryIds = categoryIds,
        tags = tags,
        checklist = checklist,
        attachments = attachments,
        repeat = if (deadlineAt == null) null else repeat,
        history = history,
        money = money,
        alert = alert,
        ai = ai,
        aiResult = aiResult,
        server = server,
        pinned = pinned,
    )
}

/** Лента календаря: включена ли, когда и откуда её забирали последний раз. */
data class FeedState(
    val enabled: Boolean,
    val createdAt: Instant? = null,
    val lastFetchedAt: Instant? = null,
    val lastFetchedFrom: String? = null,
    val fetchCount: Long = 0,
)

/** Telegram (этап 6): что присылать. [summaryAt] — «09:00». [ai] — ответы ИИ (этап 7). */
data class TelegramSettings(
    val payments: Boolean = true,
    val tasks: Boolean = true,
    val summary: Boolean = true,
    val summaryAt: String = "09:00",
    val ai: Boolean = true,
)

/** Telegram: настроен ли бот на сервере ([bot] — «@имя»), привязан ли чат, что присылать. */
data class TelegramState(
    val available: Boolean,
    val bot: String? = null,
    val linked: Boolean = false,
    val settings: TelegramSettings = TelegramSettings(),
)

data class SyncResultEntry(
    val id: String,
    val result: String,
    val rev: Long?,
    val item: ServerItem?,
    val detail: String?,
)

data class QuietSettings(val enabled: Boolean, val from: LocalTime, val to: LocalTime)

/** Ответ на правку категории: ok, duplicate (в [category] — уже существующая), rejected, gone. */
data class CategoryResultEntry(
    val id: String,
    val result: String,
    val category: Category?,
    val detail: String?,
)

data class SyncReply(
    val instanceId: String,
    val reset: Boolean,
    val results: List<SyncResultEntry>,
    val deletionResults: List<SyncResultEntry>,
    val items: List<ServerItem>,
    val deleted: List<String>,
    val cursor: String,
    val more: Boolean,
    val quiet: QuietSettings?,
    val categoryResults: List<CategoryResultEntry> = emptyList(),
    /** Весь список категорий — только если он изменился с [categoriesTag], присланной телефоном. */
    val categories: List<Category>? = null,
    val categoriesTag: String = "",
)

data class RemoteAck(val action: String, val device: String?)

data class AckState(
    val gone: Boolean,
    val status: Status?,
    val deleted: Boolean,
    val acks: List<RemoteAck>,
) {
    /**
     * Ответили ли на звонок где-то ещё — тогда он гаснет и здесь.
     *
     * «Такой записи на сервере нет» что-то значит, только если сервер её уже
     * видел ([knownToServer]): новая запись, созданная без связи, могла ещё
     * не доехать — её звонок гасить нельзя.
     */
    fun answeredElsewhere(knownToServer: Boolean): Boolean =
        (gone && knownToServer) || deleted || (status != null && !status.isOpen) || acks.any { it.action != "shown" }
}

data class RemoteDevice(
    val id: String,
    val name: String,
    val platform: String,
    val lastSeenAt: Instant?,
    val current: Boolean,
)

object Protocol {
    fun iso(moment: Instant): String = DateTimeFormatter.ISO_INSTANT.format(moment)

    fun time(text: String): Instant = OffsetDateTime.parse(text).toInstant()

    private fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key)

    private fun JSONObject.moment(key: String): Instant? = str(key)?.let(::time)

    private fun nullable(value: Any?): Any = value ?: JSONObject.NULL

    /** Запись телефона для сервера — с содержимым этапа 4, приведённым к правилам сервера. */
    fun itemJson(item: Item): JSONObject {
        val clean = ContentRules.clean(item)
        val checklist = JSONArray()
        for (e in clean.checklist) {
            checklist.put(JSONObject().put("id", e.id).put("text", e.text).put("done", e.done).put("position", e.position))
        }
        val attachments = JSONArray()
        for (a in clean.attachments) {
            attachments.put(
                JSONObject()
                    .put("id", a.id)
                    .put("name", a.name)
                    .put("mime", a.mime)
                    .put("size", a.size)
                    .put("sha256", a.sha256)
                    .put("created_at", iso(a.createdAt)),
            )
        }
        return JSONObject()
            .put("id", item.id)
            .put("title", item.title)
            .put("body", item.body)
            .put("deadline_at", nullable(item.deadlineAt?.let(::iso)))
            .put("status", item.status.wire)
            .put("priority", item.priority.wire)
            .put("reminders", JSONArray(if (item.deadlineAt == null) emptyList() else item.reminders))
            .put("created_at", iso(item.createdAt))
            .put("completed_at", nullable(item.completedAt?.let(::iso)))
            .put("deleted_at", nullable(item.deletedAt?.let(::iso)))
            .put("category_ids", JSONArray(clean.categoryIds))
            .put("tags", JSONArray(clean.tags))
            .put("checklist", checklist)
            .put("attachments", attachments)
            // Без срока повтора не бывает: ContentRules.clean его уже снял.
            .put("repeat", nullable(clean.repeat?.let(::repeatJson)))
            .put("history", historyJson(clean.history))
            // Этап 6: null — «без суммы».
            .put("money", nullable(clean.money?.let(::moneyJson)))
            .put("alert", clean.alert.wire)
            // Этап 7: null — «запроса к ИИ нет». Ответ (ai_result) пишет только сервер — его не шлём.
            .put("ai", nullable(clean.ai?.let(::aiJson)))
            // Этап 8: null — «не сервер». Поле шлётся всегда: без него сервер считает,
            // что телефон о серверах не знает, и оставляет их как были.
            .put("server", nullable(clean.server?.let(ContentCodec::serverJson)))
            // 0.10.0: закреплена ли запись — шлётся всегда, как и сервер.
            .put("pinned", clean.pinned)
    }

    fun aiJson(request: AiRequest): JSONObject = JSONObject()
        .put("prompt", request.prompt)
        .put("provider", nullable(request.provider))
        .put("id", request.id)
        .put("at", iso(request.at))
        .put("mode", AiRules.mode(request.mode))

    fun moneyJson(money: Money): JSONObject = JSONObject()
        .put("amount", money.amount)
        .put("currency", money.currency)
        .put("category", money.category)
        .put("of", nullable(money.of))

    fun repeatJson(rule: Repeat): JSONObject = JSONObject()
        .put("freq", rule.freq.wire)
        .put("every", rule.every)
        .put("days", JSONArray(rule.days))
        .put("anchor", iso(rule.anchor))

    private fun historyJson(history: List<HistoryEntry>): JSONArray {
        val array = JSONArray()
        for (h in history) {
            array.put(JSONObject().put("at", iso(h.at)).put("done", h.done).put("when", iso(h.whenMarked)))
        }
        return array
    }

    private fun repeatOf(o: JSONObject?): Repeat? {
        if (o == null) return null
        val freq = Freq.fromWire(o.optString("freq")) ?: return null
        val anchor = o.str("anchor")?.let { runCatching { time(it) }.getOrNull() } ?: return null
        val days = o.optJSONArray("days")
        return RepeatRules.clean(
            Repeat(
                freq = freq,
                every = o.optInt("every", 1),
                days = if (days == null) emptyList() else List(days.length()) { days.optInt(it, 0) },
                anchor = anchor,
            ),
        )
    }

    private fun historyOf(array: JSONArray?): List<HistoryEntry> {
        if (array == null) return emptyList()
        val entries = List(array.length()) { array.optJSONObject(it) }.filterNotNull().mapNotNull { h ->
            val at = h.str("at")?.let { runCatching { time(it) }.getOrNull() } ?: return@mapNotNull null
            val marked = h.str("when")?.let { runCatching { time(it) }.getOrNull() } ?: return@mapNotNull null
            HistoryEntry(at = at, done = h.optBoolean("done", false), whenMarked = marked)
        }
        return RepeatRules.cleanHistory(entries)
    }

    /** Лента календаря из ответа сервера (GET /api/v1/calendar-feed). */
    fun parseFeedState(o: JSONObject): FeedState = FeedState(
        enabled = o.optBoolean("enabled", false),
        createdAt = o.moment("created_at"),
        lastFetchedAt = o.moment("last_fetched_at"),
        lastFetchedFrom = o.str("last_fetched_from"),
        fetchCount = o.optLong("fetch_count", 0L),
    )

    /** Telegram из ответа сервера (GET /api/v1/telegram). Время сводки — без секунд. */
    fun parseTelegramState(o: JSONObject): TelegramState {
        val s = o.optJSONObject("settings") ?: JSONObject()
        return TelegramState(
            available = o.optBoolean("available", false),
            bot = o.str("bot"),
            linked = o.optBoolean("linked", false),
            settings = TelegramSettings(
                payments = s.optBoolean("payments", true),
                tasks = s.optBoolean("tasks", true),
                summary = s.optBoolean("summary", true),
                summaryAt = (s.str("summary_at") ?: "09:00").take(5),
                ai = s.optBoolean("ai", true),
            ),
        )
    }

    fun telegramSettingsJson(s: TelegramSettings): JSONObject = JSONObject()
        .put("payments", s.payments)
        .put("tasks", s.tasks)
        .put("summary", s.summary)
        .put("summary_at", s.summaryAt)
        .put("ai", s.ai)

    // ------------------------------------------------------------- ИИ (этап 7)

    /** Настройки ИИ из ответа сервера (GET /api/v1/ai). Ключей в ответе нет — только «задан». */
    fun parseAiState(o: JSONObject): AiState {
        val list = o.optJSONArray("providers")
        val providers: List<AiProvider> = if (list == null) {
            emptyList()
        } else {
            List(list.length()) { list.optJSONObject(it) }.filterNotNull().mapNotNull { p ->
                AiProvider(
                    id = p.str("id")?.takeIf { AiRules.isProvider(it) } ?: return@mapNotNull null,
                    kind = p.str("kind") ?: "openai",
                    title = p.str("title").orEmpty(),
                    baseUrl = p.str("base_url").orEmpty(),
                    model = p.str("model").orEmpty(),
                    keySet = p.optBoolean("key_set", false),
                    ready = p.optBoolean("ready", false),
                    custom = p.optBoolean("custom", false),
                )
            }
        }
        return AiState(
            enabled = o.optBoolean("enabled", false),
            defaultProvider = o.str("default_provider")?.takeIf { AiRules.isProvider(it) } ?: AiRules.HOME,
            providers = providers,
            perHour = o.optInt("per_hour", 0),
        )
    }

    /** Правка модели: только то, что меняется. */
    fun aiProviderJson(change: AiProviderChange): JSONObject {
        val o = JSONObject()
        change.title?.let { o.put("title", it) }
        change.baseUrl?.let { o.put("base_url", it) }
        change.model?.let { o.put("model", it) }
        change.key?.let { o.put("key", it) }
        return o
    }

    /**
     * Выпуск в канале обновлений (0.9.0), GET /api/v1/updates/android. Версия не из
     * трёх чисел, нет сборки, sha256 или адреса — не выпуск.
     */
    fun parseRelease(o: JSONObject): Release? {
        val version = o.str("version")?.takeIf { RELEASE_VERSION.matches(it) } ?: return null
        val build = o.optLong("build", 0L).takeIf { it > 0 } ?: return null
        val sha256 = o.str("sha256")?.lowercase()?.takeIf { SHA256.matches(it) } ?: return null
        val url = o.str("url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return null
        return Release(
            version = version,
            build = build,
            notes = o.str("notes").orEmpty().take(2000),
            size = o.optLong("size", 0L).coerceAtLeast(0L),
            sha256 = sha256,
            url = url,
        )
    }

    private val RELEASE_VERSION = Regex("^[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,6}$")
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun parseAiTest(o: JSONObject): AiTestResult = AiTestResult(
        ok = o.optBoolean("ok", false),
        text = o.str("text"),
        model = o.str("model"),
        ms = if (o.isNull("ms")) null else o.optLong("ms"),
        error = o.str("error"),
    )

    private fun aiOf(o: JSONObject?): AiRequest? {
        if (o == null) return null
        val at = o.str("at")?.let { runCatching { time(it) }.getOrNull() } ?: return null
        val prompt = o.str("prompt") ?: return null
        val id = o.str("id") ?: return null
        // Сервер до 0.8.1 режима не присылает — обычный.
        val mode = AiRules.mode(o.str("mode"))
        return AiRules.clean(AiRequest(prompt = prompt, provider = o.str("provider"), id = id, at = at, mode = mode))
    }

    private fun aiResultOf(o: JSONObject?): AiResult? {
        if (o == null) return null
        val answer = o.optJSONObject("answer")?.let { a ->
            AiAnswer(
                requestId = a.str("request_id") ?: return@let null,
                prompt = a.str("prompt").orEmpty(),
                text = a.str("text") ?: return@let null,
                provider = a.str("provider").orEmpty(),
                model = a.str("model").orEmpty(),
                finish = a.str("finish") ?: "stop",
                at = a.str("at")?.let { runCatching { time(it) }.getOrNull() } ?: return@let null,
                tokensIn = if (a.isNull("tokens_in")) null else a.optLong("tokens_in"),
                tokensOut = if (a.isNull("tokens_out")) null else a.optLong("tokens_out"),
            )
        }
        return AiResult(
            requestId = o.str("request_id") ?: return null,
            status = o.str("status") ?: return null,
            error = o.str("error"),
            provider = o.str("provider"),
            updatedAt = o.str("updated_at")?.let { runCatching { time(it) }.getOrNull() } ?: return null,
            answer = answer,
        )
    }

    fun categoryJson(category: Category): JSONObject = JSONObject()
        .put("id", category.id)
        .put("name", category.name)
        .put("color", category.color)
        .put("position", category.position)

    private fun strings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return List(array.length()) { array.optString(it, "") }.filter { it.isNotEmpty() }
    }

    /** Поля этапа 4. У записи от сервера до этапа 4 (и у баз, сохранённых тогда) их нет — пусто. */
    private fun checklistOf(array: JSONArray?): List<ChecklistEntry> {
        if (array == null) return emptyList()
        return List(array.length()) { array.optJSONObject(it) }.filterNotNull().mapNotNull { e ->
            val id = e.str("id") ?: return@mapNotNull null
            val text = e.str("text") ?: return@mapNotNull null
            ChecklistEntry(id = id, text = text, done = e.optBoolean("done", false), position = e.optInt("position", 0))
        }
    }

    private fun attachmentsOf(array: JSONArray?): List<Attachment> {
        if (array == null) return emptyList()
        return List(array.length()) { array.optJSONObject(it) }.filterNotNull().mapNotNull { a ->
            val id = a.str("id") ?: return@mapNotNull null
            val name = a.str("name") ?: return@mapNotNull null
            val created = a.str("created_at")?.let { runCatching { time(it) }.getOrNull() } ?: return@mapNotNull null
            Attachment(
                id = id,
                name = name,
                mime = a.str("mime") ?: "application/octet-stream",
                size = a.optLong("size", 0L),
                sha256 = a.str("sha256").orEmpty(),
                createdAt = created,
                uploaded = a.optBoolean("uploaded", false),
            )
        }
    }

    /** Содержимое (этапы 4–8) из записи — серверной или базы, сохранённой телефоном. Нет полей — пусто. */
    fun contentOf(o: JSONObject): ContentParts = ContentParts(
        categoryIds = strings(o.optJSONArray("category_ids")),
        tags = strings(o.optJSONArray("tags")),
        checklist = checklistOf(o.optJSONArray("checklist")),
        attachments = attachmentsOf(o.optJSONArray("attachments")),
        repeat = repeatOf(o.optJSONObject("repeat")),
        history = historyOf(o.optJSONArray("history")),
        money = ContentCodec.moneyOf(o.optJSONObject("money")),
        alert = Alert.fromWire(o.str("alert")),
        ai = aiOf(o.optJSONObject("ai")),
        aiResult = aiResultOf(o.optJSONObject("ai_result")),
        server = ContentCodec.serverOf(o.optJSONObject("server")),
        // Нет поля — сервер до 0.10.0: не закреплена.
        pinned = o.optBoolean("pinned", false),
    )

    fun parseCategory(o: JSONObject): Category? {
        val id = o.str("id") ?: return null
        val name = o.str("name") ?: return null
        return Category(
            id = id,
            name = name,
            color = ContentRules.cleanColor(o.str("color") ?: ContentRules.DEFAULT_COLOR),
            position = o.optInt("position", 0),
        )
    }

    fun parseItem(o: JSONObject): ServerItem {
        val reminders = o.optJSONArray("reminders")
        return ServerItem(
            id = o.getString("id"),
            title = o.getString("title"),
            body = o.optString("body", ""),
            deadlineAt = o.moment("deadline_at"),
            status = Status.fromWire(o.getString("status")),
            priority = Priority.fromWire(o.getString("priority")),
            reminders = if (reminders == null) emptyList() else List(reminders.length()) { reminders.getInt(it) },
            createdAt = time(o.getString("created_at")),
            updatedAt = time(o.getString("updated_at")),
            completedAt = o.moment("completed_at"),
            deletedAt = o.moment("deleted_at"),
            rev = o.getLong("rev"),
            updatedBy = o.str("updated_by"),
            json = o.toString(),
        ).let { item ->
            val content = contentOf(o)
            item.copy(
                categoryIds = content.categoryIds,
                tags = content.tags,
                checklist = content.checklist,
                attachments = content.attachments,
                repeat = content.repeat,
                history = content.history,
                money = content.money,
                alert = content.alert,
                ai = content.ai,
                aiResult = content.aiResult,
                server = content.server,
                pinned = content.pinned,
            )
        }
    }

    fun parseItem(json: String): ServerItem = parseItem(JSONObject(json))

    private fun parseResults(array: JSONArray?): List<SyncResultEntry> {
        if (array == null) return emptyList()
        return List(array.length()) { index ->
            val o = array.getJSONObject(index)
            SyncResultEntry(
                id = o.getString("id"),
                result = o.getString("result"),
                rev = if (o.isNull("rev")) null else o.getLong("rev"),
                item = o.optJSONObject("item")?.let { parseItem(it) },
                detail = o.str("detail"),
            )
        }
    }

    fun parseReply(o: JSONObject): SyncReply {
        val items = o.optJSONArray("items")
        val deleted = o.optJSONArray("deleted")
        val settings = o.optJSONObject("settings")
        val categoryResults = o.optJSONArray("category_results")
        val categories = o.optJSONArray("categories")
        return SyncReply(
            instanceId = o.getString("instance_id"),
            reset = o.optBoolean("reset", false),
            results = parseResults(o.optJSONArray("results")),
            deletionResults = parseResults(o.optJSONArray("deletion_results")),
            items = if (items == null) emptyList() else List(items.length()) { parseItem(items.getJSONObject(it)) },
            deleted = if (deleted == null) emptyList() else List(deleted.length()) { deleted.getString(it) },
            cursor = o.getString("cursor"),
            more = o.optBoolean("more", false),
            quiet = settings?.let {
                QuietSettings(
                    enabled = it.getBoolean("quiet_enabled"),
                    from = LocalTime.parse(it.getString("quiet_from")),
                    to = LocalTime.parse(it.getString("quiet_to")),
                )
            },
            categoryResults = if (categoryResults == null) {
                emptyList()
            } else {
                List(categoryResults.length()) { categoryResults.optJSONObject(it) }.filterNotNull().mapNotNull { r ->
                    val id = r.str("id") ?: return@mapNotNull null
                    val result = r.str("result") ?: return@mapNotNull null
                    CategoryResultEntry(id, result, r.optJSONObject("category")?.let { parseCategory(it) }, r.str("detail"))
                }
            },
            categories = categories?.let { list -> List(list.length()) { list.optJSONObject(it) }.filterNotNull().mapNotNull { parseCategory(it) } },
            categoriesTag = o.str("categories_tag").orEmpty(),
        )
    }

    fun parseAckState(o: JSONObject): AckState {
        val acks = o.optJSONArray("acks")
        return AckState(
            gone = o.optBoolean("gone", false),
            status = o.str("status")?.let { Status.fromWire(it) },
            deleted = o.optBoolean("deleted", false),
            acks = if (acks == null) {
                emptyList()
            } else {
                List(acks.length()) { index ->
                    val a = acks.getJSONObject(index)
                    RemoteAck(action = a.getString("action"), device = a.str("device"))
                }
            },
        )
    }

    fun parseDevices(array: JSONArray): List<RemoteDevice> = List(array.length()) { index ->
        val o = array.getJSONObject(index)
        RemoteDevice(
            id = o.getString("id"),
            name = o.optString("name", ""),
            platform = o.optString("platform", "other"),
            lastSeenAt = o.moment("last_seen_at"),
            current = o.optBoolean("current", false),
        )
    }
}
