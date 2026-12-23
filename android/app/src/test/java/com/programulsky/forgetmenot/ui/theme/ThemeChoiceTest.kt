package com.programulsky.forgetmenot.ui.theme

import com.programulsky.forgetmenot.data.DarkThemeId
import com.programulsky.forgetmenot.data.LightThemeId
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.data.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** Выбор темы нажатием (0.10.1). Те же случаи — у компьютера (windows/src/lib/themes.test.ts). */
class ThemeChoiceTest {
    private val dark = SettingsState(theme = ThemeMode.DARK, darkTheme = DarkThemeId.MINT, lightTheme = LightThemeId.IVORY)
    private val system = dark.copy(theme = ThemeMode.SYSTEM)

    @Test
    fun otherFamilyIsSwitchedOnRightAway() {
        val light = ThemeChoice.pickLight(dark, LightThemeId.CLASSIC, systemDark = false)
        assertEquals(ThemeMode.LIGHT, light.theme)
        assertEquals(LightThemeId.CLASSIC, light.lightTheme)
        val back = ThemeChoice.pickDark(dark.copy(theme = ThemeMode.LIGHT), DarkThemeId.OLED, systemDark = false)
        assertEquals(ThemeMode.DARK, back.theme)
        assertEquals(DarkThemeId.OLED, back.darkTheme)
    }

    @Test
    fun sameFamilyKeepsTheMode() {
        assertEquals(dark.copy(darkTheme = DarkThemeId.COFFEE), ThemeChoice.pickDark(dark, DarkThemeId.COFFEE, systemDark = false))
        // «Как в системе» при тёмной системе: тёмная тема и так на экране.
        assertEquals(system.copy(darkTheme = DarkThemeId.LAVENDER), ThemeChoice.pickDark(system, DarkThemeId.LAVENDER, systemDark = true))
        // А светлая при тёмной системе включится, только если уйти из «Как в системе».
        assertEquals(
            system.copy(lightTheme = LightThemeId.CLASSIC, theme = ThemeMode.LIGHT),
            ThemeChoice.pickLight(system, LightThemeId.CLASSIC, systemDark = true),
        )
        assertEquals(system.copy(lightTheme = LightThemeId.CLASSIC), ThemeChoice.pickLight(system, LightThemeId.CLASSIC, systemDark = false))
    }

    @Test
    fun activeIsHighlightedAndInSystemModeAlsoTheStandby() {
        assertEquals(ThemeCardState.ACTIVE, ThemeChoice.cardState(dark, dark = true, chosen = true, systemDark = false))
        assertEquals(ThemeCardState.NONE, ThemeChoice.cardState(dark, dark = false, chosen = true, systemDark = false))
        assertEquals(ThemeCardState.NONE, ThemeChoice.cardState(dark, dark = true, chosen = false, systemDark = false))
        assertEquals(ThemeCardState.ACTIVE, ThemeChoice.cardState(system, dark = true, chosen = true, systemDark = true))
        assertEquals(ThemeCardState.STANDBY, ThemeChoice.cardState(system, dark = false, chosen = true, systemDark = true))
        assertEquals(ThemeCardState.ACTIVE, ThemeChoice.cardState(system, dark = false, chosen = true, systemDark = false))
        assertEquals(ThemeCardState.STANDBY, ThemeChoice.cardState(system, dark = true, chosen = true, systemDark = false))
    }

    @Test
    fun modeDecidesWhatIsOnScreen() {
        // По этому же правилу paletteFor выбирает палитру; Compose-цвета здесь не трогаем.
        assertEquals(true, ThemeChoice.isDark(ThemeMode.SYSTEM, systemDark = true))
        assertEquals(false, ThemeChoice.isDark(ThemeMode.SYSTEM, systemDark = false))
        assertEquals(true, ThemeChoice.isDark(ThemeMode.DARK, systemDark = false))
        assertEquals(false, ThemeChoice.isDark(ThemeMode.LIGHT, systemDark = true))
    }
}
