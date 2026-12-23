package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

/** Время в тестах пишется по Москве — так же, как его видит человек. */
private fun msk(text: String): Instant = LocalDateTime.parse(text).atZone(AppTime.ZONE).toInstant()

// Понедельник, 14 декабря 2026, 11:50 по Москве — как на макете экрана «Сегодня».
private val NOW = msk("2026-12-14T11:50")

private fun task(id: String, deadline: String?, createdAt: Instant = NOW - Duration.ofDays(2), status: Status = Status.PLANNED) =
    Item(id = id, title = id, deadlineAt = deadline?.let(::msk), status = status, createdAt = createdAt)

class TodayTest {
    private val items = listOf(
        task("сертификат", "2026-12-14T21:00"),
        task("акт", "2026-12-13T18:00"),
        task("сборка", "2026-12-14T14:00"),
        task("созвон", "2026-12-14T16:30"),
        task("мониторы", "2026-12-17T12:00"),
        task("закрыто", "2026-12-14T10:00", status = Status.DONE),
        task("в корзине", "2026-12-14T15:00").copy(deletedAt = NOW),
        task("прошивка", null, createdAt = NOW - Duration.ofDays(1)),
        task("старая заметка", null, createdAt = NOW - Duration.ofDays(30)),
        task("свежая заметка", null, createdAt = NOW - Duration.ofHours(1)),
        task("средняя заметка", null, createdAt = NOW - Duration.ofDays(3)),
    )

    @Test
    fun overdueFirstThenTodayByTime() {
        val state = Lists.today(items, NOW)
        assertEquals(listOf("акт"), state.overdue.map { it.id })
        assertEquals(listOf("сборка", "созвон", "сертификат"), state.today.map { it.id })
        assertFalse(state.isEmptyDay)
    }

    @Test
    fun onlyThreeLatestNotesAndTheTotal() {
        val state = Lists.today(items, NOW)
        assertEquals(listOf("свежая заметка", "прошивка", "средняя заметка"), state.latestNotes.map { it.id })
        assertEquals(4, state.notesTotal)
    }

    @Test
    fun todaysTaskWhoseTimePassedIsOverdue() {
        val later = msk("2026-12-14T14:05")
        val state = Lists.today(items, later)
        assertEquals(listOf("акт", "сборка"), state.overdue.map { it.id })
        assertEquals(listOf("созвон", "сертификат"), state.today.map { it.id })
    }

    @Test
    fun emptyDayOffersWhatIsComing() {
        val quiet = listOf(task("мониторы", "2026-12-17T12:00"), task("созвон", "2026-12-15T10:00"))
        val state = Lists.today(quiet, NOW)
        assertTrue(state.isEmptyDay)
        assertEquals(listOf("созвон", "мониторы"), state.upcoming.map { it.id })
    }

    @Test
    fun closedAndDeletedNeverShowUp() {
        val ids = Lists.today(items, NOW).let { it.overdue + it.today + it.latestNotes }.map { it.id }
        assertFalse(ids.contains("закрыто"))
        assertFalse(ids.contains("в корзине"))
    }
}

class DaysTest {
    @Test
    fun weekGroupsByMoscowDate() {
        val items = listOf(
            task("поздно", "2026-12-14T23:30"), // 20:30 UTC — всё ещё 14-е по Москве
            task("утро", "2026-12-15T00:30"), // 21:30 UTC 14-го — но 15-е по Москве
            task("через неделю", "2026-12-21T09:00"),
            task("последний день", "2026-12-20T09:00"),
            task("вчера", "2026-12-13T09:00"),
        )
        val week = Lists.byDays(items, NOW, days = Lists.WEEK_DAYS)
        assertEquals(listOf("вчера"), week.overdue.map { it.id })
        assertEquals(
            listOf(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 20)),
            week.days.map { it.date },
        )
        assertEquals(listOf("поздно"), week.days.first().items.map { it.id })

        val all = Lists.byDays(items, NOW)
        assertEquals(LocalDate.of(2026, 12, 21), all.days.last().date)
    }

    @Test
    fun dayLabels() {
        val today = LocalDate.of(2026, 12, 14)
        assertEquals(DayLabel.TODAY, Lists.dayLabel(today, today))
        assertEquals(DayLabel.TOMORROW, Lists.dayLabel(today.plusDays(1), today))
        assertEquals(DayLabel.YESTERDAY, Lists.dayLabel(today.minusDays(1), today))
        assertEquals(DayLabel.OTHER, Lists.dayLabel(today.plusDays(3), today))
    }

    @Test
    fun plannedBecomesActiveAtMidnightOfTheDeadlineDay() {
        val tomorrow = task("завтра", "2026-12-15T10:00")
        assertEquals(Status.PLANNED, Lists.effectiveStatus(tomorrow, NOW))
        assertEquals(Status.ACTIVE, Lists.effectiveStatus(tomorrow, msk("2026-12-15T00:00")))
        assertEquals(Status.ACTIVE, Lists.effectiveStatus(task("сегодня", "2026-12-14T20:00"), NOW))
        assertEquals(Status.PLANNED, Lists.effectiveStatus(task("заметка", null), NOW))
        assertEquals(Status.DONE, Lists.effectiveStatus(task("готово", "2026-12-14T20:00", status = Status.DONE), NOW))
    }

    @Test
    fun archiveAndTrashAreSeparate() {
        val done = task("готово", "2026-12-14T09:00", status = Status.DONE).copy(completedAt = NOW)
        val cancelled = task("отменено", "2026-12-14T09:00", status = Status.CANCELLED).copy(updatedAt = NOW - Duration.ofHours(1))
        val trashed = task("удалено", null).copy(deletedAt = NOW)
        val open = task("открыто", "2026-12-15T09:00")
        val items = listOf(done, cancelled, trashed, open)
        assertEquals(listOf("готово", "отменено"), Lists.archive(items).map { it.id })
        assertEquals(listOf("удалено"), Lists.trash(items).map { it.id })
    }

    @Test
    fun serverWithoutPaymentIsNotANoteAndSwitchedOffIsNotArchived() {
        val server = ServerInfo(group = "ВПН")
        val items = listOf(
            task("заметка", null),
            task("сервер без оплаты", null).copy(server = server),
            task("отключённый сервер", "2026-12-10T10:00", status = Status.CANCELLED).copy(server = server),
            task("отменено", "2026-12-14T09:00", status = Status.CANCELLED),
        )
        assertEquals(listOf("заметка"), Lists.notes(items).map { it.id })
        assertEquals(1, Lists.today(items, NOW).notesTotal)
        assertEquals(listOf("отменено"), Lists.archive(items).map { it.id })
    }

    @Test
    fun remainingIsSplitIntoDaysHoursMinutes() {
        assertEquals(Remaining(0, 2, 10), Remaining.between(NOW, msk("2026-12-14T14:00")))
        assertEquals(Remaining(3, 0, 0), Remaining.between(NOW, NOW + Duration.ofDays(3)))
        assertEquals(Remaining(0, 0, 0), Remaining.between(NOW, NOW - Duration.ofHours(1)))
    }
}

class PostponeAndQuickWhenTest {
    @Test
    fun swipeLeftMovesToTomorrowSameTime() {
        assertEquals(msk("2026-12-15T14:00"), Postpone.byDay(msk("2026-12-14T14:00"), NOW))
    }

    @Test
    fun overdueFromYesterdayGoesToTomorrowNotToThePast() {
        assertEquals(msk("2026-12-15T18:00"), Postpone.byDay(msk("2026-12-13T18:00"), NOW))
    }

    @Test
    fun futureDeadlineMovesOneMoreDay() {
        assertEquals(msk("2026-12-18T12:00"), Postpone.byDay(msk("2026-12-17T12:00"), NOW))
    }

    @Test
    fun hoursCountFromNowWhenOverdue() {
        assertEquals(NOW + Duration.ofHours(1), Postpone.byHours(msk("2026-12-13T18:00"), NOW, 1))
        assertEquals(msk("2026-12-14T17:00"), Postpone.byHours(msk("2026-12-14T14:00"), NOW, 3))
    }

    @Test
    fun quickWhenOffersThisEveningWhileThereIsTime() {
        assertEquals(msk("2026-12-14T18:00"), QuickWhen.default(NOW))
        assertEquals(msk("2026-12-15T10:00"), QuickWhen.tomorrowMorning(NOW))
    }

    @Test
    fun lateEveningDefaultsToTomorrowMorning() {
        val evening = msk("2026-12-14T17:50")
        assertNull(QuickWhen.todayEvening(evening))
        assertEquals(msk("2026-12-15T10:00"), QuickWhen.default(evening))
        assertEquals(msk("2026-12-14T18:00"), QuickWhen.todayEvening(msk("2026-12-14T17:45")))
    }
}

/** Закреплённые (0.10.0). Те же случаи — у компьютера (windows/src/lib/domain.test.ts). */
class PinnedTest {
    private val items = listOf(
        task("заметка", null).copy(pinned = true),
        task("позже", "2026-12-20T10:00").copy(pinned = true),
        task("раньше", "2026-12-15T10:00").copy(pinned = true),
        task("обычная", "2026-12-14T14:00"),
        task("закрыто", "2026-12-14T10:00", status = Status.DONE).copy(pinned = true),
        task("в корзине", "2026-12-14T15:00").copy(deletedAt = NOW, pinned = true),
    )

    @Test
    fun pinnedAreOpenOnesByDeadlineNotesLast() {
        assertEquals(listOf("раньше", "позже", "заметка"), Lists.pinned(items).map { it.id })
    }

    @Test
    fun unpinnedKeepsEverythingElse() {
        // Закрытые и удалённые остаются на своих местах — наверху только открытые.
        assertEquals(listOf("обычная", "закрыто", "в корзине"), Lists.unpinned(items).map { it.id })
        val state = Lists.today(Lists.unpinned(items), NOW)
        assertEquals(listOf("обычная"), state.today.map { it.id })
        assertEquals(0, state.notesTotal)
    }
}
