package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalTime

/**
 * Те же случаи, что в server/tests/test_logic.py: срочность и расписание
 * обязаны совпадать на сервере и на телефоне, иначе цвет и звонок разъедутся.
 */
private val NOW: Instant = Instant.parse("2026-09-08T12:00:00Z")

private fun minutes(n: Long): Duration = Duration.ofMinutes(n)
private fun hours(n: Long): Duration = Duration.ofHours(n)
private fun days(n: Long): Duration = Duration.ofDays(n)

class UrgencyTest {
    private fun u(created: Instant, deadline: Instant?, now: Instant) = UrgencyScale.of(created, deadline, now)

    @Test
    fun noteWithoutDeadlineHasNoUrgency() {
        assertEquals(Urgency.NONE, u(NOW - days(1), null, NOW))
    }

    @Test
    fun pastDeadlineIsOverdue() {
        assertEquals(Urgency.OVERDUE, u(NOW - days(3), NOW - minutes(1), NOW))
    }

    @Test
    fun exactlyAtDeadlineIsOverdue() {
        assertEquals(Urgency.OVERDUE, u(NOW - days(3), NOW, NOW))
    }

    @Test
    fun longTaskStartsCalm() {
        assertEquals(Urgency.CALM, u(NOW, NOW + days(21), NOW + days(1)))
    }

    @Test
    fun longTaskWarmsUpAcrossTheScale() {
        val deadline = NOW + days(20)
        fun at(percent: Long) = NOW + Duration.ofMinutes(20L * 24 * 60 * percent / 100)
        assertEquals(Urgency.CALM, u(NOW, deadline, at(30)))
        assertEquals(Urgency.SOON, u(NOW, deadline, at(60)))
        assertEquals(Urgency.PRESSING, u(NOW, deadline, at(80)))
        assertEquals(Urgency.BURNING, u(NOW, deadline, at(95)))
    }

    @Test
    fun percentBoundaryIsInclusiveUpwards() {
        // Ровно 50 % — уже не «спокойно», а следующая ступень.
        assertEquals(Urgency.SOON, u(NOW, NOW + hours(100), NOW + hours(50)))
    }

    @Test
    fun freshlyCreatedShortTaskIsNotCalm() {
        val deadline = NOW + minutes(20)
        assertEquals(Urgency.CALM, UrgencyScale.byPercent(NOW, deadline, NOW))
        assertEquals(Urgency.BURNING, u(NOW, deadline, NOW))
    }

    @Test
    fun absoluteScaleRescuesLongTaskCreatedLate() {
        assertEquals(Urgency.PRESSING, u(NOW, NOW + hours(3), NOW))
    }

    @Test
    fun absoluteScaleGivesSoonWithinADay() {
        assertEquals(Urgency.SOON, u(NOW, NOW + hours(20), NOW))
    }

    @Test
    fun percentWinsWhenItIsMoreUrgent() {
        val created = NOW - days(29)
        val deadline = NOW + hours(20)
        assertEquals(Urgency.SOON, UrgencyScale.byRemaining(deadline, NOW))
        assertEquals(Urgency.BURNING, u(created, deadline, NOW))
    }

    @Test
    fun deadlineBeforeCreationIsBurning() {
        assertEquals(Urgency.BURNING, u(NOW, NOW - hours(1), NOW - hours(2)))
    }

    @Test
    fun zeroLengthSpanDoesNotDivideByZero() {
        assertEquals(Urgency.BURNING, UrgencyScale.byPercent(NOW, NOW, NOW - minutes(1)))
    }

    @Test
    fun closedTaskHasNoColour() {
        val item = Item(id = "a", title = "t", deadlineAt = NOW - hours(1), status = Status.DONE, createdAt = NOW - days(1))
        assertEquals(Urgency.NONE, UrgencyScale.of(item, NOW))
    }

    @Test
    fun progressIsClampedForTheBar() {
        assertTrue(UrgencyScale.progress(NOW, NOW + hours(10), NOW + hours(20)) == 1.0)
        assertTrue(UrgencyScale.progress(NOW, NOW + hours(10), NOW - hours(1)) == 0.0)
        assertTrue(UrgencyScale.progress(NOW, NOW, NOW) == 1.0)
    }
}

class ReminderScheduleTest {
    private val quiet = QuietHours.DEFAULT

    private fun schedule(
        deadline: Instant?,
        offsets: List<Int> = Reminders.DEFAULT_OFFSETS,
        priority: Priority = Priority.NORMAL,
        quietHours: QuietHours = quiet,
    ) = Reminders.schedule(deadline, offsets, NOW, priority, quietHours)

    @Test
    fun noteWithoutDeadlineHasNoReminders() {
        assertEquals(emptyList<Fire>(), schedule(null))
    }

    @Test
    fun defaultEscalationHasThreePoints() {
        val deadline = NOW + hours(5)
        val fires = schedule(deadline)
        assertEquals(listOf(60, 15, 0), fires.map { it.offsetMin })
        assertEquals(deadline - minutes(60), fires.first().at)
        assertEquals(deadline, fires.last().at)
        assertEquals(listOf(FireKind.REMINDER, FireKind.REMINDER, FireKind.DEADLINE), fires.map { it.kind })
    }

    @Test
    fun firesAreSortedByTime() {
        val fires = schedule(NOW + hours(30), listOf(0, 1440, 15, 60))
        assertEquals(fires.map { it.at }.sorted(), fires.map { it.at })
    }

    @Test
    fun pastOffsetsAreDropped() {
        // Открыл приложение за 10 минут до срока — не должно отзвонить за час.
        assertEquals(listOf(0), schedule(NOW + minutes(10)).map { it.offsetMin })
    }

    @Test
    fun allOffsetsPastMeansSilence() {
        assertEquals(emptyList<Fire>(), schedule(NOW - minutes(1)))
    }

    @Test
    fun duplicateAndNegativeOffsetsAreCleaned() {
        assertEquals(listOf(60, 15), schedule(NOW + hours(4), listOf(60, 60, 15, -5)).map { it.offsetMin })
    }

    @Test
    fun cleanFollowsServerRules() {
        assertEquals(listOf(60, 15, 0), Reminders.clean(listOf(0, 15, 60, 15, -1, 60 * 24 * 31)))
        assertEquals(Reminders.MAX_COUNT, Reminders.clean((0..20).toList()).size)
    }

    @Test
    fun quietHoursMuteANormalTask() {
        // 03:00 UTC = 06:00 по Москве, внутри окна 23:00–08:00.
        val fires = schedule(Instant.parse("2026-09-09T03:00:00Z"), listOf(0))
        assertTrue(fires.single().silent)
    }

    @Test
    fun criticalPriorityRingsThroughQuietHours() {
        val fires = schedule(Instant.parse("2026-09-09T03:00:00Z"), listOf(0), Priority.CRITICAL)
        assertFalse(fires.single().silent)
    }

    @Test
    fun daytimeReminderIsNotMuted() {
        // 12:00 UTC = 15:00 по Москве.
        assertFalse(schedule(Instant.parse("2026-09-09T12:00:00Z"), listOf(0)).single().silent)
    }

    @Test
    fun disabledQuietHoursNeverMute() {
        val off = quiet.copy(enabled = false)
        assertFalse(schedule(Instant.parse("2026-09-09T03:00:00Z"), listOf(0), quietHours = off).single().silent)
    }

    @Test
    fun escalationCanStraddleTheQuietBoundary() {
        // Срок в 08:30 по Москве: за час — ещё тихо, в срок — уже нет.
        val fires = schedule(Instant.parse("2026-09-09T05:30:00Z"), listOf(60, 0))
        val byOffset = fires.associate { it.offsetMin to it.silent }
        assertTrue(byOffset.getValue(60))
        assertFalse(byOffset.getValue(0))
    }

    @Test
    fun editorHintSeesSilentFires() {
        val night = Instant.parse("2026-09-09T03:00:00Z")
        assertTrue(Reminders.anySilent(night, listOf(0), NOW, Priority.NORMAL, quiet))
        assertFalse(Reminders.anySilent(night, listOf(0), NOW, Priority.CRITICAL, quiet))
    }
}

class QuietHoursTest {
    private val night = QuietHours(true, LocalTime.of(23, 0), LocalTime.of(8, 0))

    @Test
    fun windowAcrossMidnight() {
        for (t in listOf("23:00", "23:30", "00:00", "07:59")) assertTrue(t, night.contains(LocalTime.parse(t)))
        for (t in listOf("08:00", "12:00", "22:59")) assertFalse(t, night.contains(LocalTime.parse(t)))
    }

    @Test
    fun ordinaryDaytimeWindow() {
        val window = QuietHours(true, LocalTime.of(13, 0), LocalTime.of(14, 0))
        assertTrue(window.contains(LocalTime.of(13, 30)))
        assertFalse(window.contains(LocalTime.of(14, 0)))
        assertFalse(window.contains(LocalTime.of(12, 59)))
    }

    @Test
    fun emptyWindowIsNeverQuiet() {
        assertFalse(QuietHours(true, LocalTime.of(9, 0), LocalTime.of(9, 0)).contains(LocalTime.of(3, 0)))
    }
}

class SnoozeAndNextFireTest {
    private val quiet = QuietHours.DEFAULT

    private fun task(deadline: Instant?, snooze: Instant? = null, status: Status = Status.PLANNED) = Item(
        id = "a",
        title = "Собрать ПК",
        deadlineAt = deadline,
        status = status,
        reminders = Reminders.DEFAULT_OFFSETS,
        createdAt = NOW - days(1),
        snoozeAt = snooze,
    )

    @Test
    fun knownIntervals() {
        for (m in Reminders.SNOOZE_CHOICES) assertEquals(NOW + minutes(m.toLong()), Reminders.snoozeUntil(NOW, m))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownIntervalIsRejected() {
        Reminders.snoozeUntil(NOW, 7)
    }

    @Test
    fun nextFireWalksTheEscalation() {
        val deadline = NOW + hours(2)
        val item = task(deadline)
        val first = Reminders.next(item, NOW, quiet)!!
        assertEquals(60, first.offsetMin)
        val second = Reminders.next(item, first.at, quiet)!!
        assertEquals(15, second.offsetMin)
        val third = Reminders.next(item, second.at, quiet)!!
        assertEquals(FireKind.DEADLINE, third.kind)
        assertNull(Reminders.next(item, third.at, quiet))
    }

    @Test
    fun snoozeComesBeforeTheNextPoint() {
        val deadline = NOW + hours(2)
        val fire = Reminders.next(task(deadline, snooze = NOW + minutes(10)), NOW, quiet)!!
        assertEquals(FireKind.SNOOZE, fire.kind)
        assertEquals(NOW + minutes(10), fire.at)
    }

    @Test
    fun snoozeRingsAfterTheDeadlineButOrdinaryPointsDoNot() {
        val deadline = NOW - minutes(5)
        assertNull(Reminders.next(task(deadline), NOW, quiet))
        assertEquals(FireKind.SNOOZE, Reminders.next(task(deadline, snooze = NOW + minutes(30)), NOW, quiet)!!.kind)
    }

    @Test
    fun snoozeIsNeverSilent() {
        val night = Instant.parse("2026-09-09T01:00:00Z") // 04:00 по Москве
        val fire = Reminders.next(task(night + hours(5), snooze = night), night - minutes(10), quiet)!!
        assertEquals(FireKind.SNOOZE, fire.kind)
        assertFalse(fire.silent)
    }

    @Test
    fun upcomingListsEverythingInOrder() {
        val deadline = NOW + hours(2)
        val fires = Reminders.upcoming(task(deadline, snooze = NOW + minutes(70)), NOW, quiet)
        assertEquals(listOf(FireKind.REMINDER, FireKind.SNOOZE, FireKind.REMINDER, FireKind.DEADLINE), fires.map { it.kind })
        assertEquals(fires.map { it.at }.sorted(), fires.map { it.at })
    }

    @Test
    fun closedOrDeletedTasksDoNotRing() {
        val deadline = NOW + hours(2)
        assertNull(Reminders.next(task(deadline, status = Status.DONE), NOW, quiet))
        assertNull(Reminders.next(task(deadline).copy(deletedAt = NOW), NOW, quiet))
        assertNull(Reminders.next(task(null), NOW, quiet))
    }
}
