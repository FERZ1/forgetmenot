package com.programulsky.forgetmenot.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Тихие часы: окно может переходить через полночь (23:00–08:00 — обычный случай). */
data class QuietHours(
    val enabled: Boolean,
    val from: LocalTime,
    val to: LocalTime,
) {
    fun contains(moment: LocalTime): Boolean {
        if (!enabled || from == to) return false
        return if (from < to) {
            moment >= from && moment < to
        } else {
            moment >= from || moment < to
        }
    }

    companion object {
        /** Те же значения, что по умолчанию у пользователя на сервере. */
        val DEFAULT = QuietHours(enabled = true, from = LocalTime.of(23, 0), to = LocalTime.of(8, 0))
    }
}

enum class FireKind {
    /** Предупреждение заранее: за 60, за 15 минут и т. п. */
    REMINDER,

    /** Наступил срок. */
    DEADLINE,

    /** Повтор после «отложить 10/30/60 минут». */
    SNOOZE,
}

/** Одно срабатывание: когда, за сколько минут до срока, какого рода и со звуком ли. */
data class Fire(
    val at: Instant,
    val offsetMin: Int,
    val kind: FireKind,
    val silent: Boolean,
)

/**
 * Расписание напоминаний — повтор server/fmn/reminders.py.
 *
 * Правила из спецификации: эскалация по умолчанию за 60, 15 и 0 минут;
 * набор смещений свой у каждой задачи; после срока напоминания прекращаются;
 * в тихие часы напоминание приходит без звука, кроме критичного приоритета.
 */
object Reminders {
    val DEFAULT_OFFSETS: List<Int> = listOf(60, 15, 0)
    val SNOOZE_CHOICES: List<Int> = listOf(10, 30, 60)

    /** Варианты в редакторе: день, 3 часа, час, 30 минут, 15 минут, 5 минут, в срок. */
    val EDITOR_CHOICES: List<Int> = listOf(24 * 60, 3 * 60, 60, 30, 15, 5, 0)

    const val MAX_OFFSET = 60 * 24 * 30
    const val MAX_COUNT = 10

    /** Те же правила, что у сервера: 0..30 дней, без повторов, от большего к меньшему, не больше десяти. */
    fun clean(offsets: Collection<Int>): List<Int> =
        offsets.filter { it in 0..MAX_OFFSET }.distinct().sortedDescending().take(MAX_COUNT)

    fun isSilent(at: Instant, priority: Priority, quiet: QuietHours, zone: ZoneId = AppTime.ZONE): Boolean =
        priority != Priority.CRITICAL && quiet.contains(at.atZone(zone).toLocalTime())

    /**
     * Будущие срабатывания одной задачи. Точки в прошлом отбрасываются:
     * телефон, включённый вечером, не должен отзвонить за все пропущенные разом.
     */
    fun schedule(
        deadlineAt: Instant?,
        offsets: List<Int>,
        now: Instant,
        priority: Priority,
        quiet: QuietHours,
        zone: ZoneId = AppTime.ZONE,
    ): List<Fire> {
        if (deadlineAt == null) return emptyList()
        return clean(offsets).mapNotNull { offset ->
            val at = deadlineAt.minus(Duration.ofMinutes(offset.toLong()))
            if (!at.isAfter(now)) {
                null
            } else {
                Fire(
                    at = at,
                    offsetMin = offset,
                    kind = if (offset == 0) FireKind.DEADLINE else FireKind.REMINDER,
                    silent = isSilent(at, priority, quiet, zone),
                )
            }
        }.sortedBy { it.at }
    }

    /**
     * Ближайшее срабатывание задачи строго после [after]: точки эскалации
     * и повтор после «отложить». Закрытая, удалённая задача и заметка не звонят.
     *
     * Повтор звонит со звуком и в тихие часы: его только что попросил человек,
     * который в этот момент держит телефон в руках.
     */
    fun next(item: Item, after: Instant, quiet: QuietHours, zone: ZoneId = AppTime.ZONE): Fire? =
        upcoming(item, after, quiet, zone).firstOrNull()

    /**
     * Все будущие срабатывания задачи по порядку. Полный список нужен копии
     * расписания, по которой телефон звонит до первой разблокировки после
     * перезагрузки: тогда база ещё закрыта, и следующую точку взять неоткуда.
     */
    fun upcoming(item: Item, after: Instant, quiet: QuietHours, zone: ZoneId = AppTime.ZONE): List<Fire> {
        if (!item.isOpen) return emptyList()
        val fires = schedule(item.deadlineAt, item.reminders, after, item.priority, quiet, zone).toMutableList()
        val snooze = item.snoozeAt
        if (snooze != null && snooze.isAfter(after)) {
            fires += Fire(at = snooze, offsetMin = 0, kind = FireKind.SNOOZE, silent = false)
        }
        // «Напоминать уведомлением» (этап 6): уведомление без звонка.
        if (item.alert == Alert.QUIET) return fires.map { it.copy(silent = true) }.sortedBy { it.at }
        return fires.sortedBy { it.at }
    }

    fun snoozeUntil(now: Instant, minutes: Int): Instant {
        require(minutes in SNOOZE_CHOICES) { "отложить можно на $SNOOZE_CHOICES минут, а не на $minutes" }
        return now.plus(Duration.ofMinutes(minutes.toLong()))
    }

    /** Попадает ли хоть одно будущее срабатывание в тихие часы — подсказка в редакторе. */
    fun anySilent(
        deadlineAt: Instant?,
        offsets: List<Int>,
        now: Instant,
        priority: Priority,
        quiet: QuietHours,
        zone: ZoneId = AppTime.ZONE,
    ): Boolean = schedule(deadlineAt, offsets, now, priority, quiet, zone).any { it.silent }
}
