package com.programulsky.forgetmenot.alarm

import android.content.Context
import androidx.core.os.UserManagerCompat
import com.programulsky.forgetmenot.container
import com.programulsky.forgetmenot.domain.Fire
import com.programulsky.forgetmenot.domain.FireKind
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Reminders
import com.programulsky.forgetmenot.widget.UpcomingWidget
import java.time.Duration
import java.time.Instant

/**
 * Что происходит, когда звонит будильник и когда телефон перезагрузился.
 *
 * Два режима. Обычный: база открыта, задача читается заново, и звонок
 * проверяется — вдруг задачу уже закрыли или перенесли. До первой
 * разблокировки после перезагрузки: база закрыта, звонок идёт по копии
 * расписания и без заголовка задачи.
 */
object ReminderEngine {
    data class FiredAlarm(
        val itemId: String,
        val at: Long,
        val offsetMin: Int,
        val kind: FireKind,
        val silent: Boolean,
        val deadlineAt: Long?,
    )

    suspend fun onFire(context: Context, fired: FiredAlarm) {
        val c = context.container()
        // Одно срабатывание звонит один раз, даже если система доставила его дважды.
        if (c.mirror.lastFired(fired.itemId) >= fired.at) return
        c.mirror.markFired(fired.itemId, fired.at)

        if (!UserManagerCompat.isUserUnlocked(context)) {
            ring(
                context,
                RingRequest(fired.itemId, null, fired.deadlineAt, fired.offsetMin, fired.kind, Priority.NORMAL, fired.at),
                fired.silent,
            )
            c.scheduler.armNextFromMirror(fired.itemId, Instant.ofEpochMilli(fired.at))
            return
        }

        val repo = c.repository
        var item = repo.get(fired.itemId)
        if (item == null || !item.isOpen) {
            c.scheduler.cancel(fired.itemId)
            return
        }
        // Задачу могли изменить после постановки будильника: звоним, только если
        // это срабатывание всё ещё есть в её расписании.
        val expected = Reminders.upcoming(item, Instant.ofEpochMilli(fired.at - 1), c.settings.current.quiet)
            .firstOrNull { it.at.toEpochMilli() == fired.at }
        if (expected == null) {
            c.scheduler.reschedule(item)
            return
        }
        if (expected.kind == FireKind.SNOOZE) {
            item = repo.clearSnooze(item.id) ?: item
        }
        ring(
            context,
            RingRequest(item.id, item.title, item.deadlineAt?.toEpochMilli(), expected.offsetMin, expected.kind, item.priority, fired.at),
            expected.silent,
        )
        c.scheduler.reschedule(item, Instant.ofEpochMilli(fired.at))
    }

    private fun ring(context: Context, req: RingRequest, silent: Boolean) {
        if (silent) Notifications.showSilent(context, req) else RingService.start(context, req)
    }

    /** После перезагрузки и любых событий, сбивающих будильники. */
    suspend fun rescheduleAll(context: Context, grace: Duration = Duration.ZERO) {
        val c = context.container()
        val now = Instant.now()
        if (!UserManagerCompat.isUserUnlocked(context)) {
            c.scheduler.restoreFromMirror(now, grace)
            return
        }
        applyPending(context)
        c.repository.purgeTrash(now)
        // Пока телефон был выключен, раз повторяющейся задачи мог пройти — сменить его следующим.
        c.repository.advanceRepeats(now)
        c.scheduler.rescheduleAll(c.repository.schedulable(), now, grace)
        c.scheduler.armAdvance(c.repository.nextAdvance())
        // Время могло сдвинуться (перезагрузка, смена часов) — подписи сроков в виджете тоже.
        UpcomingWidget.refresh(context)
    }

    /**
     * Будильник обслуживания повторов: невыполненные разы сменяются следующими,
     * и будильник ставится на следующую такую смену. До разблокировки база
     * закрыта — это сделает перестановка будильников после неё.
     */
    suspend fun advanceRepeats(context: Context) {
        if (!UserManagerCompat.isUserUnlocked(context)) return
        val c = context.container()
        c.repository.advanceRepeats(Instant.now())
        c.scheduler.armAdvance(c.repository.nextAdvance())
    }

    /** Нажатое на звонке до разблокировки применяется к задачам, когда база открылась. */
    private suspend fun applyPending(context: Context) {
        val c = context.container()
        for (action in c.pending.drain()) {
            when (action) {
                is PendingQueue.Action.Done -> c.repository.markDone(action.itemId, Instant.ofEpochMilli(action.at))
                is PendingQueue.Action.Snooze -> c.repository.snooze(action.itemId, Instant.ofEpochMilli(action.until))
            }
        }
    }
}

/** Реакция на звонок — одна и та же из уведомления и из полноэкранного окна. */
object ReminderActions {
    /**
     * [req] — звонок, на который ответили (если ответ пришёл со звонка). По нему
     * сервер узнаёт, какой именно звонок погасить на остальных устройствах.
     */
    suspend fun done(context: Context, itemId: String, req: RingRequest? = null) {
        silence(context, itemId)
        if (itemId == RingRequest.TEST_ID) return
        val c = context.container()
        if (UserManagerCompat.isUserUnlocked(context)) {
            c.repository.markDone(itemId, Instant.now())
            recordAck(context, req, "done", null)
        } else {
            c.pending.add(PendingQueue.Action.Done(itemId, System.currentTimeMillis()))
            c.scheduler.cancel(itemId)
        }
    }

    suspend fun snooze(context: Context, itemId: String, minutes: Int, req: RingRequest? = null) {
        silence(context, itemId)
        if (itemId == RingRequest.TEST_ID) return
        val minutesAllowed = if (minutes in Reminders.SNOOZE_CHOICES) minutes else Reminders.SNOOZE_CHOICES.first()
        val until = Reminders.snoozeUntil(Instant.now(), minutesAllowed)
        val c = context.container()
        if (UserManagerCompat.isUserUnlocked(context)) {
            c.repository.snooze(itemId, until)
            recordAck(context, req, "snooze", until)
        } else {
            c.pending.add(PendingQueue.Action.Snooze(itemId, until.toEpochMilli()))
            c.scheduler.addSnoozeToMirror(itemId, Fire(until, 0, FireKind.SNOOZE, silent = false))
        }
    }

    /** Смахнули уведомление звонка: тишина, задача не меняется. */
    suspend fun dismiss(context: Context, itemId: String, req: RingRequest? = null) {
        RingService.stop(context, itemId)
        recordAck(context, req, "dismiss", null)
    }

    /** Открыли задачу со звонка — это тоже ответ: остальные устройства замолкают. */
    suspend fun opened(context: Context, itemId: String, req: RingRequest? = null) {
        silence(context, itemId)
        recordAck(context, req, "open", null)
    }

    fun silence(context: Context, itemId: String) {
        RingService.stop(context, itemId)
        Notifications.cancel(context, itemId)
    }

    /** Звонок, который идёт прямо сейчас по этой задаче, — если он есть. */
    fun ringingFor(itemId: String): RingRequest? = RingService.ringing.value?.takeIf { it.itemId == itemId }

    private suspend fun recordAck(context: Context, req: RingRequest?, action: String, snoozeUntil: Instant?) {
        if (req == null || req.isTest || !UserManagerCompat.isUserUnlocked(context)) return
        context.container().sync.recordAck(req.itemId, req.firedAt, req.offsetMin, action, snoozeUntil?.toEpochMilli())
    }
}
