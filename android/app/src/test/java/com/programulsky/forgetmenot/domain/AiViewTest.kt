package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Правила запроса к ИИ (этап 7). Те же случаи — у компьютера (windows/src/lib/ai.test.ts). */
class AiViewTest {
    private val now = Instant.parse("2026-12-21T09:00:00Z")

    private fun request(id: String, prompt: String = "Составь план", provider: String? = null) = AiRequest(prompt, provider, id, now)

    private fun answer(requestId: String) =
        AiAnswer(requestId, "Составь план", "План: …", "home", "qwen4-notes", "stop", now.plusSeconds(40), 100, 50)

    private fun result(requestId: String, status: String, error: String? = null, provider: String? = "home", answer: AiAnswer? = null) =
        AiResult(requestId, status, error, provider, now.plusSeconds(41), answer)

    private val state = AiState(
        enabled = true,
        defaultProvider = "home",
        perHour = 30,
        providers = listOf(
            AiProvider("home", "openai", "Qwen дома", "https://ai.example.com/v1", "qwen4-notes", keySet = true, ready = true, custom = true),
            AiProvider("deepseek", "openai", "DeepSeek", "https://api.deepseek.com", "deepseek-v4-pro", keySet = false, ready = false, custom = false),
            AiProvider("claude", "anthropic", "Claude", "https://api.anthropic.com", "claude-opus-5-5", keySet = true, ready = true, custom = false),
        ),
    )

    @Test
    fun noRequestNothingToShowEvenWithAnOldAnswer() {
        assertNull(AiRules.view(null, null))
        assertNull(AiRules.view(null, result("r1", "done", answer = answer("r1"))))
        assertNull(AiRules.view(request("r1", "   "), null))
    }

    @Test
    fun serverHasNotSeenTheRequestYet() {
        assertEquals(AiView(AiStage.UNSENT, null, null, false, null), AiRules.view(request("r1"), null))
        val view = AiRules.view(request("r2"), result("r1", "done", answer = answer("r1")))!!
        assertEquals(AiStage.UNSENT, view.stage)
        assertTrue(view.old)
        assertEquals("r1", view.answer?.requestId)
    }

    @Test
    fun queueWorkAndWaitingWithTheServersExplanation() {
        assertEquals(AiStage.QUEUED, AiRules.view(request("r1"), result("r1", "queued"))!!.stage)
        assertEquals(AiStage.RUNNING, AiRules.view(request("r1"), result("r1", "running"))!!.stage)
        val waiting = AiRules.view(request("r1"), result("r1", "waiting", error = "Свой сервер недоступен"))!!
        assertEquals(AiStage.WAITING, waiting.stage)
        assertEquals("Свой сервер недоступен", waiting.error)
        assertEquals("home", waiting.provider)
    }

    @Test
    fun doneAndFailedWithThePreviousAnswer() {
        val done = AiRules.view(request("r1"), result("r1", "done", answer = answer("r1")))!!
        assertEquals(AiStage.DONE, done.stage)
        assertFalse(done.old)
        assertTrue(AiRules.canAskAgain(done))
        val failed = AiRules.view(request("r2"), result("r2", "failed", error = "Ключ не подходит", answer = answer("r1")))!!
        assertEquals(AiStage.FAILED, failed.stage)
        assertEquals("Ключ не подходит", failed.error)
        assertTrue(failed.old)
        assertTrue(AiRules.canAskAgain(failed))
        // «Готово» без ответа — неудача, а не пустой ответ.
        assertEquals(AiStage.FAILED, AiRules.view(request("r1"), result("r1", "done"))!!.stage)
    }

    @Test
    fun modelIsTheChosenOneOrTheOneTheServerNamed() {
        assertEquals("claude", AiRules.view(request("r1", "x", "claude"), null)!!.provider)
        assertEquals("deepseek", AiRules.view(request("r1"), result("r1", "queued", provider = "deepseek"))!!.provider)
        assertNull(AiRules.view(request("r1"), result("r1", "queued", provider = "что-то"))!!.provider)
    }

    @Test
    fun noAskingAgainWhileWaitingOrWorking() {
        for (status in listOf("queued", "running", "waiting")) {
            assertFalse(status, AiRules.canAskAgain(AiRules.view(request("r1"), result("r1", status))!!))
        }
    }

    @Test
    fun sameTextAndModelKeepTheRequest() {
        var n = 0
        val ids = { "id${++n}" }
        val first = AiRules.next(null, "  Составь план  ", null, now, ids)!!
        assertEquals(AiRequest("Составь план", null, "id1", now), first)
        // Правка задачи без правки запроса — тот же запрос: ИИ заново не спрашивают.
        assertSame(first, AiRules.next(first, "Составь план", null, now.plusSeconds(60), ids))
        // Другой текст или модель — новый запрос.
        assertEquals("id2", AiRules.next(first, "Составь план на неделю", null, now, ids)!!.id)
        assertEquals("id3", AiRules.next(first, "Составь план", "claude", now, ids)!!.id)
        // Пусто — запроса нет; неизвестная модель — по умолчанию.
        assertNull(AiRules.next(first, "   ", null, now, ids))
        assertNull(AiRules.next(null, "x", "gpt", now, ids)!!.provider)
        // «Спросить ещё раз» — тот же текст, новый id.
        val again = AiRules.askAgain(first, now.plusSeconds(5), ids)
        assertEquals(first.prompt, again.prompt)
        assertNotEquals(first.id, again.id)
    }

    @Test
    fun deepAnalysisIsAPartOfTheRequest() {
        var n = 0
        val ids = { "id${++n}" }
        val first = AiRules.next(null, "Разбери план", null, now, ids)!!
        assertEquals(AiRules.STANDARD, first.mode)
        // Режим сменили — новый запрос; тот же режим — прежний.
        val deep = AiRules.next(first, "Разбери план", null, now, ids, mode = AiRules.DEEP)!!
        assertEquals("id2", deep.id)
        assertEquals(AiRules.DEEP, deep.mode)
        assertSame(deep, AiRules.next(deep, "Разбери план", null, now, ids, mode = AiRules.DEEP))
        // Неизвестный режим — обычный.
        assertEquals(AiRules.STANDARD, AiRules.next(null, "x", null, now, ids, mode = null)!!.mode)
        assertEquals(AiRules.STANDARD, AiRules.next(null, "x", null, now, ids, mode = "turbo")!!.mode)
        assertEquals(AiRules.STANDARD, AiRules.clean(AiRequest("x", null, "r", now, mode = "turbo"))!!.mode)
        // «Спросить ещё раз» режим сохраняет.
        assertEquals(AiRules.DEEP, AiRules.askAgain(deep, now, ids).mode)
    }

    @Test
    fun deepCheckboxOnlyForTheHomeModel() {
        val claudeByDefault = state.copy(defaultProvider = "claude")
        assertTrue(AiRules.deepAvailable("home", claudeByDefault))
        assertTrue(AiRules.deepAvailable(null, state))
        assertFalse(AiRules.deepAvailable(null, claudeByDefault))
        assertFalse(AiRules.deepAvailable("claude", state))
        assertEquals(AiRules.DEEP, AiRules.modeToSave(true, "home", state))
        assertEquals(AiRules.STANDARD, AiRules.modeToSave(true, "claude", state))
        assertEquals(AiRules.STANDARD, AiRules.modeToSave(false, "home", state))
        // Модель по умолчанию стала облачной: прежний запрос не меняется (правка
        // названия не задаёт вопрос заново), а новый уходит облаку обычным.
        val before = AiRequest("Разбери план", null, "r1", now, mode = AiRules.DEEP)
        assertEquals(AiRules.DEEP, AiRules.modeToSave(true, null, claudeByDefault, before, " Разбери план "))
        assertEquals(AiRules.STANDARD, AiRules.modeToSave(true, null, claudeByDefault, before, "Другой вопрос"))
        assertEquals(AiRules.STANDARD, AiRules.modeToSave(false, null, state, before, "Разбери план"))
    }

    @Test
    fun requestIsCleanedLikeOnTheServer() {
        assertNull(AiRules.clean(AiRequest("x", null, "", now)))
        assertNull(AiRules.clean(AiRequest("  ", null, "r", now)))
        assertEquals(AiRequest("x", null, "r", now), AiRules.clean(AiRequest(" x ", "gpt", "r", now)))
        assertEquals(AiRules.MAX_PROMPT, AiRules.clean(AiRequest("я".repeat(AiRules.MAX_PROMPT + 10), null, "r", now))!!.prompt.length)
    }

    @Test
    fun modelsToChooseFrom() {
        assertEquals(listOf("home", "claude"), AiRules.choosable(state, null))
        assertEquals(listOf("home", "deepseek", "claude"), AiRules.choosable(state, "deepseek"))
        assertEquals(emptyList<String>(), AiRules.choosable(null, null))
        assertEquals("Qwen дома", AiRules.title(state, "home"))
        assertEquals("GLM (Z.ai)", AiRules.title(null, "glm"))
        assertEquals("", AiRules.title(state, null))
        assertEquals("home", AiRules.target(null, state))
        assertEquals("claude", AiRules.target("claude", state))
        assertEquals("gemini", AiRules.target(null, state.copy(defaultProvider = "gemini")))
        assertEquals("home", AiRules.target(null, null))
        assertTrue(AiRules.isCloud("claude"))
        assertFalse(AiRules.isCloud("home"))
    }

    @Test
    fun answerGoesToTheEndOfTheDescription() {
        assertEquals("Купить БП\n\n---\n\n### Ответ ИИ\n\nПлан", AiRules.appendAnswer("Купить БП\n\n", "Ответ ИИ", "  План  ", 1000))
        assertEquals("### Ответ ИИ\n\nПлан", AiRules.appendAnswer("", "Ответ ИИ", "План", 1000))
        assertEquals(20, AiRules.appendAnswer("a", "h", "x".repeat(50), 20).length)
    }

    @Test
    fun checkSeconds() {
        assertEquals("1,4", AiRules.seconds(1400, true))
        assertEquals("1.4", AiRules.seconds(1449, false))
        assertEquals("0,3", AiRules.seconds(250, true))
    }
}
