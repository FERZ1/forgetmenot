package com.programulsky.forgetmenot.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.programulsky.forgetmenot.BuildConfig
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.alarm.Notifications
import com.programulsky.forgetmenot.container
import com.programulsky.forgetmenot.data.Account
import com.programulsky.forgetmenot.domain.Release
import com.programulsky.forgetmenot.domain.UpdateProblem
import com.programulsky.forgetmenot.domain.UpdateRules
import com.programulsky.forgetmenot.domain.UpdateStage
import com.programulsky.forgetmenot.domain.UpdateState
import com.programulsky.forgetmenot.sync.Api
import com.programulsky.forgetmenot.sync.AuthException
import com.programulsky.forgetmenot.sync.ServerException
import com.programulsky.forgetmenot.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.time.Instant

/**
 * Обновление по кнопке (0.9.0): новая версия приходит с вашего сервера forgetmenot.
 *
 * Проверка — GET /api/v1/updates/android с токеном устройства: есть ли сборка
 * новее установленной. «Установить» — скачать APK в закрытую папку приложения,
 * сверить размер и sha256 с описанием, убедиться, что это forgetmenot и он новее,
 * и отдать системному установщику. Android ставит обновление, только если оно
 * подписано тем же ключом, что и установленное приложение: чужой APK не встанет,
 * даже если его подсунет захваченный сервер.
 *
 * В первый раз Android просит разрешить приложению установку «из этого источника».
 * Дальше на Android 12+ обновление встаёт без лишних вопросов, а если система всё
 * же захочет подтверждения — покажет своё окно.
 */
class Updater(private val context: Context, private val account: Account, private val api: Api) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private val busy = Mutex()

    private val installedBuild: Long get() = BuildConfig.VERSION_CODE.toLong()

    /** Проверка сама по себе — при открытии приложения, не чаще раза в шесть часов. */
    suspend fun checkIfDue() {
        if (account.current == null || account.needsLogin) return
        if (!UpdateRules.checkDue(prefs.getLong(KEY_CHECKED_AT, 0L), System.currentTimeMillis())) return
        check(manual = false)
    }

    /** Есть ли на сервере версия новее. Сама по себе ошибкой не шумит. */
    suspend fun check(manual: Boolean) {
        if (!busy.tryLock()) return
        try {
            val acc = account.current
            if (acc == null || account.needsLogin) {
                if (manual) fail(if (acc == null) UpdateProblem.SIGNED_OUT else UpdateProblem.NEEDS_LOGIN, install = false)
                return
            }
            if (manual) _state.update { it.copy(stage = UpdateStage.CHECKING, problem = null, failedInstall = false) }
            val release: Release? = try {
                api.latestRelease(acc)
            } catch (e: Exception) {
                if (manual || _state.value.stage != UpdateStage.AVAILABLE) fail(problemOf(e), install = false)
                return
            }
            val now = Instant.now()
            prefs.edit().putLong(KEY_CHECKED_AT, now.toEpochMilli()).apply()
            _state.update {
                if (release != null && UpdateRules.isNewer(release, installedBuild)) {
                    UpdateState(stage = UpdateStage.AVAILABLE, release = release, checkedAt = now, needsPermission = it.needsPermission)
                } else {
                    UpdateState(stage = UpdateStage.LATEST, checkedAt = now)
                }
            }
        } finally {
            busy.unlock()
        }
    }

    /** «Установить»: скачать, проверить и отдать системному установщику. */
    suspend fun install() {
        if (!busy.tryLock()) return
        try {
            val acc = account.current ?: return fail(UpdateProblem.SIGNED_OUT, install = true)
            if (account.needsLogin) return fail(UpdateProblem.NEEDS_LOGIN, install = true)
            val release = _state.value.release ?: return
            if (!UpdateRules.sameServer(release.url, acc.server)) return fail(UpdateProblem.FOREIGN, install = true)
            if (!canInstall()) {
                _state.update { it.copy(stage = UpdateStage.AVAILABLE, needsPermission = true, problem = null, failedInstall = false) }
                return
            }

            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            if (dir.usableSpace < release.size * 2 + MIN_FREE_BYTES) return fail(UpdateProblem.SPACE, install = true)
            val file = File(dir, "forgetmenot-${release.build}.apk")

            _state.update {
                it.copy(
                    stage = UpdateStage.DOWNLOADING,
                    received = 0,
                    total = release.size,
                    problem = null,
                    failedInstall = false,
                    needsPermission = false,
                )
            }
            var shown = 0L
            val (size, sha256) = try {
                api.downloadRelease(acc, release.url, file) { received, total ->
                    val all = if (total > 0) total else release.size
                    // Экран — не чаще чем на каждый процент.
                    val step = if (all > 0) (all / 100).coerceAtLeast(1) else 256 * 1024L
                    if (received - shown >= step || received == all) {
                        shown = received
                        _state.update { it.copy(received = received, total = all) }
                    }
                }
            } catch (e: Exception) {
                file.delete()
                return fail(if (Api.isOffline(e)) UpdateProblem.DOWNLOAD else problemOf(e), install = true)
            }
            if (!UpdateRules.matches(release, size, sha256)) {
                file.delete()
                return fail(UpdateProblem.CHECKSUM, install = true)
            }
            if (!isNewerForgetMeNot(file)) {
                file.delete()
                return fail(UpdateProblem.PACKAGE, install = true)
            }

            _state.update { it.copy(stage = UpdateStage.INSTALLING) }
            prefs.edit().putString(KEY_PENDING_VERSION, release.version).apply()
            try {
                commit(file)
            } catch (e: Exception) {
                Log.w(TAG, "установщик не принял файл", e)
                prefs.edit().remove(KEY_PENDING_VERSION).apply()
                fail(UpdateProblem.INSTALL, install = true)
            }
        } finally {
            busy.unlock()
        }
    }

    /** Итог от системного установщика. Удача — процесс сейчас заменят новой версией. */
    fun installFinished(status: Int, message: String?) {
        if (status == PackageInstaller.STATUS_SUCCESS) return
        Log.w(TAG, "обновление не встало: $status ${message.orEmpty()}")
        prefs.edit().remove(KEY_PENDING_VERSION).apply()
        val problem = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateProblem.DECLINED
            PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateProblem.SPACE
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            PackageInstaller.STATUS_FAILURE_INVALID,
            -> UpdateProblem.PACKAGE
            else -> UpdateProblem.INSTALL
        }
        fail(problem, install = true)
    }

    /** Вернулись из настроек Android: если разрешение уже дали — кнопка снова «Установить». */
    fun refreshPermission() {
        if (_state.value.needsPermission && canInstall()) _state.update { it.copy(needsPermission = false) }
    }

    /** Экран настроек «Установка неизвестных приложений» именно для forgetmenot. */
    fun permissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /** Разрешил ли Android приложению ставить обновления. */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    private fun fail(problem: UpdateProblem, install: Boolean) {
        _state.update { it.copy(stage = UpdateStage.ERROR, problem = problem, failedInstall = install && it.release != null) }
    }

    private fun problemOf(e: Exception): UpdateProblem = when {
        e is AuthException -> UpdateProblem.NEEDS_LOGIN
        e is ServerException && e.code == 404 -> UpdateProblem.SERVER_OLD
        e is ServerException -> UpdateProblem.SERVER
        Api.isOffline(e) -> UpdateProblem.OFFLINE
        else -> UpdateProblem.UNKNOWN
    }

    /** Скачанный файл — forgetmenot, и он новее установленного. */
    private fun isNewerForgetMeNot(file: File): Boolean {
        val archive: PackageInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(file.path, 0)
        }
        val info = archive ?: return false
        val version = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return info.packageName == context.packageName && version > installedBuild
    }

    /** Отдать APK системному установщику. Итог придёт в [InstallReceiver]. */
    private fun commit(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(file.length())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Обновить само себя без лишнего вопроса — Android 12+ разрешает это приложению,
            // которому уже разрешена установка (UPDATE_PACKAGES_WITHOUT_USER_ACTION).
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            file.inputStream().use { input ->
                session.openWrite("forgetmenot.apk", 0, file.length()).use { output ->
                    input.copyTo(output, 64 * 1024)
                    session.fsync(output)
                }
            }
            val intent = Intent(context, InstallReceiver::class.java).setPackage(context.packageName)
            // Система дописывает в намерение итог установки — поэтому оно изменяемое.
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, sessionId, intent, mutable or PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(pending.intentSender)
        }
    }

    companion object {
        private const val TAG = "fmn.update"
        private const val KEY_CHECKED_AT = "checked_at"
        private const val KEY_PENDING_VERSION = "pending_version"
        private const val UPDATED_NOTIFICATION = 7
        private const val MIN_FREE_BYTES = 50L * 1024 * 1024

        /**
         * Приложение заменили новой версией (MY_PACKAGE_REPLACED). Если это наше
         * обновление по кнопке — сообщить: сам Android приложение после обновления
         * не открывает.
         */
        fun onReplaced(context: Context) {
            val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
            val version = prefs.getString(KEY_PENDING_VERSION, null) ?: return
            prefs.edit().remove(KEY_PENDING_VERSION).apply()
            File(context.cacheDir, "updates").listFiles()?.forEach { it.delete() }
            val open = PendingIntent.getActivity(
                context,
                UPDATED_NOTIFICATION,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(context, Notifications.CH_UPDATES)
                .setSmallIcon(R.drawable.ic_stat_flower)
                .setContentTitle(context.getString(R.string.update_done_title, BuildConfig.VERSION_NAME.ifEmpty { version }))
                .setContentText(context.getString(R.string.update_done_text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify(UPDATED_NOTIFICATION, notification) }
        }
    }
}

/** Итог установки от системы. Получает только намерение из нашего же PendingIntent. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Android хочет подтверждения — показать его окно. Нажали «Установить» только что,
            // приложение на экране, поэтому окно откроется сразу.
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val opened = runCatching { context.startActivity(confirm) }.isSuccess
                if (opened) return
            }
            context.container().updater.installFinished(PackageInstaller.STATUS_FAILURE, "нет окна подтверждения")
            return
        }
        context.container().updater.installFinished(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
