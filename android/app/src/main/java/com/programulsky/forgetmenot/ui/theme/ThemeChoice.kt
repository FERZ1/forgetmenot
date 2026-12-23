package com.programulsky.forgetmenot.ui.theme

import com.programulsky.forgetmenot.data.DarkThemeId
import com.programulsky.forgetmenot.data.LightThemeId
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.data.ThemeMode

/**
 * Карточка темы в настройках: на экране, запасная (выбрана для другого
 * оформления системы в режиме «Как в системе» — включится сама) или не выделена.
 */
enum class ThemeCardState { ACTIVE, STANDBY, NONE }

/**
 * Выбор темы нажатием (0.10.1) — те же правила, что на компьютере
 * (windows/src/lib/themes.ts, pickTheme и themeCardState).
 */
object ThemeChoice {
    /** Тёмная ли тема сейчас на экране. */
    fun isDark(mode: ThemeMode, systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    /**
     * Нажали тёмную тему: она включается сразу. Если на экране светлая — режим
     * становится «Тёмная»; «Как в системе» остаётся, если система и так тёмная.
     */
    fun pickDark(s: SettingsState, id: DarkThemeId, systemDark: Boolean): SettingsState =
        s.copy(darkTheme = id, theme = if (isDark(s.theme, systemDark)) s.theme else ThemeMode.DARK)

    /** То же для светлой темы. */
    fun pickLight(s: SettingsState, id: LightThemeId, systemDark: Boolean): SettingsState =
        s.copy(lightTheme = id, theme = if (!isDark(s.theme, systemDark)) s.theme else ThemeMode.LIGHT)

    /** Как выделить карточку: [dark] — тёмная ли это тема, [chosen] — выбрана ли она в своём семействе. */
    fun cardState(s: SettingsState, dark: Boolean, chosen: Boolean, systemDark: Boolean): ThemeCardState = when {
        !chosen -> ThemeCardState.NONE
        isDark(s.theme, systemDark) == dark -> ThemeCardState.ACTIVE
        s.theme == ThemeMode.SYSTEM -> ThemeCardState.STANDBY
        else -> ThemeCardState.NONE
    }
}
