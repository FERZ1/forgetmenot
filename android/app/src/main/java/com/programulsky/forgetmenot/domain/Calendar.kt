package com.programulsky.forgetmenot.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/** Вид календаря (этап 5): день, неделя, месяц. */
enum class CalendarView { DAY, WEEK, MONTH }

/**
 * Запись в календаре: срок открытой задачи или будущий раз повторяющейся
 * ([future]): он не срок, а то, чем срок станет, когда до него дойдёт очередь.
 */
data class CalendarEntry(val item: Item, val at: Instant, val future: Boolean)

/**
 * Дни календаря — та же логика, что у компьютера (windows/src/lib/calendar.ts):
 * недели с понедельника, месяц — целыми неделями, даты — по Москве.
 */
object CalendarDays {
    fun mondayOf(day: LocalDate): LocalDate = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Неделя дня — с понедельника по воскресенье. */
    fun weekOf(day: LocalDate): Pair<LocalDate, LocalDate> {
        val monday = mondayOf(day)
        return monday to monday.plusDays(6)
    }

    /** Сетка месяца: от понедельника первой недели до воскресенья последней. */
    fun monthGrid(day: LocalDate): Pair<LocalDate, LocalDate> {
        val month = YearMonth.from(day)
        return mondayOf(month.atDay(1)) to mondayOf(month.atEndOfMonth()).plusDays(6)
    }

    /** Соседний месяц, неделя или день. 31-е в коротком месяце — последний день. */
    fun shift(view: CalendarView, day: LocalDate, delta: Long): LocalDate = when (view) {
        CalendarView.MONTH -> day.plusMonths(delta)
        CalendarView.WEEK -> day.plusWeeks(delta)
        CalendarView.DAY -> day.plusDays(delta)
    }

    /** Новая запись на выбранный день: позже сегодняшнего — на 10:00, иначе — как обычно. */
    fun defaultOnDay(day: LocalDate, now: Instant): Instant {
        val today = now.atZone(AppTime.ZONE).toLocalDate()
        return if (day.isAfter(today)) {
            ZonedDateTime.of(day, QuickWhen.TOMORROW_TIME, AppTime.ZONE).toInstant()
        } else {
            QuickWhen.default(now)
        }
    }

    /** Срок, перенесённый на другой день, — в то же время суток. */
    fun moveToDay(deadline: Instant, day: LocalDate): Instant {
        val clock = deadline.atZone(AppTime.ZONE).toLocalTime()
        return ZonedDateTime.of(day, clock, AppTime.ZONE).toInstant()
    }

    private fun startOf(day: LocalDate): Instant = ZonedDateTime.of(day, LocalTime.MIDNIGHT, AppTime.ZONE).toInstant()

    /**
     * Записи по дням с [from] по [to] включительно: сроки открытых задач и
     * будущие разы повторяющихся, в каждом дне — по времени, затем по заголовку.
     */
    fun byDay(items: List<Item>, from: LocalDate, to: LocalDate): Map<LocalDate, List<CalendarEntry>> {
        val start = startOf(from)
        val end = startOf(to.plusDays(1)).minusMillis(1)
        val out = HashMap<LocalDate, MutableList<CalendarEntry>>()
        fun add(entry: CalendarEntry) {
            val day = entry.at.atZone(AppTime.ZONE).toLocalDate()
            if (day.isBefore(from) || day.isAfter(to)) return
            out.getOrPut(day) { ArrayList() }.add(entry)
        }
        for (item in items) {
            if (!item.isOpen) continue
            val deadline = item.deadlineAt ?: continue
            add(CalendarEntry(item, deadline, future = false))
            val rule = item.repeat ?: continue
            // Разы после срока; если видимые дни дальше — сразу с них, а не перебором от срока.
            val after = maxOf(deadline, start.minusMillis(1))
            for (at in RepeatRules.occurrences(rule, after, end)) add(CalendarEntry(item, at, future = true))
        }
        val order = compareBy<CalendarEntry>({ it.at }, { it.item.title })
        return out.mapValues { (_, list) -> list.sortedWith(order) }
    }

    /** Сколько сроков (не будущих разов) в месяце дня [day] — для подписи над сеткой. */
    fun monthCount(byDay: Map<LocalDate, List<CalendarEntry>>, day: LocalDate): Int {
        val month = YearMonth.from(day)
        return byDay.entries.filter { YearMonth.from(it.key) == month }.sumOf { (_, list) -> list.count { !it.future } }
    }
}
