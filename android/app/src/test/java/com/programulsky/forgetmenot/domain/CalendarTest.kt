package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** Дни календаря — те же, что у компьютера (windows/src/lib/calendar.test.ts). */
class CalendarTest {
    private val now = Instant.parse("2026-12-17T08:50:00Z") // четверг, 11:50 по Москве

    @Test
    fun weeksStartOnMonday() {
        assertEquals(LocalDate.of(2026, 12, 14), CalendarDays.mondayOf(LocalDate.of(2026, 12, 17)))
        assertEquals(LocalDate.of(2026, 12, 14), CalendarDays.mondayOf(LocalDate.of(2026, 12, 14)))
        assertEquals(LocalDate.of(2026, 12, 14), CalendarDays.mondayOf(LocalDate.of(2026, 12, 20)))
    }

    @Test
    fun monthGridIsWholeWeeks() {
        // Декабрь 2026: 1-е — вторник, 31-е — четверг.
        assertEquals(LocalDate.of(2026, 11, 30) to LocalDate.of(2027, 1, 3), CalendarDays.monthGrid(LocalDate.of(2026, 12, 17)))
        // Февраль 2027 начинается в понедельник.
        assertEquals(LocalDate.of(2027, 2, 1) to LocalDate.of(2027, 2, 28), CalendarDays.monthGrid(LocalDate.of(2027, 2, 10)))
    }

    @Test
    fun shiftKeepsDayOfMonthWherePossible() {
        assertEquals(LocalDate.of(2027, 2, 28), CalendarDays.shift(CalendarView.MONTH, LocalDate.of(2027, 1, 31), 1))
        assertEquals(LocalDate.of(2026, 12, 24), CalendarDays.shift(CalendarView.WEEK, LocalDate.of(2026, 12, 17), 1))
        assertEquals(LocalDate.of(2026, 12, 16), CalendarDays.shift(CalendarView.DAY, LocalDate.of(2026, 12, 17), -1))
    }

    @Test
    fun newEntryOnFutureDayIsAtTen() {
        assertEquals(Instant.parse("2026-12-20T07:00:00Z"), CalendarDays.defaultOnDay(LocalDate.of(2026, 12, 20), now))
        assertEquals(QuickWhen.default(now), CalendarDays.defaultOnDay(LocalDate.of(2026, 12, 17), now))
    }

    @Test
    fun movedDeadlineKeepsTimeOfDay() {
        val deadline = Instant.parse("2026-12-17T11:00:00Z") // 14:00 по Москве
        assertEquals(Instant.parse("2026-12-21T11:00:00Z"), CalendarDays.moveToDay(deadline, LocalDate.of(2026, 12, 21)))
    }

    @Test
    fun daysHoldDeadlinesAndFutureRepeats() {
        val deadline = Instant.parse("2026-12-17T06:00:00Z")
        val daily = Item(
            id = "d",
            title = "Зарядка",
            createdAt = now,
            deadlineAt = deadline,
            repeat = Repeat(Freq.DAY, 1, emptyList(), deadline),
        )
        val once = Item(id = "o", title = "Акт", createdAt = now, deadlineAt = Instant.parse("2026-12-18T15:00:00Z"))
        val done = once.copy(id = "x", status = Status.DONE)
        val note = Item(id = "n", title = "Заметка", createdAt = now)
        val days = CalendarDays.byDay(listOf(daily, once, done, note), LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20))

        assertEquals(listOf(false), days.getValue(LocalDate.of(2026, 12, 17)).map { it.future })
        assertEquals(listOf("d", "o"), days.getValue(LocalDate.of(2026, 12, 18)).map { it.item.id })
        assertEquals(listOf(true, false), days.getValue(LocalDate.of(2026, 12, 18)).map { it.future })
        assertTrue(LocalDate.of(2026, 12, 16) !in days)
        assertEquals(1, days.getValue(LocalDate.of(2026, 12, 19)).size)
        assertEquals(1, days.getValue(LocalDate.of(2026, 12, 20)).size)
        assertEquals(2, CalendarDays.monthCount(days, LocalDate.of(2026, 12, 1)))

        // Далеко вперёд разы считаются сразу с видимых дней.
        val far = CalendarDays.byDay(listOf(daily), LocalDate.of(2028, 3, 1), LocalDate.of(2028, 3, 2))
        assertEquals(2, far.values.sumOf { it.size })
    }
}
