package com.programulsky.forgetmenot.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.domain.AppTime
import com.programulsky.forgetmenot.domain.FireKind
import com.programulsky.forgetmenot.ui.MainActivity
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Каналы и уведомления напоминаний.
 *
 * Звук звонка играет служба RingService, поэтому канал «Звонок» сам по себе
 * беззвучный: так звонком полностью управляет приложение — мелодия, нарастание
 * громкости, длительность. Канал «Звонок (запасной)» со своим звуком нужен
 * на случай, если система не дала запустить службу.
 */
object Notifications {
    const val CH_RING = "ring"
    const val CH_RING_FALLBACK = "ring_fallback"
    const val CH_SILENT = "silent"

    /** «forgetmenot обновлён» — после обновления по кнопке (0.9.0). */
    const val CH_UPDATES = "updates"

    /** Номер уведомления службы, пока звонит. Остальные уведомления — по задаче. */
    const val RING_ID = 1

    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)

        val ring = NotificationChannel(CH_RING, context.getString(R.string.channel_ring), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.channel_ring_description)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
        }

        val alarmAudio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val fallback = NotificationChannel(
            CH_RING_FALLBACK,
            context.getString(R.string.channel_ring_fallback),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.channel_ring_fallback_description)
            setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, alarmAudio)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
        }

        val silent = NotificationChannel(CH_SILENT, context.getString(R.string.channel_silent), NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.channel_silent_description)
            setSound(null, null)
            enableVibration(false)
        }

        val updates = NotificationChannel(
            CH_UPDATES,
            context.getString(R.string.channel_updates_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.channel_updates_description)
            setSound(null, null)
            enableVibration(false)
        }

        nm.createNotificationChannels(listOf(ring, fallback, silent, updates))
    }

    /** Уведомление службы, пока идёт звонок: с полноэкранным окном и тремя действиями. */
    fun ringing(context: Context, req: RingRequest): Notification =
        base(context, req, CH_RING)
            .setOngoing(true)
            .setAutoCancel(false)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(alarmScreen(context, req), true)
            .setContentIntent(alarmScreen(context, req))
            .setDeleteIntent(action(context, req.itemId, Intents.ACTION_DISMISS))
            .build()

    /** Звонок без службы — если система не дала её запустить. Звук даёт сам канал. */
    fun showFallbackRing(context: Context, req: RingRequest) {
        val n = base(context, req, CH_RING_FALLBACK)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(alarmScreen(context, req), true)
            .setContentIntent(alarmScreen(context, req))
            .setAutoCancel(true)
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        notify(context, req.itemId, n)
    }

    /** Напоминание без звука: в тихие часы или после того, как звонок отзвонил без ответа. */
    fun showSilent(context: Context, req: RingRequest) {
        val n = base(context, req, CH_SILENT)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openItem(context, req.itemId))
            .setAutoCancel(true)
            .build()
        notify(context, req.itemId, n)
    }

    fun cancel(context: Context, itemId: String) {
        context.getSystemService(NotificationManager::class.java).cancel(itemId, ITEM_NOTIFICATION)
    }

    private fun notify(context: Context, itemId: String, notification: Notification) {
        val nm = context.getSystemService(NotificationManager::class.java)
        // Без разрешения на уведомления система их просто не покажет; падать из-за этого нельзя.
        runCatching { nm.notify(itemId, ITEM_NOTIFICATION, notification) }
    }

    private fun base(context: Context, req: RingRequest, channel: String): NotificationCompat.Builder {
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_flower)
            .setContentTitle(title(context, req))
            .setContentText(subtitle(context, req))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setWhen(req.firedAt)
            .setShowWhen(true)
        builder.addAction(0, context.getString(R.string.action_done), action(context, req.itemId, Intents.ACTION_DONE))
        if (!req.isTest) {
            builder.addAction(0, context.getString(R.string.action_snooze_10), snooze(context, req.itemId, 10))
            if (req.title != null) {
                builder.addAction(0, context.getString(R.string.action_open), openItem(context, req.itemId))
            }
        }
        return builder
    }

    fun title(context: Context, req: RingRequest): String =
        req.title ?: context.getString(R.string.reminder_generic_title)

    /** «за 1 ч до срока · срок 14:00», «Срок наступил», «Повтор · срок 14:00». */
    fun subtitle(context: Context, req: RingRequest): String {
        val head = when (req.kind) {
            FireKind.REMINDER -> context.getString(R.string.ring_before, offsetLabel(context, req.offsetMin))
            FireKind.DEADLINE -> context.getString(R.string.ring_deadline_now)
            FireKind.SNOOZE -> context.getString(R.string.ring_snoozed)
        }
        val deadline = req.deadlineAt ?: return head
        val time = TIME.format(Instant.ofEpochMilli(deadline).atZone(AppTime.ZONE))
        return context.getString(R.string.ring_line, head, time)
    }

    /** «1 ч», «15 мин», «1 дн» — сколько осталось до срока в момент напоминания. */
    fun offsetLabel(context: Context, minutes: Int): String = when {
        minutes >= 24 * 60 && minutes % (24 * 60) == 0 -> context.getString(R.string.unit_days, minutes / (24 * 60))
        minutes >= 60 && minutes % 60 == 0 -> context.getString(R.string.unit_hours, minutes / 60)
        else -> context.getString(R.string.unit_minutes, minutes)
    }

    private const val ITEM_NOTIFICATION = 2

    private fun alarmScreen(context: Context, req: RingRequest): PendingIntent {
        val intent = req.writeTo(Intent(context, AlarmActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun openItem(context: Context, itemId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setData(itemUri(itemId))
            .putExtra(Intents.EXTRA_OPEN_ITEM, itemId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(context: Context, itemId: String, action: String): PendingIntent {
        val intent = Intent(context, ActionReceiver::class.java).setAction(action).setData(itemUri(itemId))
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun snooze(context: Context, itemId: String, minutes: Int): PendingIntent {
        val intent = Intent(context, ActionReceiver::class.java)
            .setAction(Intents.ACTION_SNOOZE)
            .setData(itemUri(itemId).buildUpon().appendQueryParameter("m", minutes.toString()).build())
            .putExtra(Intents.EXTRA_MINUTES, minutes)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
