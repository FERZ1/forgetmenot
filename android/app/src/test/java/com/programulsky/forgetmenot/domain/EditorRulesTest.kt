package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Виды записи в редакторе (0.10.0). Те же правила — у компьютера (windows/src/panel/screens/Editor.tsx). */
class EditorRulesTest {
    private val now = Instant.parse("2026-12-21T09:00:00Z")
    private val due = Instant.parse("2026-12-23T07:00:00Z")

    private fun item(deadline: Instant? = due, money: Money? = null) =
        Item(id = "a", title = "Запись", deadlineAt = deadline, createdAt = now, money = money)

    @Test
    fun kindFollowsTheRecord() {
        assertEquals(EditorKind.TASK, EditorKind.of(item()))
        assertEquals(EditorKind.NOTE, EditorKind.of(item(deadline = null)))
        // С суммой — платёж, даже без срока.
        assertEquals(EditorKind.PAYMENT, EditorKind.of(item(money = Money(59_000))))
        assertEquals(EditorKind.PAYMENT, EditorKind.of(item(deadline = null, money = Money(59_000))))
        // У существующей записи вид — по ней, а не по разделу, откуда открыли.
        assertEquals(EditorKind.TASK, EditorKind.of(item(), payment = true, note = true))
    }

    @Test
    fun newRecordKindComesFromTheSection() {
        assertEquals(EditorKind.TASK, EditorKind.of(null))
        assertEquals(EditorKind.PAYMENT, EditorKind.of(null, payment = true))
        assertEquals(EditorKind.NOTE, EditorKind.of(null, note = true))
    }

    @Test
    fun simpleRuleIsStepOneOnTheDeadlineDay() {
        val weekday = RepeatRules.weekdayOf(due)
        assertTrue(EditorRules.simpleRule(null, 1, emptyList(), due))
        assertTrue(EditorRules.simpleRule(Freq.DAY, 1, emptyList(), due))
        assertTrue(EditorRules.simpleRule(Freq.MONTH, 1, emptyList(), due))
        assertTrue(EditorRules.simpleRule(Freq.WEEK, 1, listOf(1, 2, 3, 4, 5), due))
        assertTrue(EditorRules.simpleRule(Freq.WEEK, 1, listOf(weekday), due))
        // «Раз в две недели» и несколько дней — в «Дополнительно».
        assertFalse(EditorRules.simpleRule(Freq.WEEK, 2, listOf(weekday), due))
        assertFalse(EditorRules.simpleRule(Freq.WEEK, 1, listOf(weekday % 7 + 1), due))
        assertFalse(EditorRules.simpleRule(Freq.WEEK, 1, listOf(1, 3), due))
        assertFalse(EditorRules.simpleRule(Freq.DAY, 3, emptyList(), due))
    }

    @Test
    fun moreIsOpenWhenSomethingThereIsSet() {
        assertFalse(EditorRules.moreOpen(null, EditorKind.TASK))
        assertFalse(EditorRules.moreOpen(item(), EditorKind.TASK))
        assertFalse(EditorRules.moreOpen(item().copy(reminders = Reminders.DEFAULT_OFFSETS), EditorKind.TASK))
        assertTrue(EditorRules.moreOpen(item().copy(reminders = listOf(24 * 60)), EditorKind.TASK))
        assertTrue(EditorRules.moreOpen(item().copy(tags = listOf("дом")), EditorKind.TASK))
        assertTrue(EditorRules.moreOpen(item().copy(alert = Alert.QUIET), EditorKind.TASK))
        assertTrue(EditorRules.moreOpen(item().copy(ai = AiRequest("Составь план", null, "r1", now)), EditorKind.TASK))
        assertTrue(
            EditorRules.moreOpen(item().copy(repeat = Repeat(Freq.WEEK, 2, listOf(RepeatRules.weekdayOf(due)), due)), EditorKind.TASK),
        )
        assertFalse(EditorRules.moreOpen(item().copy(repeat = Repeat(Freq.MONTH, 1, emptyList(), due)), EditorKind.TASK))
    }

    @Test
    fun paymentDefaultsAreQuietAndBotLike() {
        val payment = item(money = Money(59_000)).copy(alert = Alert.QUIET, reminders = MoneyRules.PAYMENT_OFFSETS)
        assertFalse(EditorRules.moreOpen(payment, EditorKind.PAYMENT))
        // Звонком — уже своё; описание и важность у платежа — тоже в «Дополнительно».
        assertTrue(EditorRules.moreOpen(payment.copy(alert = Alert.RING), EditorKind.PAYMENT))
        assertTrue(EditorRules.moreOpen(payment.copy(body = "Счёт в почте"), EditorKind.PAYMENT))
        assertTrue(EditorRules.moreOpen(payment.copy(priority = Priority.HIGH), EditorKind.PAYMENT))
        assertEquals(MoneyRules.PAYMENT_OFFSETS, EditorRules.defaultOffsets(EditorKind.PAYMENT))
        assertEquals(Reminders.DEFAULT_OFFSETS, EditorRules.defaultOffsets(EditorKind.TASK))
        assertEquals(Alert.QUIET, EditorRules.defaultAlert(EditorKind.PAYMENT))
        assertEquals(Alert.RING, EditorRules.defaultAlert(EditorKind.NOTE))
    }

    @Test
    fun noteOpensMoreOnlyForAi() {
        val note = item(deadline = null).copy(tags = listOf("идеи"), body = "Текст")
        // Теги у заметки — в основной части формы.
        assertFalse(EditorRules.moreOpen(note, EditorKind.NOTE))
        assertTrue(EditorRules.moreOpen(note.copy(ai = AiRequest("Перескажи", null, "r1", now)), EditorKind.NOTE))
        assertFalse(EditorRules.moreOpen(note.copy(ai = AiRequest("   ", null, "r1", now)), EditorKind.NOTE))
    }
}
