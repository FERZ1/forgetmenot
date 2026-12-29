package com.programulsky.forgetmenot.data

import android.content.Context
import com.programulsky.forgetmenot.domain.QuietHours
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalTime

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Тёмная тема на выбор (0.10.0); ключи — как в tools/themes/themes.json. */
enum class DarkThemeId(val key: String) { BLUE("blue"), MINT("mint"), LAVENDER("lavender"), OLED("oled"), COFFEE("coffee") }

/** Светлая тема на выбор (0.10.0): нынешняя «Классическая» или Ivory. */
enum class LightThemeId(val key: String) { CLASSIC("classic"), IVORY("ivory") }

enum class SoundMode { DEFAULT, CUSTOM, VIBRATE_ONLY }

/**
 * Что открывается первым при запуске приложения (0.10.2) — своё у каждого
 * устройства. «Серверы», пока раздел скрыт, — «Сегодня».
 */
enum class StartScreen {
    TODAY,
    CALENDAR,
    NOTES,
    PAYMENTS,
    SERVERS,
    ;

    /** С чего начать на самом деле: [serversShown] — виден ли раздел «Серверы». */
    fun effective(serversShown: Boolean): StartScreen = if (this == SERVERS && !serversShown) TODAY else this
}

data class SettingsState(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** Темы для тёмного и светлого режима и свой акцентный цвет (RGB) — у каждого устройства свои. */
    val darkTheme: DarkThemeId = DarkThemeId.BLUE,
    val lightTheme: LightThemeId = LightThemeId.CLASSIC,
    val accent: Int? = null,
    val soundMode: SoundMode = SoundMode.DEFAULT,
    val soundUri: String? = null,
    val soundTitle: String? = null,
    val vibrate: Boolean = true,
    /** Сколько звонит срок и повтор; предупреждения заранее звонят короче. */
    val ringSeconds: Int = 60,
    val quiet: QuietHours = QuietHours.DEFAULT,
    /** Объяснение про разрешения показано при первой задаче со сроком. */
    val permissionsIntroShown: Boolean = false,
    /**
     * Раздел «Серверы» (этап 8). Выключен: кому не нужно, тот его не видит. Если
     * в учётной записи уже есть серверы, раздел виден и так (ServerRules.visible).
     */
    val servers: Boolean = false,
    /** Экран при запуске (0.10.2). */
    val startScreen: StartScreen = StartScreen.TODAY,
) {
    /** Предупреждение заранее — короткий сигнал, срок — полный звонок: это и есть эскалация. */
    fun ringSecondsFor(isDeadlineOrSnooze: Boolean): Int =
        if (isDeadlineOrSnooze) ringSeconds else minOf(ringSeconds, PRE_REMINDER_SECONDS)

    companion object {
        const val PRE_REMINDER_SECONDS = 20
        val RING_CHOICES = listOf(30, 60, 120, 300)
    }
}

/**
 * Настройки лежат в хранилище, доступном до первой разблокировки после
 * перезагрузки: звонку нужны мелодия, вибрация и тихие часы ещё до того,
 * как человек введёт PIN. Ничего личного здесь нет.
 */
class AppSettings(context: Context) {
    private val prefs = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(read())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    val current: SettingsState get() = _state.value

    @Synchronized
    fun update(transform: (SettingsState) -> SettingsState) {
        val next = transform(_state.value)
        write(next)
        _state.value = next
    }

    private fun read(): SettingsState {
        val defaults = SettingsState()
        return SettingsState(
            theme = enumOr(prefs.getString(KEY_THEME, null), defaults.theme),
            darkTheme = enumOr(prefs.getString(KEY_DARK_THEME, null), defaults.darkTheme),
            lightTheme = enumOr(prefs.getString(KEY_LIGHT_THEME, null), defaults.lightTheme),
            accent = if (prefs.contains(KEY_ACCENT)) prefs.getInt(KEY_ACCENT, 0) and 0xFFFFFF else null,
            soundMode = enumOr(prefs.getString(KEY_SOUND_MODE, null), defaults.soundMode),
            soundUri = prefs.getString(KEY_SOUND_URI, null),
            soundTitle = prefs.getString(KEY_SOUND_TITLE, null),
            vibrate = prefs.getBoolean(KEY_VIBRATE, defaults.vibrate),
            ringSeconds = prefs.getInt(KEY_RING_SECONDS, defaults.ringSeconds),
            quiet = QuietHours(
                enabled = prefs.getBoolean(KEY_QUIET_ENABLED, defaults.quiet.enabled),
                from = minutesToTime(prefs.getInt(KEY_QUIET_FROM, timeToMinutes(defaults.quiet.from))),
                to = minutesToTime(prefs.getInt(KEY_QUIET_TO, timeToMinutes(defaults.quiet.to))),
            ),
            permissionsIntroShown = prefs.getBoolean(KEY_INTRO, defaults.permissionsIntroShown),
            servers = prefs.getBoolean(KEY_SERVERS, defaults.servers),
            startScreen = enumOr(prefs.getString(KEY_START_SCREEN, null), defaults.startScreen),
        )
    }

    private fun write(s: SettingsState) {
        val edit = prefs.edit()
        if (s.accent == null) edit.remove(KEY_ACCENT) else edit.putInt(KEY_ACCENT, s.accent and 0xFFFFFF)
        edit
            .putString(KEY_THEME, s.theme.name)
            .putString(KEY_DARK_THEME, s.darkTheme.name)
            .putString(KEY_LIGHT_THEME, s.lightTheme.name)
            .putString(KEY_SOUND_MODE, s.soundMode.name)
            .putString(KEY_SOUND_URI, s.soundUri)
            .putString(KEY_SOUND_TITLE, s.soundTitle)
            .putBoolean(KEY_VIBRATE, s.vibrate)
            .putInt(KEY_RING_SECONDS, s.ringSeconds)
            .putBoolean(KEY_QUIET_ENABLED, s.quiet.enabled)
            .putInt(KEY_QUIET_FROM, timeToMinutes(s.quiet.from))
            .putInt(KEY_QUIET_TO, timeToMinutes(s.quiet.to))
            .putBoolean(KEY_INTRO, s.permissionsIntroShown)
            .putBoolean(KEY_SERVERS, s.servers)
            .putString(KEY_START_SCREEN, s.startScreen.name)
            .apply()
    }

    private companion object {
        const val KEY_THEME = "theme"
        const val KEY_DARK_THEME = "dark_theme"
        const val KEY_LIGHT_THEME = "light_theme"
        const val KEY_ACCENT = "accent"
        const val KEY_SOUND_MODE = "sound_mode"
        const val KEY_SOUND_URI = "sound_uri"
        const val KEY_SOUND_TITLE = "sound_title"
        const val KEY_VIBRATE = "vibrate"
        const val KEY_RING_SECONDS = "ring_seconds"
        const val KEY_QUIET_ENABLED = "quiet_enabled"
        const val KEY_QUIET_FROM = "quiet_from"
        const val KEY_QUIET_TO = "quiet_to"
        const val KEY_INTRO = "permissions_intro_shown"
        const val KEY_SERVERS = "servers_section"
        const val KEY_START_SCREEN = "start_screen"

        inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
            enumValues<T>().firstOrNull { it.name == name } ?: fallback

        fun timeToMinutes(t: LocalTime): Int = t.hour * 60 + t.minute

        fun minutesToTime(m: Int): LocalTime = LocalTime.of((m / 60).coerceIn(0, 23), (m % 60).coerceIn(0, 59))
    }
}
