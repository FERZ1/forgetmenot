package com.programulsky.forgetmenot.domain

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Повторы по расписанию (этап 5) — тот же алгоритм, что на сервере
 * (server/fmn/recurrence.py) и на компьютере (windows/core/src/repeat.rs).
 * Все три сверяются по общим примерам tools/recurrence/vectors.json.
 *
 * Повторяющаяся задача — одна запись. Её срок — ближайший раз. «Готово»
 * переносит срок на следующий раз, а невыполненный раз сменяется следующим
 * сам, незадолго до первого напоминания следующего. В историю ложится
 * «сделано» или «пропущено», чек-лист начинается заново.
 *
 * От якоря ([Repeat.anchor]) берутся время суток, число месяца, месяц года и
 * чётность недель при шаге больше одного. Перенос одного раза (перетащили в
 * календаре, отложили на день) якорь не трогает. Даты — по Москве; 31-е в
 * коротком месяце — последний день, 29 февраля в невисокосный год — 28-е.
 */
enum class Freq(val wire: String) {
    DAY("day"),
    WEEK("week"),
    MONTH("month"),
    YEAR("year");

    companion object {
        fun fromWire(value: String): Freq? = entries.firstOrNull { it.wire == value }
    }
}

/** Правило повтора. [days] — дни недели для [Freq.WEEK]: 1 — понедельник … 7 — воскресенье. */
data class Repeat(
    val freq: Freq,
    val every: Int = 1,
    val days: List<Int> = emptyList(),
    val anchor: Instant,
)

/** Один раз повторяющейся задачи: [at] — его срок, [whenMarked] — когда отметили. */
data class HistoryEntry(
    val at: Instant,
    val done: Boolean,
    val whenMarked: Instant,
)

object RepeatRules {
    const val MAX_EVERY = 99
    const val MAX_HISTORY = 30

    /** Пропущенный раз сменяется следующим за столько до первого напоминания следующего. */
    val ADVANCE_MARGIN: Duration = Duration.ofMinutes(5)

    /** Правило в одном виде с сервером: шаг 1–99, дни недели по порядку, у недели без дней — день якоря. */
    fun clean(rule: Repeat): Repeat {
        val every = rule.every.coerceIn(1, MAX_EVERY)
        var days = if (rule.freq == Freq.WEEK) rule.days.filter { it in 1..7 }.distinct().sorted() else emptyList()
        if (rule.freq == Freq.WEEK && days.isEmpty()) days = listOf(localDate(rule.anchor).dayOfWeek.value)
        return Repeat(rule.freq, every, days, rule.anchor)
    }

    private fun localDate(moment: Instant): LocalDate = moment.atZone(AppTime.ZONE).toLocalDate()

    private fun at(day: LocalDate, clock: LocalTime): Instant = ZonedDateTime.of(day, clock, AppTime.ZONE).toInstant()

    private fun monday(day: LocalDate): LocalDate = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Число месяца, срезанное до последнего дня: 31 апреля — это 30-е. */
    private fun clamped(year: Int, month: Int, day: Int): LocalDate {
        val ym = YearMonth.of(year, month)
        return ym.atDay(minOf(day, ym.lengthOfMonth()))
    }

    /** Дни-кандидаты i-го шага от недели, месяца или года, где лежит день `afterDay`. */
    private fun candidates(rule: Repeat, start: LocalDate, afterDay: LocalDate, i: Long): List<LocalDate> {
        val every = rule.every.toLong()
        return when (rule.freq) {
            Freq.DAY -> {
                val k = maxOf(0L, Math.floorDiv(ChronoUnit.DAYS.between(start, afterDay), every))
                listOf(start.plusDays((k + i) * every))
            }
            Freq.WEEK -> {
                val first = monday(start)
                var w = maxOf(0L, ChronoUnit.DAYS.between(first, monday(afterDay)) / 7)
                w -= w % every
                val week = first.plusWeeks(w + i * every)
                rule.days.map { week.plusDays(it - 1L) }.filter { !it.isBefore(start) }
            }
            Freq.MONTH -> {
                val months = maxOf(0L, ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(afterDay)))
                val target = YearMonth.from(start).plusMonths(months - months % every + i * every)
                listOf(clamped(target.year, target.monthValue, start.dayOfMonth))
            }
            Freq.YEAR -> {
                val years = maxOf(0L, (afterDay.year - start.year).toLong())
                val year = start.year + years - years % every + i * every
                listOf(clamped(year.toInt(), start.monthValue, start.dayOfMonth))
            }
        }
    }

    /** Первый раз по расписанию строго позже [after]. */
    fun nextAfter(rule: Repeat, after: Instant): Instant {
        val clean = clean(rule)
        val start = clean.anchor.atZone(AppTime.ZONE)
        val day = start.toLocalDate()
        val clock = start.toLocalTime()
        val afterDay = localDate(after)
        // По расчёту хватает двух шагов; запас — на всякий случай, без бесконечного цикла.
        for (i in 0L until 1000L) {
            for (candidate in candidates(clean, day, afterDay, i)) {
                val moment = at(candidate, clock)
                if (moment.isAfter(after)) return moment
            }
        }
        return after.plus(Duration.ofDays(1))
    }

    /** Разы строго после [after] и не позже [until] — для календаря. */
    fun occurrences(rule: Repeat, after: Instant, until: Instant, limit: Int = 400): List<Instant> {
        val out = ArrayList<Instant>()
        var moment = after
        while (out.size < limit) {
            moment = nextAfter(rule, moment)
            if (moment.isAfter(until)) break
            out.add(moment)
        }
        return out
    }

    /** Самое раннее напоминание — за сколько до срока. */
    fun lead(reminders: List<Int>): Duration = Duration.ofMinutes(maxOf(0, reminders.maxOrNull() ?: 0).toLong())

    /** Когда невыполненный раз сменяется следующим: перед первым напоминанием следующего, но не раньше срока. */
    fun advanceAt(rule: Repeat, deadline: Instant, reminders: List<Int>): Instant {
        val candidate = nextAfter(rule, deadline).minus(lead(reminders)).minus(ADVANCE_MARGIN)
        return if (candidate.isAfter(deadline)) candidate else deadline
    }

    /** Новый срок, если текущий раз пора считать пропущенным; молчавшее долго устройство встаёт на открытый раз. */
    fun catchUp(rule: Repeat, deadline: Instant, reminders: List<Int>, now: Instant): Instant? {
        if (now.isBefore(advanceAt(rule, deadline, reminders))) return null
        var moment = nextAfter(rule, deadline)
        repeat(100_000) {
            if (now.isBefore(advanceAt(rule, moment, reminders))) return moment
            moment = nextAfter(rule, moment)
        }
        return moment
    }

    /** Новый срок после «Готово»: следующий раз после срока и после «сейчас». */
    fun afterDone(rule: Repeat, deadline: Instant, now: Instant): Instant =
        nextAfter(rule, if (now.isAfter(deadline)) now else deadline)

    /** История по времени разов: один раз — одна запись (сделано сильнее пропуска), не больше 30 последних. */
    fun cleanHistory(entries: List<HistoryEntry>): List<HistoryEntry> {
        val byAt = sortedMapOf<Instant, HistoryEntry>()
        for (entry in entries) {
            val known = byAt[entry.at]
            byAt[entry.at] = if (known == null) entry else stronger(known, entry)
        }
        return byAt.values.toList().takeLast(MAX_HISTORY)
    }

    private fun stronger(a: HistoryEntry, b: HistoryEntry): HistoryEntry = when {
        a.done != b.done -> if (a.done) a else b
        !a.whenMarked.isAfter(b.whenMarked) -> a
        else -> b
    }

    /** Свою историю и серверную — в одну (переход со старой версии). */
    fun unionHistory(a: List<HistoryEntry>, b: List<HistoryEntry>): List<HistoryEntry> = cleanHistory(a + b)

    /** День недели срока: 1 — понедельник … 7 — воскресенье. */
    fun weekdayOf(moment: Instant): Int = localDate(moment).dayOfWeek.value
}
