package com.programulsky.forgetmenot.ui

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.programulsky.forgetmenot.alarm.Notifications

/** Что нужно разрешить, чтобы напоминание точно сработало, и куда для этого вести человека. */
enum class Check { NOTIFICATIONS, EXACT_ALARMS, FULL_SCREEN, BATTERY, ALARM_VOLUME, DND }

data class CheckState(val check: Check, val ok: Boolean, val critical: Boolean)

object Permissions {
    fun notificationsGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

    fun exactAlarmsAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun fullScreenAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    fun batteryUnrestricted(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    fun alarmVolumeOn(context: Context): Boolean =
        context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) > 0

    /** Пропускает ли канал звонка режим «Не беспокоить» — человек включает это сам в настройках канала. */
    fun ringBypassesDnd(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(Notifications.CH_RING)?.canBypassDnd() == true

    fun states(context: Context): List<CheckState> = listOf(
        CheckState(Check.NOTIFICATIONS, notificationsGranted(context), critical = true),
        CheckState(Check.EXACT_ALARMS, exactAlarmsAllowed(context), critical = true),
        CheckState(Check.FULL_SCREEN, fullScreenAllowed(context), critical = true),
        CheckState(Check.BATTERY, batteryUnrestricted(context), critical = false),
        CheckState(Check.ALARM_VOLUME, alarmVolumeOn(context), critical = false),
        CheckState(Check.DND, ringBypassesDnd(context), critical = false),
    )

    /** Есть ли проблема, из-за которой звонок не прозвучит совсем, — для плашки на главном экране. */
    fun anyCriticalMissing(context: Context): Boolean = states(context).any { it.critical && !it.ok }

    /** Экран настроек системы, где исправляется пункт. */
    fun settingsIntent(context: Context, check: Check): Intent {
        val pkg = context.packageName
        val packageUri = Uri.parse("package:$pkg")
        return when (check) {
            Check.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            Check.EXACT_ALARMS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            }
            Check.FULL_SCREEN -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            }
            Check.BATTERY -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri)
            Check.ALARM_VOLUME -> Intent(Settings.ACTION_SOUND_SETTINGS)
            Check.DND -> Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                .putExtra(Settings.EXTRA_CHANNEL_ID, Notifications.CH_RING)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Открыть настройки; если производитель убрал нужный экран — карточку приложения. */
    fun open(context: Context, check: Check) {
        val primary = settingsIntent(context, check)
        try {
            context.startActivity(primary)
        } catch (e: Exception) {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback) }
        }
    }

    val isSamsung: Boolean get() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
}
