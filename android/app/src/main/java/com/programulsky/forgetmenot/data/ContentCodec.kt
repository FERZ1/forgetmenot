package com.programulsky.forgetmenot.data

import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Item
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

/** Содержимое этапа 4 одной записи — как оно лежит в базе (data/ContentDatabase.kt). */
data class ContentParts(
    val categoryIds: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val checklist: List<ChecklistEntry> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
) {
    val isEmpty: Boolean get() = categoryIds.isEmpty() && tags.isEmpty() && checklist.isEmpty() && attachments.isEmpty()

    companion object {
        val EMPTY = ContentParts()
    }
}

fun Item.contentParts(): ContentParts = ContentParts(categoryIds, tags, checklist, attachments)

fun Item.withContent(parts: ContentParts): Item =
    copy(categoryIds = parts.categoryIds, tags = parts.tags, checklist = parts.checklist, attachments = parts.attachments)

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
        return JSONObject()
            .put("category_ids", JSONArray(parts.categoryIds))
            .put("tags", JSONArray(parts.tags))
            .put("checklist", checklist)
            .put("attachments", files)
            .toString()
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
            )
        } catch (e: JSONException) {
            ContentParts.EMPTY
        }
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
