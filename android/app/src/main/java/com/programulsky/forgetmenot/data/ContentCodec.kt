package com.programulsky.forgetmenot.data

import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.HistoryEntry
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.RepeatRules
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

/**
 * Содержимое одной записи — как оно лежит в базе (data/ContentDatabase.kt):
 * категории, теги, чек-лист, вложения (этап 4), повтор и история (этап 5).
 */
data class ContentParts(
    val categoryIds: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val checklist: List<ChecklistEntry> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val repeat: Repeat? = null,
    val history: List<HistoryEntry> = emptyList(),
) {
    val isEmpty: Boolean
        get() = categoryIds.isEmpty() && tags.isEmpty() && checklist.isEmpty() && attachments.isEmpty() &&
            repeat == null && history.isEmpty()

    companion object {
        val EMPTY = ContentParts()
    }
}

fun Item.contentParts(): ContentParts = ContentParts(categoryIds, tags, checklist, attachments, repeat, history)

fun Item.withContent(parts: ContentParts): Item =
    copy(
        categoryIds = parts.categoryIds,
        tags = parts.tags,
        checklist = parts.checklist,
        attachments = parts.attachments,
        repeat = parts.repeat,
        history = parts.history,
    )

/** Сдвиг мест своих пунктов при объединении: они встают после серверных. */
private const val LOCAL_AFTER = 1_000_000

/**
 * Объединить содержимое сервера со своим (переход на этап 4): серверное — как
 * есть, своё, добавленное здесь, — после него. Ничего не теряется.
 */
fun mergeContent(server: ContentParts, local: ContentParts): ContentParts {
    val serverIds = server.checklist.map { it.id }.toSet()
    return ContentParts(
        categoryIds = (server.categoryIds + local.categoryIds).distinct().take(ContentRules.MAX_ITEM_CATEGORIES),
        tags = ContentRules.cleanTags(server.tags + local.tags),
        checklist = ContentRules.cleanChecklist(
            server.checklist + local.checklist.filter { it.id !in serverIds }.map { it.copy(position = it.position + LOCAL_AFTER) },
        ),
        attachments = (server.attachments + local.attachments).distinctBy { it.id }.take(ContentRules.MAX_ATTACHMENTS),
        // Повтор, заведённый здесь после обновления, — свой; иначе — серверный.
        repeat = local.repeat ?: server.repeat,
        history = RepeatRules.unionHistory(server.history, local.history),
    )
}

/** Запись в базу и обратно. Испорченный текст читается как пустое содержимое, а не роняет приложение. */
object ContentCodec {
    fun encode(parts: ContentParts): String {
        val checklist = JSONArray()
        for (e in parts.checklist) {
            checklist.put(JSONObject().put("id", e.id).put("text", e.text).put("done", e.done).put("position", e.position))
        }
        val files = JSONArray()
        for (a in parts.attachments) {
            files.put(
                JSONObject()
                    .put("id", a.id)
                    .put("name", a.name)
                    .put("mime", a.mime)
                    .put("size", a.size)
                    .put("sha256", a.sha256)
                    .put("created_at", a.createdAt.toEpochMilli())
                    .put("uploaded", a.uploaded),
            )
        }
        val history = JSONArray()
        for (h in parts.history) {
            history.put(JSONObject().put("at", h.at.toEpochMilli()).put("done", h.done).put("when", h.whenMarked.toEpochMilli()))
        }
        val o = JSONObject()
            .put("category_ids", JSONArray(parts.categoryIds))
            .put("tags", JSONArray(parts.tags))
            .put("checklist", checklist)
            .put("attachments", files)
            .put("history", history)
        val rule = parts.repeat
        if (rule != null) {
            o.put(
                "repeat",
                JSONObject()
                    .put("freq", rule.freq.wire)
                    .put("every", rule.every)
                    .put("days", JSONArray(rule.days))
                    .put("anchor", rule.anchor.toEpochMilli()),
            )
        }
        return o.toString()
    }

    fun decode(json: String?): ContentParts {
        if (json.isNullOrBlank()) return ContentParts.EMPTY
        return try {
            val o = JSONObject(json)
            ContentParts(
                categoryIds = strings(o.optJSONArray("category_ids")),
                tags = strings(o.optJSONArray("tags")),
                checklist = objects(o.optJSONArray("checklist")).map {
                    ChecklistEntry(
                        id = it.getString("id"),
                        text = it.getString("text"),
                        done = it.optBoolean("done", false),
                        position = it.optInt("position", 0),
                    )
                },
                attachments = objects(o.optJSONArray("attachments")).map {
                    Attachment(
                        id = it.getString("id"),
                        name = it.getString("name"),
                        mime = it.optString("mime", "application/octet-stream"),
                        size = it.getLong("size"),
                        sha256 = it.optString("sha256", ""),
                        createdAt = Instant.ofEpochMilli(it.getLong("created_at")),
                        uploaded = it.optBoolean("uploaded", false),
                    )
                },
                repeat = o.optJSONObject("repeat")?.let { r ->
                    Freq.fromWire(r.optString("freq"))?.let { freq ->
                        Repeat(
                            freq = freq,
                            every = r.optInt("every", 1),
                            days = ints(r.optJSONArray("days")),
                            anchor = Instant.ofEpochMilli(r.getLong("anchor")),
                        )
                    }
                },
                history = objects(o.optJSONArray("history")).map {
                    HistoryEntry(
                        at = Instant.ofEpochMilli(it.getLong("at")),
                        done = it.optBoolean("done", false),
                        whenMarked = Instant.ofEpochMilli(it.getLong("when")),
                    )
                },
            )
        } catch (e: JSONException) {
            ContentParts.EMPTY
        }
    }

    private fun ints(array: JSONArray?): List<Int> {
        if (array == null) return emptyList()
        return List(array.length()) { array.optInt(it, 0) }.filter { it in 1..7 }
    }

    private fun strings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return List(array.length()) { array.optString(it, "") }.filter { it.isNotEmpty() }
    }

    private fun objects(array: JSONArray?): List<JSONObject> {
        if (array == null) return emptyList()
        return List(array.length()) { array.optJSONObject(it) }.filterNotNull()
    }
}
