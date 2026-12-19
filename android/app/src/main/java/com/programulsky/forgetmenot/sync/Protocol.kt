package com.programulsky.forgetmenot.sync

import com.programulsky.forgetmenot.data.ContentParts
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.Category
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Reminders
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
) {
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
    )
}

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

    /** Содержимое этапа 4 из записи — серверной или базы, сохранённой телефоном. Нет полей — пусто. */
    fun contentOf(o: JSONObject): ContentParts = ContentParts(
        categoryIds = strings(o.optJSONArray("category_ids")),
        tags = strings(o.optJSONArray("tags")),
        checklist = checklistOf(o.optJSONArray("checklist")),
        attachments = attachmentsOf(o.optJSONArray("attachments")),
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
            item.copy(categoryIds = content.categoryIds, tags = content.tags, checklist = content.checklist, attachments = content.attachments)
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
