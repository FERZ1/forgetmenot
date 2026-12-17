package com.programulsky.forgetmenot.domain

import java.time.Duration
import java.time.Instant

/** От спокойного к просроченному. Порядок важен: по нему выбирается максимум. */
enum class Urgency { NONE, CALM, SOON, PRESSING, BURNING, OVERDUE }

/**
 * Цвет срочности — повтор server/fmn/urgency.py.
 *
 * Основная шкала — доля пройденного пути от создания до срока. У чистого
 * процента есть дыра: задача, созданная за двадцать минут до срока, стоит на
 * нуле процентов и была бы спокойной. Поэтому итог — наиболее срочный из двух
 * расчётов: процентного и по абсолютному остатку.
 */
object UrgencyScale {
    private val PERCENT_STEPS = listOf(
        0.50 to Urgency.CALM,
        0.75 to Urgency.SOON,
        0.90 to Urgency.PRESSING,
    )

    private val ABSOLUTE_STEPS = listOf(
        Duration.ofHours(1) to Urgency.BURNING,
        Duration.ofHours(4) to Urgency.PRESSING,
        Duration.ofHours(24) to Urgency.SOON,
    )

    fun byPercent(createdAt: Instant, deadlineAt: Instant, now: Instant): Urgency {
        val span = Duration.between(createdAt, deadlineAt).toMillis()
        // Задачу завели уже после срока или ровно в него — считать нечего.
        if (span <= 0) return Urgency.BURNING
        val done = Duration.between(createdAt, now).toMillis().toDouble() / span
        for ((threshold, level) in PERCENT_STEPS) {
            if (done < threshold) return level
        }
        return Urgency.BURNING
    }

    fun byRemaining(deadlineAt: Instant, now: Instant): Urgency {
        val left = Duration.between(now, deadlineAt)
        for ((threshold, level) in ABSOLUTE_STEPS) {
            if (left <= threshold) return level
        }
        return Urgency.CALM
    }

    fun of(createdAt: Instant, deadlineAt: Instant?, now: Instant): Urgency {
        if (deadlineAt == null) return Urgency.NONE
        if (!now.isBefore(deadlineAt)) return Urgency.OVERDUE
        val percent = byPercent(createdAt, deadlineAt, now)
        val absolute = byRemaining(deadlineAt, now)
        return if (percent.ordinal >= absolute.ordinal) percent else absolute
    }

    fun of(item: Item, now: Instant): Urgency =
        if (item.isOpen) of(item.createdAt, item.deadlineAt, now) else Urgency.NONE

    /** Доля пройденного времени 0..1 — полоса под сроком в карточке. */
    fun progress(createdAt: Instant, deadlineAt: Instant, now: Instant): Double {
        val span = Duration.between(createdAt, deadlineAt).toMillis()
        if (span <= 0) return 1.0
        val done = Duration.between(createdAt, now).toMillis().toDouble() / span
        return done.coerceIn(0.0, 1.0)
    }
}
