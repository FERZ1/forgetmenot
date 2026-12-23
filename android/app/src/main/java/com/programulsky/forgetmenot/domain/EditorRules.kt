package com.programulsky.forgetmenot.domain

import java.time.Instant

/** Вид записи в редакторе (0.10.0): у каждого — свои поля, остальное — в «Дополнительно». */
enum class EditorKind {
    TASK,
    NOTE,
    PAYMENT,
    ;

    companion object {
        /** Каким видом открыть запись: с суммой — платёж, без срока — заметка. */
        fun of(item: Item?, payment: Boolean = false, note: Boolean = false): EditorKind = when {
            item != null && item.money != null -> PAYMENT
            item != null && item.deadlineAt == null -> NOTE
            item != null -> TASK
            payment -> PAYMENT
            note -> NOTE
            else -> TASK
        }
    }
}

/** Правила редактора — те же, что в приложении для Windows (Editor.tsx). */
object EditorRules {
    private val WEEKDAYS = listOf(1, 2, 3, 4, 5)

    /**
     * Повтор «как обычно»: шаг 1, у недели — день срока или будни. Иное
     * (несколько дней недели, «раз в N») настраивают в «Дополнительно».
     */
    fun simpleRule(freq: Freq?, every: Int, days: List<Int>, deadline: Instant?): Boolean {
        if (freq == null) return true
        if (every != 1) return false
        if (freq != Freq.WEEK) return true
        return days == WEEKDAYS || (deadline != null && days == listOf(RepeatRules.weekdayOf(deadline)))
    }

    /** Напоминания нового вида по умолчанию. */
    fun defaultOffsets(kind: EditorKind): List<Int> =
        if (kind == EditorKind.PAYMENT) MoneyRules.PAYMENT_OFFSETS else Reminders.DEFAULT_OFFSETS

    /** Звонок по умолчанию: платёж — тихо, остальное — звонком. */
    fun defaultAlert(kind: EditorKind): Alert = if (kind == EditorKind.PAYMENT) Alert.QUIET else Alert.RING

    /** «Дополнительно» открыто сразу, если там уже что-то задано. */
    fun moreOpen(item: Item?, kind: EditorKind): Boolean {
        val ai = !item?.ai?.prompt.isNullOrBlank()
        if (kind == EditorKind.NOTE) return ai
        if (item == null) return false
        val ownTags = item.tags.isNotEmpty()
        val ownOffsets = item.reminders.isNotEmpty() && Reminders.clean(item.reminders) != defaultOffsets(kind)
        val ownAlert = item.alert != defaultAlert(kind)
        val rule = item.repeat
        val ownRule = rule != null && !simpleRule(rule.freq, rule.every, rule.days, item.deadlineAt)
        val paymentExtras = kind == EditorKind.PAYMENT && (item.body.isNotEmpty() || item.priority != Priority.NORMAL)
        return ai || ownTags || ownOffsets || ownAlert || ownRule || paymentExtras
    }
}
