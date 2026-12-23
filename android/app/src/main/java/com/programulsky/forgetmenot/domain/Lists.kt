package com.programulsky.forgetmenot.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Записи одного дня в видах «7 дней» и «Все». */
data class DaySection(val date: LocalDate, val items: List<Item>)

/**
 * Экран «Сегодня»: просроченное сверху и не исчезает, пока его не закроют;
 * дальше сегодняшнее по времени; в конце — три последние заметки и счётчик
 * остальных. [upcoming] — ближайшее из будущего: на пустой день под фразой
 * «Сегодня задач нет» должно быть, к чему готовиться.
 */
data class TodayState(
    val overdue: List<Item>,
    val today: List<Item>,
    val latestNotes: List<Item>,
    val notesTotal: Int,
    val upcoming: List<Item>,
) {
    val isEmptyDay: Boolean get() = overdue.isEmpty() && today.isEmpty()
}

data class AllState(
    val overdue: List<Item>,
    val days: List<DaySection>,
    val notes: List<Item>,
)

enum class DayLabel { YESTERDAY, TODAY, TOMORROW, OTHER }

object Lists {
    const val NOTES_ON_TODAY = 3
    const val UPCOMING_ON_EMPTY_DAY = 5
    const val WEEK_DAYS = 7

    fun localDate(moment: Instant, zone: ZoneId = AppTime.ZONE): LocalDate = moment.atZone(zone).toLocalDate()

    fun dayLabel(date: LocalDate, today: LocalDate): DayLabel = when (date) {
        today -> DayLabel.TODAY
        today.plusDays(1) -> DayLabel.TOMORROW
        today.minusDays(1) -> DayLabel.YESTERDAY
        else -> DayLabel.OTHER
    }

    /**
     * Статус для показа: planned становится active в 00:00 дня срока.
     * Хранить переход не нужно — его однозначно даёт сам срок.
     */
    fun effectiveStatus(item: Item, now: Instant, zone: ZoneId = AppTime.ZONE): Status {
        if (item.status != Status.PLANNED) return item.status
        val deadline = item.deadlineAt ?: return item.status
        return if (localDate(deadline, zone).isAfter(localDate(now, zone))) Status.PLANNED else Status.ACTIVE
    }

    private fun openTasks(items: List<Item>): List<Pair<Item, Instant>> =
        items.filter { it.isOpen }
            .mapNotNull { item -> item.deadlineAt?.let { item to it } }
            .sortedWith(compareBy<Pair<Item, Instant>> { it.second }.thenBy { it.first.createdAt })

    /** Заметки — открытое без срока; сервер без оплаты — не заметка, он в разделе «Серверы». */
    private fun openNotes(items: List<Item>): List<Item> =
        items.filter { it.isOpen && it.deadlineAt == null && it.server == null }
            .sortedWith(compareByDescending<Item> { it.createdAt }.thenBy { it.id })

    fun today(
        items: List<Item>,
        now: Instant,
        zone: ZoneId = AppTime.ZONE,
        notesShown: Int = NOTES_ON_TODAY,
        upcomingShown: Int = UPCOMING_ON_EMPTY_DAY,
    ): TodayState {
        val tasks = openTasks(items)
        val todayDate = localDate(now, zone)
        val overdue = tasks.filter { !it.second.isAfter(now) }.map { it.first }
        val today = tasks.filter { it.second.isAfter(now) && localDate(it.second, zone) == todayDate }.map { it.first }
        val future = tasks.filter { localDate(it.second, zone).isAfter(todayDate) }.map { it.first }
        val notes = openNotes(items)
        return TodayState(
            overdue = overdue,
            today = today,
            latestNotes = notes.take(notesShown),
            notesTotal = notes.size,
            upcoming = future.take(upcomingShown),
        )
    }

    /** Просроченное и по дням: [days] дней начиная с сегодняшнего (null — без ограничения). */
    fun byDays(items: List<Item>, now: Instant, zone: ZoneId = AppTime.ZONE, days: Int? = null): AllState {
        val tasks = openTasks(items)
        val todayDate = localDate(now, zone)
        val lastDate = days?.let { todayDate.plusDays((it - 1).toLong()) }
        val overdue = tasks.filter { !it.second.isAfter(now) }.map { it.first }
        val sections = tasks
            .filter { it.second.isAfter(now) }
            .filter { lastDate == null || !localDate(it.second, zone).isAfter(lastDate) }
            .groupBy { localDate(it.second, zone) }
            .entries
            .sortedWith { a, b -> a.key.compareTo(b.key) }
            .map { entry -> DaySection(entry.key, entry.value.map { it.first }) }
        return AllState(overdue = overdue, days = sections, notes = openNotes(items))
    }

    fun notes(items: List<Item>): List<Item> = openNotes(items)

    /** Закреплённые открытые записи (0.10.0): по сроку, без срока — в конце, дальше по названию. */
    fun pinned(items: List<Item>): List<Item> =
        items.filter { it.pinned && it.isOpen }
            .sortedWith(compareBy<Item, Instant?>(nullsLast<Instant>()) { it.deadlineAt }.thenBy { it.title })

    /** Всё, кроме закреплённых открытых: они уже наверху. */
    fun unpinned(items: List<Item>): List<Item> = items.filterNot { it.pinned && it.isOpen }

    /** Выполненные и отменённые: свежие сверху. Отключённые серверы — в своём разделе. */
    fun archive(items: List<Item>): List<Item> =
        items.filter { it.deletedAt == null && !it.status.isOpen && it.server == null }
            .sortedWith(compareByDescending<Item> { it.completedAt ?: it.updatedAt }.thenBy { it.id })

    /** Корзина: удалённые недавно — сверху. */
    fun trash(items: List<Item>): List<Item> =
        items.filter { it.deletedAt != null }
            .sortedWith(compareByDescending<Item> { it.deletedAt }.thenBy { it.id })
}

/** Сколько осталось до срока: «2 ч 9 мин», «3 дн 4 ч». */
data class Remaining(val days: Long, val hours: Long, val minutes: Long) {
    companion object {
        fun between(now: Instant, deadline: Instant): Remaining {
            val total = Duration.between(now, deadline).toMinutes().coerceAtLeast(0)
            return Remaining(days = total / (24 * 60), hours = (total / 60) % 24, minutes = total % 60)
        }
    }
}

object Postpone {
    /**
     * «Отложить» смахиванием влево: на день позже, но не раньше завтрашнего
     * дня, время суток сохраняется. Задача на сегодня 14:00 уезжает на завтра
     * 14:00, вчерашняя просроченная — тоже на завтра, а не на сегодня в прошлом.
     */
    fun byDay(deadline: Instant, now: Instant, zone: ZoneId = AppTime.ZONE): Instant {
        val local = deadline.atZone(zone)
        val today = now.atZone(zone).toLocalDate()
        val base = if (local.toLocalDate().isAfter(today)) local.toLocalDate() else today
        return base.plusDays(1).atTime(local.toLocalTime()).atZone(zone).toInstant()
    }

    /** На N часов от срока, а у просроченной — от текущего момента. */
    fun byHours(deadline: Instant, now: Instant, hours: Long): Instant =
        maxOf(deadline, now).plus(Duration.ofHours(hours))
}

/** Готовые варианты «Когда» при быстром создании. */
object QuickWhen {
    val TODAY_TIME: LocalTime = LocalTime.of(18, 0)
    val TOMORROW_TIME: LocalTime = LocalTime.of(10, 0)

    /** Сегодня 18:00 — пока до него не меньше четверти часа. */
    fun todayEvening(now: Instant, zone: ZoneId = AppTime.ZONE): Instant? {
        val candidate = localDate(now, zone).atTime(TODAY_TIME).atZone(zone).toInstant()
        return if (Duration.between(now, candidate) >= Duration.ofMinutes(15)) candidate else null
    }

    fun tomorrowMorning(now: Instant, zone: ZoneId = AppTime.ZONE): Instant =
        localDate(now, zone).plusDays(1).atTime(TOMORROW_TIME).atZone(zone).toInstant()

    /** По умолчанию новая запись — задача на сегодняшний вечер, а если вечер прошёл — на завтрашнее утро. */
    fun default(now: Instant, zone: ZoneId = AppTime.ZONE): Instant = todayEvening(now, zone) ?: tomorrowMorning(now, zone)

    private fun localDate(now: Instant, zone: ZoneId): LocalDate = now.atZone(zone).toLocalDate()
}
