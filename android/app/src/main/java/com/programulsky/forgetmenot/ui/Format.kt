package com.programulsky.forgetmenot.ui

import android.content.Context
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.alarm.Notifications
import com.programulsky.forgetmenot.domain.AppTime
import com.programulsky.forgetmenot.domain.DayLabel
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Remaining
import com.programulsky.forgetmenot.domain.Status
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Подписи времени и сроков так, как их читает человек: «14:00», «вчера 18:00», «17 дек · 12:00». */
object Format {
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    private fun locale(context: Context): Locale = context.resources.configuration.locales[0] ?: Locale.getDefault()

    fun time(moment: Instant): String = TIME.format(moment.atZone(AppTime.ZONE))

    fun time(t: LocalTime): String = TIME.format(t)

    /** «180 КБ», «2,5 МБ». */
    fun fileSize(context: Context, bytes: Long): String {
        if (bytes < 1024L * 1024L) {
            val kb = Math.round(bytes / 1024.0).coerceAtLeast(1L)
            return context.getString(R.string.size_kb, kb.toString())
        }
        val mb = bytes / (1024.0 * 1024.0)
        val text = if (mb < 10) String.format(locale(context), "%.1f", mb) else Math.round(mb).toString()
        return context.getString(R.string.size_mb, text)
    }

    /** «17 дек» — без точки сокращения, как на макете. */
    fun shortDate(context: Context, date: LocalDate): String {
        val month = date.month.getDisplayName(TextStyle.SHORT, locale(context)).trimEnd('.')
        return "${date.dayOfMonth} $month"
    }

    /** «17 декабря». */
    fun longDate(context: Context, date: LocalDate): String =
        DateTimeFormatter.ofPattern("d MMMM", locale(context)).format(date)

    /** «понедельник, 14 декабря». */
    fun weekdayDate(context: Context, date: LocalDate): String {
        val weekday = date.dayOfWeek.getDisplayName(TextStyle.FULL, locale(context))
        return context.getString(R.string.weekday_date, weekday, longDate(context, date))
    }

    /** Подпись дня для заголовков разделов: «Сегодня», «Завтра», «пятница, 18 декабря». */
    fun dayTitle(context: Context, date: LocalDate, today: LocalDate): String = when (Lists.dayLabel(date, today)) {
        DayLabel.TODAY -> context.getString(R.string.day_today)
        DayLabel.TOMORROW -> context.getString(R.string.day_tomorrow)
        DayLabel.YESTERDAY -> context.getString(R.string.day_yesterday)
        DayLabel.OTHER -> weekdayDate(context, date)
    }

    /**
     * Срок в строке списка. На экране «Сегодня» сегодняшнее — просто время;
     * остальное — с днём: «вчера 18:00», «завтра 10:00», «17 дек · 12:00».
     */
    fun deadline(context: Context, deadline: Instant, now: Instant): String {
        val date = Lists.localDate(deadline)
        val today = Lists.localDate(now)
        val t = time(deadline)
        return when (Lists.dayLabel(date, today)) {
            DayLabel.TODAY -> t
            DayLabel.TOMORROW -> context.getString(R.string.deadline_tomorrow, t)
            DayLabel.YESTERDAY -> context.getString(R.string.deadline_yesterday, t)
            DayLabel.OTHER -> context.getString(R.string.deadline_other, shortDate(context, date), t)
        }
    }

    /** Срок в карточке: «Срок сегодня 14:00», «Срок 17 декабря, 12:00». */
    fun deadlineLong(context: Context, deadline: Instant, now: Instant): String {
        val date = Lists.localDate(deadline)
        val today = Lists.localDate(now)
        val t = time(deadline)
        return when (Lists.dayLabel(date, today)) {
            DayLabel.TODAY -> context.getString(R.string.card_deadline_today, t)
            DayLabel.TOMORROW -> context.getString(R.string.card_deadline_tomorrow, t)
            DayLabel.YESTERDAY -> context.getString(R.string.card_deadline_yesterday, t)
            DayLabel.OTHER -> context.getString(R.string.card_deadline_other, longDate(context, date), t)
        }
    }

    fun duration(context: Context, r: Remaining): String = when {
        r.days > 0 -> context.getString(R.string.dur_days_hours, r.days, r.hours)
        r.hours > 0 -> context.getString(R.string.dur_hours_minutes, r.hours, r.minutes)
        else -> context.getString(R.string.dur_minutes, r.minutes)
    }

    /** «осталось 2 ч 9 мин» или «просрочено на 3 ч 5 мин». */
    fun remaining(context: Context, deadline: Instant, now: Instant): String =
        if (now.isBefore(deadline)) {
            context.getString(R.string.remaining_left, duration(context, Remaining.between(now, deadline)))
        } else {
            context.getString(R.string.remaining_overdue, duration(context, Remaining.between(deadline, now)))
        }

    /** «за 1 ч», «за 15 мин», «в срок». */
    fun reminder(context: Context, offsetMin: Int): String =
        if (offsetMin == 0) {
            context.getString(R.string.reminder_at_deadline)
        } else {
            context.getString(R.string.reminder_before, Notifications.offsetLabel(context, offsetMin))
        }

    fun priority(context: Context, p: Priority): String = context.getString(
        when (p) {
            Priority.LOW -> R.string.priority_low
            Priority.NORMAL -> R.string.priority_normal
            Priority.HIGH -> R.string.priority_high
            Priority.CRITICAL -> R.string.priority_critical
        },
    )

    fun status(context: Context, s: Status): String = context.getString(
        when (s) {
            Status.PLANNED -> R.string.status_planned
            Status.ACTIVE -> R.string.status_active
            Status.DONE -> R.string.status_done
            Status.CANCELLED -> R.string.status_cancelled
        },
    )
}
