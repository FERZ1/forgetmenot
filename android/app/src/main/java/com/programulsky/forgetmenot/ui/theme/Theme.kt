package com.programulsky.forgetmenot.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.programulsky.forgetmenot.data.DarkThemeId
import com.programulsky.forgetmenot.data.LightThemeId
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.data.ThemeMode
import com.programulsky.forgetmenot.domain.Urgency

/**
 * Палитра темы (0.10.0): общие с компьютером цвета — Palettes.kt генерируется из
 * tools/themes/themes.json. dark — тёмная ли тема; onAccent — текст на кнопке цвета акцента.
 */
@Immutable
data class Palette(
    val dark: Boolean,
    val paper: Color,
    val surface: Color,
    val surface2: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    val line: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val calm: Color,
    val soon: Color,
    val pressing: Color,
    val burning: Color,
    val overdue: Color,
    val ok: Color,
) {
    /** Цвет говорит только о времени; приоритет показан отдельной меткой. */
    fun urgency(level: Urgency): Color = when (level) {
        Urgency.NONE -> line
        Urgency.CALM -> calm
        Urgency.SOON -> soon
        Urgency.PRESSING -> pressing
        Urgency.BURNING -> burning
        Urgency.OVERDUE -> overdue
    }
}

/** Нынешние светлая и тёмная — «Классическая» и Original Blue (виджет берёт их цвета срочности). */
val LightPalette: Palette = lightPalette(LightThemeId.CLASSIC)
val DarkPalette: Palette = darkPalette(DarkThemeId.BLUE)

/** Палитра по настройкам: тёмная или светлая тема по режиму, свой цвет поверх. */
fun paletteFor(settings: SettingsState, systemDark: Boolean): Palette {
    val dark = when (settings.theme) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val base = if (dark) darkPalette(settings.darkTheme) else lightPalette(settings.lightTheme)
    return base.withAccent(settings.accent)
}

val LocalPalette = staticCompositionLocalOf { LightPalette }

private fun schemeOf(p: Palette): ColorScheme {
    val base = if (p.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.accentSoft,
        onPrimaryContainer = p.ink,
        secondary = p.ink2,
        onSecondary = p.surface,
        secondaryContainer = p.surface2,
        onSecondaryContainer = p.ink,
        background = p.paper,
        onBackground = p.ink,
        surface = p.paper,
        onSurface = p.ink,
        surfaceVariant = p.surface2,
        onSurfaceVariant = p.ink2,
        surfaceContainerLowest = p.surface,
        surfaceContainerLow = p.surface,
        surfaceContainer = p.surface,
        surfaceContainerHigh = p.surface2,
        surfaceContainerHighest = p.surface2,
        outline = p.ink3,
        outlineVariant = p.line,
        error = p.burning,
    )
}

@Composable
fun ForgetMeNotTheme(settings: SettingsState, content: @Composable () -> Unit) {
    val palette = paletteFor(settings, isSystemInDarkTheme())
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = schemeOf(palette), content = content)
    }
}

/** Окно напоминания всегда тёмное. */
@Composable
fun AlarmTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPalette provides DarkPalette) {
        MaterialTheme(colorScheme = schemeOf(DarkPalette), content = content)
    }
}
