package com.programulsky.forgetmenot.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.programulsky.forgetmenot.data.AppSettings
import com.programulsky.forgetmenot.domain.Fire
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Reminders
import java.time.Duration
import java.time.Instant

/**
 * Системные будильники. У каждой задачи в AlarmManager стоит ровно одно —
 * ближайшее — срабатывание; когда оно прозвенит, ставится следующее.
 * Полный список будущих срабатываний лежит в [AlarmMirror].
 *
 * Будильники ставятся через setAlarmClock: только такие система не
 * откладывает в режиме сна и не режет экономией батареи.
 */
class AlarmScheduler(
    private val context: Context,
    private val settings: AppSettings,
    private val mirror: AlarmMirror,
) {
    private val alarmManager: AlarmManager = context.getSystemService(AlarmManager::class.java)

    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

    /** Пересчитать будильник задачи после любого её изменения. */
    fun reschedule(item: Item, now: Instant = Instant.now()) {
        val after = maxOf(now, Instant.ofEpochMilli(mirror.lastFired(item.id)))
        val fires = Reminders.upcoming(item, after, settings.current.quiet)
        if (fires.isEmpty()) {
            cancel(item.id)
        } else {
            mirror.put(AlarmMirror.Entry(item.id, item.deadlineAt?.toEpochMilli(), fires))
            arm(item.id, item.deadlineAt?.toEpochMilli(), fires.first())
        }
    }

    /**
     * Полная перестановка: после перезагрузки, смены времени, обновления.
     * [grace] — срабатывания, пропущенные за последние минуты (телефон как раз
     * перезагружался), звонят сразу, а не теряются.
     */
    fun rescheduleAll(items: List<Item>, now: Instant = Instant.now(), grace: Duration = Duration.ZERO) {
        val alive = items.map { it.id }.toSet()
        for (entry in mirror.all()) {
            if (entry.itemId !in alive) cancel(entry.itemId)
        }
        for (item in items) reschedule(item, now.minus(grace))
        mirror.pruneFired(now.minus(Duration.ofDays(2)).toEpochMilli())
    }

    /** До первой разблокировки: поставить будильники по копии расписания. */
    fun restoreFromMirror(now: Instant = Instant.now(), grace: Duration = Duration.ZERO) {
        for (entry in mirror.all()) armNextFromMirror(entry.itemId, now.minus(grace))
    }

    /** До первой разблокировки: после звонка взять из копии следующую точку той же задачи. */
    fun armNextFromMirror(itemId: String, after: Instant) {
        val entry = mirror.get(itemId) ?: return
        val floor = maxOf(after, Instant.ofEpochMilli(mirror.lastFired(itemId)))
        val rest = entry.fires.filter { it.at.isAfter(floor) }
        if (rest.isEmpty()) {
            cancel(itemId)
        } else {
            mirror.put(entry.copy(fires = rest))
            arm(itemId, entry.deadlineAt, rest.first())
        }
    }

    /** До первой разблокировки: «отложить» добавляет повтор прямо в копию расписания. */
    fun addSnoozeToMirror(itemId: String, fire: Fire) {
        val entry = mirror.get(itemId) ?: AlarmMirror.Entry(itemId, null, emptyList())
        val fires = (entry.fires + fire).sortedBy { it.at }
        mirror.put(entry.copy(fires = fires))
        arm(itemId, entry.deadlineAt, fires.first())
    }

    fun cancel(itemId: String) {
        alarmManager.cancel(fireIntent(itemId, null, null))
        mirror.delete(itemId)
    }

    /**
     * Будильник обслуживания повторов (этап 5): в [at] невыполненный раз
     * повторяющейся задачи сменится следующим — до первого его напоминания.
     * Один на всё приложение и без значка в строке состояния: он ничего не звонит.
     */
    fun armAdvance(at: Instant?) {
        val operation = advanceIntent()
        if (at == null) {
            alarmManager.cancel(operation)
            return
        }
        val ms = at.toEpochMilli()
        if (canScheduleExact()) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, operation)
                return
            } catch (e: SecurityException) {
                // Разрешение на точные будильники отозвали между проверкой и вызовом.
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, operation)
    }

    private fun advanceIntent(): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).setAction(Intents.ACTION_ADVANCE)
        return PendingIntent.getBroadcast(context, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun arm(itemId: String, deadlineAt: Long?, fire: Fire) {
        val operation = fireIntent(itemId, deadlineAt, fire)
        val at = fire.at.toEpochMilli()
        if (canScheduleExact()) {
            try {
                val info = AlarmManager.AlarmClockInfo(at, Notifications.openItem(context, itemId))
                alarmManager.setAlarmClock(info, operation)
                return
            } catch (e: SecurityException) {
                // Разрешение на точные будильники отозвали между проверкой и вызовом.
            }
        }
        // Без разрешения точный будильник не поставить; приблизительный лучше, чем ничего.
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, operation)
    }

    private fun fireIntent(itemId: String, deadlineAt: Long?, fire: Fire?): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java)
            .setAction(Intents.ACTION_FIRE)
            .setData(itemUri(itemId))
        if (fire != null) {
            intent.putExtra(Intents.EXTRA_AT, fire.at.toEpochMilli())
                .putExtra(AlarmReceiver.EXTRA_OFFSET, fire.offsetMin)
                .putExtra(AlarmReceiver.EXTRA_KIND, fire.kind.name)
                .putExtra(AlarmReceiver.EXTRA_SILENT, fire.silent)
                .putExtra(AlarmReceiver.EXTRA_DEADLINE, deadlineAt ?: 0L)
        }
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
