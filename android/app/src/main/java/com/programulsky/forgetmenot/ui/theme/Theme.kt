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
import com.programulsky.forgetmenot.data.ThemeMode
import com.programulsky.forgetmenot.domain.Urgency

/** Цвета из макета «Экраны forgetmenot»: светлая и тёмная палитры. */
@Immutable
data class Palette(
    val paper: Color,
    val surface: Color,
    val surface2: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    val line: Color,
    val accent: Color,
    val accentSoft: Color,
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

val LightPalette = Palette(
    paper = Color(0xFFF2F5FA),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFE9EEF6),
    ink = Color(0xFF121926),
    ink2 = Color(0xFF4A5869),
    ink3 = Color(0xFF7E8B9D),
    line = Color(0xFFDCE3ED),
    accent = Color(0xFF2F5FC4),
    accentSoft = Color(0xFFDEE8FA),
    calm = Color(0xFF8FB4E8),
    soon = Color(0xFFD9A422),
    pressing = Color(0xFFD97A1E),
    burning = Color(0xFFC63B33),
    overdue = Color(0xFF8E2B25),
    ok = Color(0xFF2A8A5F),
)

val DarkPalette = Palette(
    paper = Color(0xFF0C111A),
    surface = Color(0xFF131B26),
    surface2 = Color(0xFF1A2431),
    ink = Color(0xFFE3E9F2),
    ink2 = Color(0xFFA0AEC2),
    ink3 = Color(0xFF74839A),
    line = Color(0xFF242F3D),
    accent = Color(0xFF77A5F2),
    accentSoft = Color(0xFF1A2943),
    calm = Color(0xFF5C86C9),
    soon = Color(0xFFE3B848),
    pressing = Color(0xFFE8923E),
    burning = Color(0xFFE4675C),
    overdue = Color(0xFFB4514A),
    ok = Color(0xFF4FB585),
)

val LocalPalette = staticCompositionLocalOf { LightPalette }

private fun schemeOf(p: Palette, dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = p.accent,
        onPrimary = if (dark) Color(0xFF0C111A) else Color.White,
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
fun ForgetMeNotTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val palette = if (dark) DarkPalette else LightPalette
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(colorScheme = schemeOf(palette, dark), content = content)
    }
}

/** Окно напоминания всегда тёмное. */
@Composable
fun AlarmTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPalette provides DarkPalette) {
        MaterialTheme(colorScheme = schemeOf(DarkPalette, dark = true), content = content)
    }
}
