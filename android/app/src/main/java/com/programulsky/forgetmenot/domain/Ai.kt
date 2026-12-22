package com.programulsky.forgetmenot.domain

import java.time.Instant
import java.util.UUID

/**
 * Запрос к ИИ из задачи (этап 7). Новый [id] — новый запрос: поменяли текст,
 * модель или режим, нажали «Спросить ещё раз». [provider] null — модель по
 * умолчанию из настроек. [mode] (0.8.1) — «deep»: глубокий анализ своей
 * нейросетью, с рассуждениями; облака его не замечают. Отвечает сервер; телефон
 * только задаёт вопрос и показывает ответ.
 */
data class AiRequest(
    val prompt: String,
    val provider: String? = null,
    val id: String,
    val at: Instant,
    val mode: String = AiRules.STANDARD,
)

/** Последний полученный ответ — вместе с запросом, на который он отвечал. */
data class AiAnswer(
    val requestId: String,
    val prompt: String,
    val text: String,
    val provider: String,
    val model: String,
    /** «stop» — ответ целиком, «length» — обрезан пределом модели. */
    val finish: String,
    val at: Instant,
    val tokensIn: Long? = null,
    val tokensOut: Long? = null,
)

/**
 * Что сервер сделал с запросом: queued, running, waiting, done, failed. Пишет
 * только сервер; телефон хранит и показывает, но не отправляет.
 */
data class AiResult(
    val requestId: String,
    val status: String,
    val error: String? = null,
    val provider: String? = null,
    val updatedAt: Instant,
    val answer: AiAnswer? = null,
)

/** Модель в настройках. Ключ сюда не приходит никогда — только «задан». */
data class AiProvider(
    val id: String,
    val kind: String,
    val title: String,
    val baseUrl: String,
    val model: String,
    val keySet: Boolean,
    /** Готов к работе: есть адрес, модель и (у облака) ключ. */
    val ready: Boolean,
    /** Свой сервер: адрес и название задаёт человек. */
    val custom: Boolean,
)

/** Настройки ИИ с сервера. [enabled] — владелец сервера включил ИИ этой учётной записи. */
data class AiState(
    val enabled: Boolean,
    val defaultProvider: String = AiRules.HOME,
    val providers: List<AiProvider> = emptyList(),
    val perHour: Int = 0,
)

/** Правка модели: чего нет — не меняется; key "" — убрать ключ. */
data class AiProviderChange(
    val title: String? = null,
    val baseUrl: String? = null,
    val model: String? = null,
    val key: String? = null,
) {
    val isEmpty: Boolean get() = title == null && baseUrl == null && model == null && key == null
}

/** Итог кнопки «Проверить». */
data class AiTestResult(
    val ok: Boolean,
    val text: String? = null,
    val model: String? = null,
    val ms: Long? = null,
    val error: String? = null,
)

/** Что сейчас с запросом задачи — для карточки. */
enum class AiStage { UNSENT, QUEUED, RUNNING, WAITING, FAILED, DONE }

data class AiView(
    val stage: AiStage,
    /** Объяснение сервера: почему ждём или почему не вышло. */
    val error: String?,
    /** Последний ответ — на этот запрос или на прежний. */
    val answer: AiAnswer?,
    /** Ответ на прежний запрос: текст или модель с тех пор поменяли. */
    val old: Boolean,
    /** Модель, которой адресован запрос: выбранная или та, что назвал сервер. */
    val provider: String?,
)

/**
 * Правила запроса к ИИ — те же, что у программы для Windows (src/lib/ai.ts и
 * ядро, repo.rs: new_request) и сервера (server/fmn/ai).
 */
object AiRules {
    const val HOME = "home"
    const val STANDARD = "standard"
    const val DEEP = "deep"
    val PROVIDERS = listOf(HOME, "deepseek", "glm", "gemini", "claude")
    const val MAX_PROMPT = 20_000

    private val TITLES = mapOf(
        HOME to "Свой сервер",
        "deepseek" to "DeepSeek",
        "glm" to "GLM (Z.ai)",
        "gemini" to "Gemini",
        "claude" to "Claude",
    )

    fun isProvider(value: String?): Boolean = value != null && value in PROVIDERS

    /** Облачная модель — сторонний сервис: текст задачи уходит к нему. */
    fun isCloud(id: String): Boolean = id != HOME

    /** Запрос по правилам сервера: пустой текст или без id — запроса нет; неизвестная модель — по умолчанию. */
    fun clean(request: AiRequest?): AiRequest? {
        if (request == null || request.id.isEmpty()) return null
        val prompt = ContentRules.take(request.prompt.trim(), MAX_PROMPT).trim()
        if (prompt.isEmpty()) return null
        return request.copy(prompt = prompt, provider = request.provider?.takeIf { isProvider(it) }, mode = mode(request.mode))
    }

    /** Режим одним из двух: всё, кроме «deep», — обычный. */
    fun mode(raw: String?): String = if (raw == DEEP) DEEP else STANDARD

    /**
     * Запрос после правки. Тот же текст, та же модель и тот же режим — прежний
     * запрос (тот же id: ИИ заново не спрашивают), иначе — новый, с новым id и временем.
     */
    fun next(
        before: AiRequest?,
        prompt: String?,
        provider: String?,
        now: Instant,
        newId: () -> String = { UUID.randomUUID().toString() },
        mode: String? = STANDARD,
    ): AiRequest? {
        val text = ContentRules.take(prompt.orEmpty().trim(), MAX_PROMPT).trim()
        if (text.isEmpty()) return null
        val model = provider?.takeIf { isProvider(it) }
        val wanted = mode(mode)
        if (before != null && before.id.isNotEmpty() && before.prompt == text && before.provider == model &&
            before.mode == wanted
        ) {
            return before
        }
        return AiRequest(prompt = text, provider = model, id = newId(), at = now, mode = wanted)
    }

    /** Глубокий анализ (0.8.1) — только у своей нейросети: выбранной или по умолчанию. */
    fun deepAvailable(selected: String?, state: AiState?): Boolean = target(selected, state) == HOME

    /**
     * Режим, с которым запрос уходит: глубокий — только если его выбрали и модель своя.
     * Запрос прежний ([before] с тем же текстом и моделью), а модель по умолчанию
     * стала облачной — режим остаётся: облако его не замечает, а смена режима
     * задала бы вопрос заново при любой правке задачи.
     */
    fun modeToSave(
        deep: Boolean,
        selected: String?,
        state: AiState?,
        before: AiRequest? = null,
        prompt: String = "",
    ): String {
        if (deepAvailable(selected, state)) return if (deep) DEEP else STANDARD
        val same = before != null && before.prompt == prompt.trim() && before.provider == selected
        return if (same) mode(before?.mode) else STANDARD
    }

    /** «Спросить ещё раз»: тот же текст, модель и режим, новый id. */
    fun askAgain(request: AiRequest, now: Instant, newId: () -> String = { UUID.randomUUID().toString() }): AiRequest =
        request.copy(id = newId(), at = now)

    /**
     * Состояние запроса. Запроса нет — ничего не показываем, даже если от прежнего
     * остался ответ: сервер уберёт его при следующей синхронизации. Ответ сервера
     * относится к другому запросу — значит, новый ещё не дошёл до сервера.
     */
    fun view(request: AiRequest?, result: AiResult?): AiView? {
        if (request == null || request.prompt.isBlank()) return null
        val answer = result?.answer
        val current = result != null && result.requestId == request.id
        val provider = request.provider ?: result?.provider?.takeIf { current && isProvider(it) }
        if (result == null || !current) return AiView(AiStage.UNSENT, null, answer, answer != null, provider)
        val old = answer != null && answer.requestId != request.id
        return when (result.status) {
            "queued" -> AiView(AiStage.QUEUED, result.error, answer, old, provider)
            "running" -> AiView(AiStage.RUNNING, result.error, answer, old, provider)
            "waiting" -> AiView(AiStage.WAITING, result.error, answer, old, provider)
            "failed" -> AiView(AiStage.FAILED, result.error, answer, old, provider)
            else -> if (answer != null) {
                AiView(AiStage.DONE, null, answer, old, provider)
            } else {
                AiView(AiStage.FAILED, result.error, null, false, provider)
            }
        }
    }

    fun view(item: Item): AiView? = view(item.ai, item.aiResult)

    /** Можно ли спросить заново: ответ уже есть или запрос не удался. */
    fun canAskAgain(view: AiView): Boolean = view.stage == AiStage.DONE || view.stage == AiStage.FAILED

    /** Название модели для людей: из настроек сервера, иначе — как есть. */
    fun title(state: AiState?, id: String?): String {
        if (id.isNullOrEmpty()) return ""
        return state?.providers?.firstOrNull { it.id == id }?.title?.takeIf { it.isNotEmpty() } ?: TITLES[id] ?: id
    }

    /** Модели, которые можно выбрать в задаче: готовые — и уже выбранная, даже если её ключ убрали. */
    fun choosable(state: AiState?, selected: String?): List<String> {
        val ready = state?.providers.orEmpty().filter { it.ready }.map { it.id }.toSet()
        return PROVIDERS.filter { it in ready || it == selected }
    }

    /** Модель, к которой уйдёт запрос: выбранная или по умолчанию. */
    fun target(selected: String?, state: AiState?): String = selected ?: state?.defaultProvider ?: HOME

    /**
     * Ответ в конец описания задачи — отдельным разделом с моделью и временем,
     * чтобы потом было видно, откуда текст. Описание ограничено — лишнее отрезается.
     */
    fun appendAnswer(body: String, heading: String, answer: String, limit: Int): String {
        val head = body.trimEnd()
        val section = "### $heading\n\n${answer.trim()}"
        val text = if (head.isEmpty()) section else "$head\n\n---\n\n$section"
        return ContentRules.take(text, limit)
    }

    /** «1,4» — секунды для «Проверить»; по-русски с запятой. */
    fun seconds(ms: Long, russian: Boolean): String {
        val tenths = Math.round(ms / 100.0)
        val text = "${tenths / 10}.${tenths % 10}"
        return if (russian) text.replace('.', ',') else text
    }
}
