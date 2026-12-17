package com.programulsky.forgetmenot.alarm

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.os.UserManagerCompat
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.container
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.data.SoundMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Звонок. Служба переднего плана держит звук и вибрацию, пока человек не
 * ответит или не выйдет время, а потом оставляет тихое уведомление.
 *
 * Звук идёт по каналу будильника (USAGE_ALARM): его громкость — громкость
 * будильника, и режим «Не беспокоить» по умолчанию его пропускает.
 */
class RingService : Service() {
    companion object {
        // Звук начинается негромко и за полминуты доходит до полной громкости.
        private const val START_VOLUME = 0.35f
        private const val VOLUME_STEP = 0.13f
        private const val RAMP_INTERVAL_MS = 2_000L
        private const val BEEP_INTERVAL_MS = 1_200L
        private const val ECHO_FIRST_CHECK_MS = 4_000L
        private const val ECHO_INTERVAL_MS = 8_000L

        private val _ringing = MutableStateFlow<RingRequest?>(null)

        /** Что звонит прямо сейчас; окно напоминания закрывается, когда звонок кончился. */
        val ringing: StateFlow<RingRequest?> = _ringing.asStateFlow()

        fun start(context: Context, req: RingRequest) {
            val intent = req.writeTo(Intent(context, RingService::class.java)).setAction(Intents.ACTION_RING)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: IllegalStateException) {
                // Система не дала запустить службу из фона — звоним самим уведомлением.
                Notifications.showFallbackRing(context, req)
            } catch (e: SecurityException) {
                Notifications.showFallbackRing(context, req)
            }
        }

        /** Остановить звонок, если звонит эта задача (или любая, когда itemId = null). */
        fun stop(context: Context, itemId: String?) {
            val current = _ringing.value ?: return
            if (itemId == null || current.itemId == itemId) {
                context.stopService(Intent(context, RingService::class.java))
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var echo: Job? = null
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var focus: AudioFocusRequest? = null
    private var volume = START_VOLUME

    private val timeout = Runnable { onTimeout() }

    private val rampUp = object : Runnable {
        override fun run() {
            val p = player ?: return
            volume = (volume + VOLUME_STEP).coerceAtMost(1f)
            runCatching { p.setVolume(volume, volume) }
            if (volume < 1f) handler.postDelayed(this, RAMP_INTERVAL_MS)
        }
    }

    private val beep = object : Runnable {
        override fun run() {
            val t = tone ?: return
            runCatching { t.startTone(ToneGenerator.TONE_PROP_BEEP2, 600) }
            handler.postDelayed(this, BEEP_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val req = RingRequest.readFrom(intent)
        if (intent?.action != Intents.ACTION_RING || req == null) {
            // Службу запустили как службу переднего плана — уведомление обязано
            // появиться даже тогда, когда звонить оказалось нечего.
            enterForeground(placeholder())
            stopSelf()
            return START_NOT_STICKY
        }
        ring(req)
        return START_NOT_STICKY
    }

    private fun ring(req: RingRequest) {
        val previous = _ringing.value
        if (previous != null && previous.itemId != req.itemId) {
            // Новый звонок вытесняет прежний; тот остаётся тихим уведомлением.
            Notifications.showSilent(this, previous)
        }
        stopSound()
        _ringing.value = req
        enterForeground(Notifications.ringing(this, req))

        val settings = container().settings.current
        val seconds = settings.ringSecondsFor(req.isDeadlineOrSnooze)
        acquireWakeLock(seconds)
        startSound(settings)
        startVibration(settings)
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, seconds * 1000L)
        watchOtherDevices(req)
    }

    /**
     * Звонит на всех устройствах сразу; ответили на одном — гаснут остальные.
     * Пока идёт звонок, телефон спрашивает сервер, не ответили ли где-то ещё.
     * Без связи звонок просто звонит своим чередом.
     */
    private fun watchOtherDevices(req: RingRequest) {
        echo?.cancel()
        if (req.isTest || !UserManagerCompat.isUserUnlocked(this)) return
        val c = container()
        val account = c.account.current ?: return
        echo = scope.launch {
            delay(ECHO_FIRST_CHECK_MS)
            val known = runCatching { (c.repository.raw(req.itemId)?.rev ?: 0L) > 0L }.getOrDefault(false)
            while (isActive) {
                val state = runCatching {
                    c.api.ackState(account, req.itemId, Instant.ofEpochMilli(req.firedAt))
                }.getOrNull()
                if (state != null && state.answeredElsewhere(known)) {
                    // Сначала забрать с сервера сам ответ (закрытую задачу, перенос), потом замолчать.
                    c.sync.requestSync(0)
                    withContext(Dispatchers.Main) { answeredElsewhere(req) }
                    return@launch
                }
                delay(ECHO_INTERVAL_MS)
            }
        }
    }

    private fun answeredElsewhere(req: RingRequest) {
        if (_ringing.value?.itemId != req.itemId) return
        stopSound()
        _ringing.value = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        Notifications.cancel(this, req.itemId)
        stopSelf()
    }

    private fun onTimeout() {
        val req = _ringing.value
        stopSound()
        if (req != null && !req.isTest) Notifications.showSilent(this, req)
        _ringing.value = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopSound()
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        _ringing.value = null
        super.onDestroy()
    }

    private fun enterForeground(notification: Notification) {
        // На версиях до Android 10 ServiceCompat сам отбрасывает тип службы.
        ServiceCompat.startForeground(
            this,
            Notifications.RING_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }

    private fun placeholder(): Notification =
        NotificationCompat.Builder(this, Notifications.CH_SILENT)
            .setSmallIcon(R.drawable.ic_stat_flower)
            .setContentTitle(getString(R.string.app_name))
            .build()

    private fun startSound(settings: SettingsState) {
        if (settings.soundMode == SoundMode.VIBRATE_ONLY) return
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        requestFocus(attributes)

        // Своя мелодия → стандартный будильник → системный сигнал. До первой
        // разблокировки мелодии из памяти телефона недоступны, и тогда
        // выручает последний вариант: молчать звонок не должен.
        val candidates = buildList {
            if (settings.soundMode == SoundMode.CUSTOM) settings.soundUri?.let { add(Uri.parse(it)) }
            add(Settings.System.DEFAULT_ALARM_ALERT_URI)
        }
        for (uri in candidates) {
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(attributes)
                mp.setDataSource(this, uri)
                mp.isLooping = true
                mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
                volume = START_VOLUME
                mp.setVolume(volume, volume)
                mp.prepare()
                mp.start()
                player = mp
                handler.postDelayed(rampUp, RAMP_INTERVAL_MS)
                return
            } catch (e: Exception) {
                mp.release()
            }
        }
        tone = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME) }.getOrNull()
        handler.post(beep)
    }

    private fun startVibration(settings: SettingsState) {
        if (!settings.vibrate && settings.soundMode != SoundMode.VIBRATE_ONLY) return
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
        if (!v.hasVibrator()) return
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 700, 500, 700, 1500), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
        vibrator = v
    }

    private fun requestFocus(attributes: AudioAttributes) {
        val am = getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .build()
        runCatching { am.requestAudioFocus(request) }
        focus = request
    }

    private fun stopSound() {
        echo?.cancel()
        echo = null
        handler.removeCallbacks(rampUp)
        handler.removeCallbacks(beep)
        handler.removeCallbacks(timeout)
        player?.let { p -> runCatching { p.stop() }; p.release() }
        player = null
        tone?.release()
        tone = null
        vibrator?.cancel()
        vibrator = null
        focus?.let { f -> runCatching { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(f) } }
        focus = null
        wakeLock?.let { w -> if (w.isHeld) w.release() }
        wakeLock = null
    }

    private fun acquireWakeLock(seconds: Int) {
        val pm = getSystemService(PowerManager::class.java)
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "forgetmenot:ring")
        lock.setReferenceCounted(false)
        lock.acquire((seconds + 10) * 1000L)
        wakeLock = lock
    }

}
