package com.programulsky.forgetmenot.ui

import android.content.Context
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.alarm.Notifications
import com.programulsky.forgetmenot.domain.AppTime
import com.programulsky.forgetmenot.domain.DayLabel
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.HistoryEntry
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Remaining
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.RepeatRules
import com.programulsky.forgetmenot.domain.Status
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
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

    /** «Декабрь 2026» — заголовок месяца в календаре. */
    fun monthTitle(context: Context, month: YearMonth): String {
        val locale = locale(context)
        val name = month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
        return name.replaceFirstChar { it.titlecase(locale) } + " " + month.year
    }

    /** «14–20 декабря», а через границу месяцев — «28 декабря – 3 января». */
    fun weekTitle(context: Context, monday: LocalDate): String {
        val sunday = monday.plusDays(6)
        return if (monday.month == sunday.month) {
            "${monday.dayOfMonth}–${longDate(context, sunday)}"
        } else {
            "${longDate(context, monday)} – ${longDate(context, sunday)}"
        }
    }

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

    /** Короткие имена дней недели с понедельника: «пн», «вт»… */
    fun weekdayShort(context: Context): List<String> =
        (1..7).map { DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, locale(context)).trimEnd('.') }

    /** Повтор словами: «каждый день», «раз в 2 недели: пн, пт», «каждый месяц, 15-го числа». */
    fun repeatText(context: Context, rule: Repeat): String {
        val r = context.resources
        val anchor = Lists.localDate(rule.anchor)
        return when (rule.freq) {
            Freq.DAY -> if (rule.every == 1) {
                context.getString(R.string.repeat_day_every)
            } else {
                r.getQuantityString(R.plurals.repeat_days, rule.every, rule.every)
            }
            Freq.WEEK -> if (rule.every == 1 && rule.days == listOf(1, 2, 3, 4, 5)) {
                context.getString(R.string.repeat_weekdays_text)
            } else {
                val names = weekdayShort(context)
                val head = if (rule.every == 1) {
                    context.getString(R.string.repeat_week_every)
                } else {
                    r.getQuantityString(R.plurals.repeat_weeks, rule.every, rule.every)
                }
                context.getString(R.string.repeat_on_days, head, rule.days.joinToString(", ") { names[it - 1] })
            }
            Freq.MONTH -> {
                val head = if (rule.every == 1) {
                    context.getString(R.string.repeat_month_every)
                } else {
                    r.getQuantityString(R.plurals.repeat_months, rule.every, rule.every)
                }
                context.getString(R.string.repeat_on_month_day, head, anchor.dayOfMonth)
            }
            Freq.YEAR -> {
                val head = if (rule.every == 1) {
                    context.getString(R.string.repeat_year_every)
                } else {
                    r.getQuantityString(R.plurals.repeat_years, rule.every, rule.every)
                }
                context.getString(R.string.repeat_on_date, head, longDate(context, anchor))
            }
        }
    }

    /** Подпись «Готово» с «Отменить»: у повторяющейся задачи — куда переехал срок. */
    /** Статья расходов словами: «Серверы и хостинг». */
    fun spend(context: Context, code: String): String = context.getString(
        when (code) {
            "sub" -> R.string.spend_sub
            "server" -> R.string.spend_server
            "domain" -> R.string.spend_domain
            "telecom" -> R.string.spend_telecom
            "service" -> R.string.spend_service
            "home" -> R.string.spend_home
            else -> R.string.spend_other
        },
    )

    fun doneMessage(context: Context, item: Item, now: Instant): String {
        val rule = item.repeat
        val due = item.deadlineAt
        val paid = item.money != null
        if (rule == null || due == null || !item.isOpen) {
            return context.getString(if (paid) R.string.snack_paid else R.string.snack_done)
        }
        val next = deadline(context, RepeatRules.afterDone(rule, due, now), now)
        return context.getString(if (paid) R.string.snack_paid_repeat else R.string.snack_done_repeat, next)
    }

    /** Строка истории: день раза и что с ним стало — «сделано 21 дек, 08:40» или «пропущено». */
    fun historyLine(context: Context, entry: HistoryEntry): Pair<String, String> {
        val day = weekdayDate(context, Lists.localDate(entry.at))
        val what = if (entry.done) {
            val marked = "${shortDate(context, Lists.localDate(entry.whenMarked))}, ${time(entry.whenMarked)}"
            context.getString(R.string.history_done, marked)
        } else {
            context.getString(R.string.history_missed)
        }
        return day to what
    }
}
