package com.programulsky.forgetmenot.data

import com.programulsky.forgetmenot.domain.AiAnswer
import com.programulsky.forgetmenot.domain.AiRequest
import com.programulsky.forgetmenot.domain.AiResult
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.ChecklistEntry
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.HistoryEntry
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.RepeatRules
import com.programulsky.forgetmenot.domain.ServerInfo
import com.programulsky.forgetmenot.domain.ServerRules
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

/**
 * Содержимое одной записи — как оно лежит в базе (data/ContentDatabase.kt):
 * категории, теги, чек-лист, вложения (этап 4), повтор и история (этап 5),
 * сумма и способ напоминания (этап 6), запрос к ИИ и ответ на него (этап 7),
 * сведения о сервере (этап 8), закрепление (0.10.0).
 */
data class ContentParts(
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
    val isEmpty: Boolean
        get() = categoryIds.isEmpty() && tags.isEmpty() && checklist.isEmpty() && attachments.isEmpty() &&
            repeat == null && history.isEmpty() && money == null && alert == Alert.RING && ai == null && aiResult == null &&
            server == null && !pinned

    companion object {
        val EMPTY = ContentParts()
    }
}

fun Item.contentParts(): ContentParts =
    ContentParts(categoryIds, tags, checklist, attachments, repeat, history, money, alert, ai, aiResult, server, pinned)

fun Item.withContent(parts: ContentParts): Item =
    copy(
        categoryIds = parts.categoryIds,
        tags = parts.tags,
        checklist = parts.checklist,
        attachments = parts.attachments,
        repeat = parts.repeat,
        history = parts.history,
        money = parts.money,
        alert = parts.alert,
        ai = parts.ai,
        aiResult = parts.aiResult,
        server = parts.server,
        pinned = parts.pinned,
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
        // Так же сумма и способ напоминания (этап 6).
        money = local.money ?: server.money,
        alert = if (local.alert == Alert.QUIET) Alert.QUIET else server.alert,
        // Запрос к ИИ (этап 7) — так же; ответ пишет только сервер — серверный.
        // Тот же запрос — каким его знает сервер: версия до 0.8.1 не хранила режим.
        ai = local.ai?.let { mine -> server.ai?.takeIf { it.id == mine.id } ?: mine } ?: server.ai,
        aiResult = server.aiResult ?: local.aiResult,
        // Сервер (этап 8) — как сумма: заведённый здесь — свой, иначе — серверный.
        server = local.server ?: server.server,
        // Закрепление (0.10.0): закрепили здесь после обновления или на другом устройстве.
        pinned = local.pinned || server.pinned,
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
        val money = parts.money
        if (money != null) {
            o.put(
                "money",
                JSONObject()
                    .put("amount", money.amount)
                    .put("currency", money.currency)
                    .put("category", money.category)
                    .put("of", money.of ?: JSONObject.NULL),
            )
        }
        if (parts.alert != Alert.RING) o.put("alert", parts.alert.wire)
        parts.ai?.let { o.put("ai", aiJson(it)) }
        parts.aiResult?.let { o.put("ai_result", aiResultJson(it)) }
        parts.server?.let { o.put("server", serverJson(it)) }
        if (parts.pinned) o.put("pinned", true)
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
                money = moneyOf(o.optJSONObject("money")),
                alert = Alert.fromWire(o.optString("alert", "ring")),
                ai = aiOf(o.optJSONObject("ai")),
                aiResult = aiResultOf(o.optJSONObject("ai_result")),
                server = serverOf(o.optJSONObject("server")),
                pinned = o.optBoolean("pinned", false),
            )
        } catch (e: JSONException) {
            ContentParts.EMPTY
        }
    }

    // ------------------------------------------------ ИИ (этап 7): время — в миллисекундах

    private fun aiJson(r: AiRequest): JSONObject = JSONObject()
        .put("prompt", r.prompt)
        .put("provider", r.provider ?: JSONObject.NULL)
        .put("id", r.id)
        .put("at", r.at.toEpochMilli())
        .put("mode", AiRules.mode(r.mode))

    private fun aiResultJson(r: AiResult): JSONObject {
        val o = JSONObject()
            .put("request_id", r.requestId)
            .put("status", r.status)
            .put("error", r.error ?: JSONObject.NULL)
            .put("provider", r.provider ?: JSONObject.NULL)
            .put("updated_at", r.updatedAt.toEpochMilli())
        val a = r.answer
        if (a != null) {
            o.put(
                "answer",
                JSONObject()
                    .put("request_id", a.requestId)
                    .put("prompt", a.prompt)
                    .put("text", a.text)
                    .put("provider", a.provider)
                    .put("model", a.model)
                    .put("finish", a.finish)
                    .put("at", a.at.toEpochMilli())
                    .put("tokens_in", a.tokensIn ?: JSONObject.NULL)
                    .put("tokens_out", a.tokensOut ?: JSONObject.NULL),
            )
        }
        return o
    }

    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key, "").ifEmpty { null }

    private fun JSONObject.long(key: String): Long? = if (isNull(key) || !has(key)) null else optLong(key)

    private fun aiOf(o: JSONObject?): AiRequest? {
        if (o == null) return null
        return AiRules.clean(
            AiRequest(
                prompt = o.text("prompt") ?: return null,
                provider = o.text("provider"),
                id = o.text("id") ?: return null,
                at = Instant.ofEpochMilli(o.optLong("at", 0L)),
                // База версии до 0.8.1 режима не хранила — обычный.
                mode = AiRules.mode(o.text("mode")),
            ),
        )
    }

    private fun aiResultOf(o: JSONObject?): AiResult? {
        if (o == null) return null
        val answer = o.optJSONObject("answer")?.let { a ->
            AiAnswer(
                requestId = a.text("request_id") ?: return@let null,
                prompt = a.optString("prompt", ""),
                text = a.text("text") ?: return@let null,
                provider = a.optString("provider", ""),
                model = a.optString("model", ""),
                finish = a.optString("finish", "stop"),
                at = Instant.ofEpochMilli(a.optLong("at", 0L)),
                tokensIn = a.long("tokens_in"),
                tokensOut = a.long("tokens_out"),
            )
        }
        return AiResult(
            requestId = o.text("request_id") ?: return null,
            status = o.text("status") ?: return null,
            error = o.text("error"),
            provider = o.text("provider"),
            updatedAt = Instant.ofEpochMilli(o.optLong("updated_at", 0L)),
            answer = answer,
        )
    }

    // ------------------------------------------------ сервер (этап 8): поля как в протоколе

    fun serverJson(s: ServerInfo): JSONObject = JSONObject()
        .put("group", s.group)
        .put("hosting", s.hosting)
        .put("location", s.location)
        .put("ip", s.ip)
        .put("specs", s.specs)
        .put("panel", s.panel)

    /** Сведения о сервере — в базе телефона и в записи с сервера одинаково; объект без полей — тоже сервер. */
    fun serverOf(o: JSONObject?): ServerInfo? {
        if (o == null) return null
        fun field(key: String) = if (o.isNull(key)) "" else o.optString(key, "")
        return ServerRules.clean(
            ServerInfo(
                group = field("group"),
                hosting = field("hosting"),
                location = field("location"),
                ip = field("ip"),
                specs = field("specs"),
                panel = field("panel"),
            ),
        )
    }

    /** Сумма из содержимого — в базе телефона и в записи с сервера одинаково. */
    fun moneyOf(o: JSONObject?): Money? {
        if (o == null || !o.has("amount")) return null
        val of = if (o.isNull("of")) null else o.optString("of", "").ifEmpty { null }
        return MoneyRules.clean(
            Money(
                amount = o.optLong("amount", 0L),
                currency = o.optString("currency", "RUB"),
                category = o.optString("category", "other"),
                of = of,
            ),
        )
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
