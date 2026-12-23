package com.programulsky.forgetmenot.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.programulsky.forgetmenot.domain.FireKind
import com.programulsky.forgetmenot.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Duration

/** Работа приёмника в фоне: система ждёт её окончания, пока не вызван finish(). */
private fun BroadcastReceiver.work(block: suspend () -> Unit) {
    val pending = goAsync()
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        try {
            block()
        } finally {
            pending.finish()
        }
    }
}

/** Сработал системный будильник задачи. */
class AlarmReceiver : BroadcastReceiver() {
    companion object {
        const val EXTRA_OFFSET = "fmn.fire.offset"
        const val EXTRA_KIND = "fmn.fire.kind"
        const val EXTRA_SILENT = "fmn.fire.silent"
        const val EXTRA_DEADLINE = "fmn.fire.deadline"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intents.ACTION_ADVANCE) {
            val app = context.applicationContext
            work { ReminderEngine.advanceRepeats(app) }
            return
        }
        if (intent.action != Intents.ACTION_FIRE) return
        val itemId = Intents.itemIdOf(intent) ?: return
        val kindName = intent.getStringExtra(EXTRA_KIND) ?: return
        val kind = FireKind.entries.firstOrNull { it.name == kindName } ?: return
        val fire = ReminderEngine.FiredAlarm(
            itemId = itemId,
            at = intent.getLongExtra(Intents.EXTRA_AT, System.currentTimeMillis()),
            offsetMin = intent.getIntExtra(EXTRA_OFFSET, 0),
            kind = kind,
            silent = intent.getBooleanExtra(EXTRA_SILENT, false),
            deadlineAt = intent.getLongExtra(EXTRA_DEADLINE, 0L).takeIf { it > 0 },
        )
        val app = context.applicationContext
        work { ReminderEngine.onFire(app, fire) }
    }
}

/** Кнопки уведомления: «Сделал», «Отложить 10 мин», смахнутый звонок. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val itemId = Intents.itemIdOf(intent) ?: return
        val app = context.applicationContext
        // Звонок по этой задаче, если он идёт сейчас: ответ на него гасит и остальные устройства.
        val ringing = ReminderActions.ringingFor(itemId)
        when (intent.action) {
            Intents.ACTION_DONE -> work { ReminderActions.done(app, itemId, ringing) }
            Intents.ACTION_SNOOZE -> {
                val minutes = intent.getIntExtra(Intents.EXTRA_MINUTES, 10)
                work { ReminderActions.snooze(app, itemId, minutes, ringing) }
            }
            Intents.ACTION_DISMISS -> work { ReminderActions.dismiss(app, itemId, ringing) }
        }
    }
}

/** Перезагрузка, обновление приложения, смена времени — будильники ставятся заново. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val grace = when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED -> BOOT_GRACE
            else -> Duration.ZERO
        }
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            ACTION_EXACT_ALARM_PERMISSION_CHANGED,
            -> work { ReminderEngine.rescheduleAll(app, grace) }
        }
        // Обновились по кнопке (0.9.0) — сказать об этом: сам Android приложение не откроет.
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching { Updater.onReplaced(app) }
        }
    }

    private companion object {
        /** Срабатывания, пропущенные за время самой перезагрузки, звонят сразу после неё. */
        val BOOT_GRACE: Duration = Duration.ofMinutes(5)

        const val ACTION_EXACT_ALARM_PERMISSION_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }
}
