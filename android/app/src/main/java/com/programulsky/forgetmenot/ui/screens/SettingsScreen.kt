package com.programulsky.forgetmenot.ui.screens

import android.Manifest
import android.app.Activity
import android.app.LocaleManager
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.BuildConfig
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.alarm.AlarmActivity
import com.programulsky.forgetmenot.alarm.RingRequest
import com.programulsky.forgetmenot.alarm.RingService
import com.programulsky.forgetmenot.data.AccountState
import com.programulsky.forgetmenot.data.DarkThemeId
import com.programulsky.forgetmenot.data.LightThemeId
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.data.SoundMode
import com.programulsky.forgetmenot.data.StartScreen
import com.programulsky.forgetmenot.data.ThemeMode
import com.programulsky.forgetmenot.domain.AiProvider
import com.programulsky.forgetmenot.domain.AiProviderChange
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.AiState
import com.programulsky.forgetmenot.domain.FireKind
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.ServerRules
import com.programulsky.forgetmenot.domain.UpdateRules
import com.programulsky.forgetmenot.sync.FeedState
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.sync.TelegramSettings
import com.programulsky.forgetmenot.sync.TelegramState
import com.programulsky.forgetmenot.ui.Check
import com.programulsky.forgetmenot.ui.CheckState
import com.programulsky.forgetmenot.ui.FeedProblem
import com.programulsky.forgetmenot.ui.FeedResult
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.Permissions
import com.programulsky.forgetmenot.ui.components.Chip
import com.programulsky.forgetmenot.ui.components.FmnIcons
import com.programulsky.forgetmenot.ui.components.UpdateSettings
import com.programulsky.forgetmenot.ui.components.serverHost
import com.programulsky.forgetmenot.ui.components.syncStatusText
import com.programulsky.forgetmenot.ui.rememberResumeTick
import com.programulsky.forgetmenot.ui.theme.ACCENT_PRESETS
import com.programulsky.forgetmenot.ui.theme.Accent
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import com.programulsky.forgetmenot.ui.theme.Palette
import com.programulsky.forgetmenot.ui.theme.ThemeCardState
import com.programulsky.forgetmenot.ui.theme.ThemeChoice
import com.programulsky.forgetmenot.ui.theme.colorOf
import com.programulsky.forgetmenot.ui.theme.darkPalette
import com.programulsky.forgetmenot.ui.theme.lightPalette
import com.programulsky.forgetmenot.ui.theme.rgb
import com.programulsky.forgetmenot.ui.theme.withAccent
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.launch

/** Разделы настроек (0.10.0): у каждого — своя страница. */
enum class SettingsPage(val key: String, val needsAccount: Boolean = false) {
    GENERAL("general"),
    LOOK("look"),
    NOTIFY("notify"),
    AI("ai", needsAccount = true),
    TELEGRAM("telegram", needsAccount = true),
    SYNC("sync"),
    INTEGRATIONS("integrations", needsAccount = true),
    ABOUT("about"),
    ;

    companion object {
        fun of(key: String?): SettingsPage? = entries.firstOrNull { it.key == key }
    }
}

private val DARK_NAMES = mapOf(
    DarkThemeId.BLUE to R.string.theme_blue,
    DarkThemeId.MINT to R.string.theme_mint,
    DarkThemeId.LAVENDER to R.string.theme_lavender,
    DarkThemeId.OLED to R.string.theme_oled,
    DarkThemeId.COFFEE to R.string.theme_coffee,
)
private val LIGHT_NAMES = mapOf(LightThemeId.CLASSIC to R.string.theme_classic, LightThemeId.IVORY to R.string.theme_ivory)

/** «Как в системе · Graphite Mint / Ivory · свой». */
private fun lookHint(context: Context, s: SettingsState): String {
    val dark = context.getString(DARK_NAMES.getValue(s.darkTheme))
    val light = context.getString(LIGHT_NAMES.getValue(s.lightTheme))
    val mode = context.getString(
        when (s.theme) {
            ThemeMode.SYSTEM -> R.string.theme_system
            ThemeMode.LIGHT -> R.string.theme_light
            ThemeMode.DARK -> R.string.theme_dark
        },
    )
    val themes = when (s.theme) {
        ThemeMode.DARK -> dark
        ThemeMode.LIGHT -> light
        ThemeMode.SYSTEM -> "$dark / $light"
    }
    return listOfNotNull(mode, themes, if (s.accent != null) context.getString(R.string.accent_own).lowercase() else null).joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, nav: Navigator, page: SettingsPage? = null) {
    val account by vm.account.collectAsStateWithLifecycle()
    val title = page?.let { stringResource(pageTitle(it)) } ?: stringResource(R.string.nav_settings)
    val locked = page != null && page.needsAccount && account == null
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            when {
                page == null -> SettingsIndex(vm, nav)
                locked -> {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.settings_needs_account), style = MaterialTheme.typography.bodyMedium, color = LocalPalette.current.ink2)
                }
                page == SettingsPage.GENERAL -> GeneralPage(vm)
                page == SettingsPage.LOOK -> LookPage(vm)
                page == SettingsPage.NOTIFY -> NotifyPage(vm)
                page == SettingsPage.AI -> AiSection(vm)
                page == SettingsPage.TELEGRAM -> TelegramSection(vm)
                page == SettingsPage.SYNC -> SyncPage(vm, nav)
                page == SettingsPage.INTEGRATIONS -> {
                    SettingsSection(stringResource(R.string.feed_title))
                    FeedSection(vm)
                }
                else -> AboutPage(vm)
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

private fun pageTitle(page: SettingsPage): Int = when (page) {
    SettingsPage.GENERAL -> R.string.settings_general
    SettingsPage.LOOK -> R.string.settings_appearance
    SettingsPage.NOTIFY -> R.string.settings_notifications
    SettingsPage.AI -> R.string.ai_settings
    SettingsPage.TELEGRAM -> R.string.tg_title
    SettingsPage.SYNC -> R.string.settings_sync
    SettingsPage.INTEGRATIONS -> R.string.settings_integrations
    SettingsPage.ABOUT -> R.string.settings_about
}

private fun pageIcon(page: SettingsPage): ImageVector = when (page) {
    SettingsPage.GENERAL -> Icons.Filled.Settings
    SettingsPage.LOOK -> FmnIcons.Palette
    SettingsPage.NOTIFY -> Icons.Filled.Notifications
    SettingsPage.AI -> FmnIcons.Sparkle
    SettingsPage.TELEGRAM -> Icons.AutoMirrored.Filled.Send
    SettingsPage.SYNC -> FmnIcons.Cloud
    SettingsPage.INTEGRATIONS -> FmnIcons.Link
    SettingsPage.ABOUT -> Icons.Filled.Info
}

@Composable
private fun SettingsIndex(vm: MainViewModel, nav: Navigator) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    Spacer(Modifier.height(8.dp))
    for (page in SettingsPage.entries) {
        val locked = page.needsAccount && account == null
        val hint = when {
            locked -> stringResource(R.string.settings_needs_account)
            page == SettingsPage.GENERAL -> stringResource(R.string.settings_general_hint)
            page == SettingsPage.LOOK -> lookHint(context, settings)
            page == SettingsPage.NOTIFY -> stringResource(R.string.settings_notifications_hint)
            page == SettingsPage.AI -> stringResource(R.string.settings_ai_hint)
            page == SettingsPage.TELEGRAM -> stringResource(R.string.settings_tg_hint)
            page == SettingsPage.SYNC -> account?.let { stringResource(R.string.account_connected, it.login, serverHost(it.server)) }
                ?: stringResource(R.string.sync_not_connected)
            page == SettingsPage.INTEGRATIONS -> stringResource(R.string.settings_integrations_hint)
            else -> listOfNotNull(
                stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                update.release?.takeIf { UpdateRules.bannerVisible(update) }?.let { stringResource(R.string.update_available, it.version) },
            ).joinToString(" · ")
        }
        SettingsEntry(pageIcon(page), stringResource(pageTitle(page)), hint, locked) {
            nav.settings(if (locked) SettingsPage.SYNC else page)
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingsEntry(icon: ImageVector, title: String, hint: String, locked: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, p.line, shape)
            .background(p.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (locked) p.surface2 else p.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (locked) p.ink3 else p.accent, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = p.ink, fontWeight = FontWeight.SemiBold)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = p.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = p.ink3)
    }
}

/** Подписи экранов при запуске — те же, что у разделов. */
private fun startLabel(screen: StartScreen): Int = when (screen) {
    StartScreen.TODAY -> R.string.nav_today
    StartScreen.CALENDAR -> R.string.calendar
    StartScreen.NOTES -> R.string.nav_notes
    StartScreen.PAYMENTS -> R.string.payments_title
    StartScreen.SERVERS -> R.string.servers_title
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeneralPage(vm: MainViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val hasServers = items.orEmpty().any(ServerRules::isServer)
    val p = LocalPalette.current
    // ——— Экран при запуске (0.10.2): «Серверы» — только пока раздел виден
    val serversShown = ServerRules.visible(settings.servers, items.orEmpty())
    SettingsSection(stringResource(R.string.start_screen))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (screen in StartScreen.entries) {
            if (screen == StartScreen.SERVERS && !serversShown) continue
            Chip(
                stringResource(startLabel(screen)),
                selected = settings.startScreen.effective(serversShown) == screen,
                onClick = { vm.updateSettings { it.copy(startScreen = screen) } },
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(stringResource(R.string.start_screen_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)

    // ——— Разделы: серверы (этап 8) — кому не нужно, тот их не видит
    SettingsSection(stringResource(R.string.settings_sections))
    SwitchRow(
        stringResource(R.string.servers_setting),
        checked = settings.servers || hasServers,
        // Пока серверы есть, раздел виден и так — выключить его нельзя.
        enabled = !hasServers,
    ) { on -> vm.updateSettings { it.copy(servers = on) } }
    Text(
        stringResource(if (hasServers) R.string.servers_setting_kept else R.string.servers_setting_hint),
        style = MaterialTheme.typography.bodySmall,
        color = p.ink2,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Spacer(Modifier.height(16.dp))
        LanguagePicker()
    }
}

/**
 * Карточка темы: фон, строка и акцент — как они будут выглядеть, со своим цветом
 * поверх. На экране — рамка цвета акцента; запасная («Как в системе») — серая
 * рамка и подпись, когда она включится.
 */
@Composable
private fun ThemeCard(
    palette: Palette,
    name: String,
    state: ThemeCardState,
    note: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    val (width, color) = when (state) {
        ThemeCardState.ACTIVE -> 2.dp to p.accent
        ThemeCardState.STANDBY -> 1.5.dp to p.ink3
        ThemeCardState.NONE -> 1.dp to p.line
    }
    Column(
        modifier
            .clip(shape)
            .border(width, color, shape)
            .background(p.surface)
            .clickable(onClick = onClick)
            .padding(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(palette.paper)
                .border(1.dp, palette.line, RoundedCornerShape(8.dp))
                .padding(8.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth(0.72f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.surface)
                    .padding(7.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(palette.ink))
                Box(Modifier.fillMaxWidth(0.6f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(palette.ink3))
            }
            Box(Modifier.align(Alignment.BottomEnd).size(16.dp).clip(CircleShape).background(palette.accent))
        }
        Spacer(Modifier.height(6.dp))
        Text(name, style = MaterialTheme.typography.labelLarge, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (note != null) {
            Text(note, style = MaterialTheme.typography.labelSmall, color = p.ink3, maxLines = 2)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LookPage(vm: MainViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val p = LocalPalette.current
    val modes = listOf(ThemeMode.SYSTEM to R.string.theme_system, ThemeMode.LIGHT to R.string.theme_light, ThemeMode.DARK to R.string.theme_dark)

    SettingsSection(stringResource(R.string.look_mode))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((mode, label) in modes) {
            Chip(stringResource(label), selected = settings.theme == mode, onClick = { vm.updateSettings { it.copy(theme = mode) } })
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(stringResource(R.string.theme_mode_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)

    // Нажатие сразу включает тему (0.10.1): если на экране светлая — режим станет «Тёмная».
    val systemDark = isSystemInDarkTheme()
    SettingsSection(stringResource(R.string.theme_dark_title))
    ThemeGrid(
        DarkThemeId.entries.map { id ->
            ThemeTile(
                darkPalette(id).withAccent(settings.accent),
                stringResource(DARK_NAMES.getValue(id)),
                ThemeChoice.cardState(settings, dark = true, chosen = settings.darkTheme == id, systemDark = systemDark),
                stringResource(R.string.theme_standby_dark),
            ) { vm.updateSettings { ThemeChoice.pickDark(it, id, systemDark) } }
        },
    )

    SettingsSection(stringResource(R.string.theme_light_title))
    ThemeGrid(
        LightThemeId.entries.map { id ->
            ThemeTile(
                lightPalette(id).withAccent(settings.accent),
                stringResource(LIGHT_NAMES.getValue(id)),
                ThemeChoice.cardState(settings, dark = false, chosen = settings.lightTheme == id, systemDark = systemDark),
                stringResource(R.string.theme_standby_light),
            ) { vm.updateSettings { ThemeChoice.pickLight(it, id, systemDark) } }
        },
    )

    SettingsSection(stringResource(R.string.accent_title))
    AccentPicker(settings.accent) { accent -> vm.updateSettings { it.copy(accent = accent) } }
    Spacer(Modifier.height(10.dp))
    Text(stringResource(R.string.look_device_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
}

/** Карточка темы для сетки: как выглядит, название, выделение, подпись запасной и нажатие. */
private class ThemeTile(
    val palette: Palette,
    val name: String,
    val state: ThemeCardState,
    val standbyNote: String,
    val onClick: () -> Unit,
)

/** Карточки тем по три в ряд. */
@Composable
private fun ThemeGrid(tiles: List<ThemeTile>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in tiles.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (tile in row) {
                    ThemeCard(
                        tile.palette,
                        tile.name,
                        tile.state,
                        note = tile.standbyNote.takeIf { tile.state == ThemeCardState.STANDBY },
                        onClick = tile.onClick,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccentPicker(accent: Int?, onChange: (Int?) -> Unit) {
    val p = LocalPalette.current
    var own by rememberSaveable { mutableStateOf(accent != null) }
    var text by rememberSaveable(accent) { mutableStateOf(accent?.let(Accent::hex) ?: "") }
    var bad by rememberSaveable { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(stringResource(R.string.accent_theme), selected = !own, onClick = {
            own = false
            onChange(null)
        })
        Chip(stringResource(R.string.accent_own), selected = own, onClick = {
            own = true
            if (accent == null) onChange(ACCENT_PRESETS.first())
        })
    }
    if (!own) return
    Spacer(Modifier.height(12.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (preset in ACCENT_PRESETS) {
            val selected = accent == preset
            Box(
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .border(if (selected) 3.dp else 1.dp, if (selected) p.ink else p.line, CircleShape)
                    .padding(if (selected) 4.dp else 0.dp)
                    .clip(CircleShape)
                    .background(colorOf(preset))
                    .clickable { onChange(preset) },
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it.take(9)
            bad = false
            Accent.parse(text)?.let(onChange)
        },
        label = { Text(stringResource(R.string.accent_hex)) },
        singleLine = true,
        isError = bad,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(4.dp))
    val current = LocalPalette.current
    val adjusted = accent != null && current.accent.rgb() != accent
    Text(
        stringResource(if (adjusted) R.string.accent_adjusted else R.string.accent_hex_hint),
        style = MaterialTheme.typography.bodySmall,
        color = p.ink2,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotifyPage(vm: MainViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val p = LocalPalette.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val uri = IntentCompat.getParcelableExtra(data, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            if (uri != null) {
                val title = runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull()
                vm.updateSettings { it.copy(soundMode = SoundMode.CUSTOM, soundUri = uri.toString(), soundTitle = title) }
            }
        }
    }

    // ——— Звонок
    SettingsSection(stringResource(R.string.settings_ring))
    SoundOption(stringResource(R.string.sound_default), settings.soundMode == SoundMode.DEFAULT) {
        vm.updateSettings { it.copy(soundMode = SoundMode.DEFAULT) }
    }
    SoundOption(
        if (settings.soundMode == SoundMode.CUSTOM && settings.soundTitle != null) {
            stringResource(R.string.sound_custom_named, settings.soundTitle.orEmpty())
        } else {
            stringResource(R.string.sound_custom)
        },
        settings.soundMode == SoundMode.CUSTOM,
    ) { openRingtonePicker(context, settings) { picker.launch(it) } }
    SoundOption(stringResource(R.string.sound_vibrate_only), settings.soundMode == SoundMode.VIBRATE_ONLY) {
        vm.updateSettings { it.copy(soundMode = SoundMode.VIBRATE_ONLY) }
    }
    SwitchRow(
        stringResource(R.string.vibrate),
        checked = settings.vibrate || settings.soundMode == SoundMode.VIBRATE_ONLY,
        enabled = settings.soundMode != SoundMode.VIBRATE_ONLY,
    ) { on -> vm.updateSettings { it.copy(vibrate = on) } }

    Spacer(Modifier.height(10.dp))
    Text(stringResource(R.string.ring_duration), style = MaterialTheme.typography.bodyLarge, color = p.ink)
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (seconds in SettingsState.RING_CHOICES) {
            Chip(
                durationLabel(context, seconds),
                selected = settings.ringSeconds == seconds,
                onClick = { vm.updateSettings { it.copy(ringSeconds = seconds) } },
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        stringResource(R.string.ring_duration_hint, SettingsState.PRE_REMINDER_SECONDS),
        style = MaterialTheme.typography.bodySmall,
        color = p.ink2,
    )
    Spacer(Modifier.height(12.dp))
    OutlinedButton(onClick = { testRing(context) }) { Text(stringResource(R.string.ring_test)) }

    // ——— Тихие часы
    SettingsSection(stringResource(R.string.settings_quiet))
    SwitchRow(stringResource(R.string.quiet_enabled), checked = settings.quiet.enabled) { on ->
        vm.updateSettings { it.copy(quiet = it.quiet.copy(enabled = on)) }
    }
    if (settings.quiet.enabled) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.quiet_from), color = p.ink2)
            Chip(Format.time(settings.quiet.from), selected = false, onClick = {
                pickTime(context, settings.quiet.from) { t -> vm.updateSettings { it.copy(quiet = it.quiet.copy(from = t)) } }
            })
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.quiet_to), color = p.ink2)
            Chip(Format.time(settings.quiet.to), selected = false, onClick = {
                pickTime(context, settings.quiet.to) { t -> vm.updateSettings { it.copy(quiet = it.quiet.copy(to = t)) } }
            })
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(stringResource(R.string.quiet_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
    if (account != null) {
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.quiet_shared), style = MaterialTheme.typography.bodySmall, color = p.ink2)
    }

    // ——— Разрешения
    SettingsSection(stringResource(R.string.settings_permissions))
    PermissionsPanel()
}

@Composable
private fun SyncPage(vm: MainViewModel, nav: Navigator) {
    val account by vm.account.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    Spacer(Modifier.height(12.dp))
    SyncRow(account, syncStatus, now, onClick = { nav.account() })
}

@Composable
private fun AboutPage(vm: MainViewModel) {
    val update by vm.update.collectAsStateWithLifecycle()
    val resumeTick = rememberResumeTick()
    LaunchedEffect(resumeTick) { vm.updateResumed() }
    val context = LocalContext.current
    val p = LocalPalette.current
    Spacer(Modifier.height(12.dp))
    Text(
        stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
        style = MaterialTheme.typography.bodyMedium,
        color = p.ink2,
    )
    // Обновление по кнопке (0.9.0).
    UpdateSettings(
        update,
        onCheck = { vm.checkUpdate() },
        onInstall = { vm.installUpdate() },
        onPermission = { runCatching { context.startActivity(vm.updatePermissionIntent()) } },
    )
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.about_timezone), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
    Spacer(Modifier.height(4.dp))
    Text(stringResource(R.string.about_offline), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
}

/** Подпись момента для ленты: «17 дек, 12:00». */
private fun feedMoment(context: Context, at: Instant): String =
    "${Format.shortDate(context, Lists.localDate(at))}, ${Format.time(at)}"

private fun feedProblemText(context: Context, problem: FeedProblem): String = context.getString(
    when (problem) {
        FeedProblem.NEEDS_SERVER -> R.string.feed_needs_server
        FeedProblem.OFFLINE -> R.string.feed_offline
        FeedProblem.FAILED -> R.string.feed_failed
    },
)

/** Объяснение сервера, если он его дал, иначе — общая причина. */
private fun aiProblemText(context: Context, result: FeedResult<*>): String? =
    result.detail ?: result.problem?.let {
        if (it == FeedProblem.NEEDS_SERVER) context.getString(R.string.ai_needs_server) else feedProblemText(context, it)
    }

/**
 * ИИ (этап 7): модель по умолчанию и модели — свой сервер и облачные. Ключ
 * уходит на сервер один раз и обратно не приходит.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiSection(vm: MainViewModel) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<AiState?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val result = vm.aiState()
        if (result.value != null) state = result.value
        problem = aiProblemText(context, result)
    }

    val current = state
    when {
        current == null -> problem?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = p.burning)
        }
        !current.enabled ->
            Text(stringResource(R.string.ai_disabled), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
        else -> {
            Text(stringResource(R.string.ai_intro), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.ai_default_model), style = MaterialTheme.typography.bodyLarge, color = p.ink)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (id in AiRules.choosable(current, current.defaultProvider)) {
                    Chip(AiRules.title(current, id), selected = current.defaultProvider == id, onClick = {
                        if (current.defaultProvider != id) {
                            scope.launch {
                                val result = vm.aiDefault(id)
                                if (result.value != null) state = result.value
                                problem = aiProblemText(context, result)
                            }
                        }
                    })
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.ai_per_hour, current.perHour), style = MaterialTheme.typography.bodySmall, color = p.ink2)
            for (provider in current.providers) {
                Spacer(Modifier.height(8.dp))
                AiProviderRow(
                    vm = vm,
                    provider = provider,
                    open = open == provider.id,
                    onToggle = { open = if (open == provider.id) null else provider.id },
                    onState = { state = it },
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.ai_cloud_privacy), style = MaterialTheme.typography.bodySmall, color = p.ink2)
            problem?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = p.burning)
            }
        }
    }
}

/** Модель в настройках: название и адрес (у своего сервера), модель, ключ; «Сохранить», «Проверить». */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiProviderRow(
    vm: MainViewModel,
    provider: AiProvider,
    open: Boolean,
    onToggle: () -> Unit,
    onState: (AiState) -> Unit,
) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    // Сохранили — поля берут то, что принял сервер.
    var title by remember(provider.title) { mutableStateOf(provider.title) }
    var baseUrl by remember(provider.baseUrl) { mutableStateOf(provider.baseUrl) }
    var model by remember(provider.model) { mutableStateOf(provider.model) }
    // Ключ — только в памяти экрана, не в сохраняемом состоянии; свернули строку — забыли.
    var key by remember(open) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val change = AiProviderChange(
        title = title.trim().takeIf { provider.custom && it != provider.title },
        baseUrl = baseUrl.trim().takeIf { provider.custom && it != provider.baseUrl },
        model = model.trim().takeIf { it != provider.model },
        key = key.trim().ifEmpty { null },
    )

    suspend fun save(what: AiProviderChange): Boolean {
        busy = true
        note = null
        val result = vm.aiProvider(provider.id, what)
        busy = false
        val next = result.value
        if (next == null) {
            note = false to (aiProblemText(context, result) ?: context.getString(R.string.ai_save_bad))
            return false
        }
        onState(next)
        key = ""
        note = true to context.getString(R.string.ai_saved)
        return true
    }

    fun check() {
        scope.launch {
            if (!change.isEmpty && !save(change)) return@launch
            busy = true
            note = true to context.getString(R.string.ai_checking)
            val result = vm.aiTest(provider.id)
            busy = false
            val test = result.value
            note = when {
                test == null -> false to (aiProblemText(context, result) ?: context.getString(R.string.feed_failed))
                test.ok -> true to context.getString(
                    R.string.ai_check_ok,
                    test.model ?: provider.model,
                    AiRules.seconds(test.ms ?: 0L, context.resources.configuration.locales[0].language == "ru"),
                )
                else -> false to context.getString(R.string.ai_check_fail, test.error ?: context.getString(R.string.ai_status_failed))
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.surface),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(provider.title, style = MaterialTheme.typography.bodyLarge, color = p.ink, modifier = Modifier.weight(1f))
            Text(
                stringResource(
                    when {
                        provider.ready -> R.string.ai_ready
                        provider.custom -> R.string.ai_not_set
                        else -> R.string.ai_no_key
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
                color = if (provider.ready) p.ok else p.ink2,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (provider.ready) p.ok.copy(alpha = 0.14f) else p.surface2)
                    .padding(horizontal = 9.dp, vertical = 2.dp),
            )
            Text(if (open) "▴" else "▾", color = p.ink3, modifier = Modifier.padding(start = 10.dp))
        }
        if (open) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                if (provider.custom) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(40) },
                        label = { Text(stringResource(R.string.ai_name)) },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it.take(300) },
                        label = { Text(stringResource(R.string.ai_address)) },
                        placeholder = { Text("https://ai.example.com/v1") },
                        supportingText = { Text(stringResource(R.string.ai_address_hint)) },
                        singleLine = true,
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                }
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it.take(100) },
                    label = { Text(stringResource(R.string.ai_model)) },
                    supportingText = {
                        Text(stringResource(if (provider.custom) R.string.ai_model_hint else R.string.ai_model_cloud_hint))
                    },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.take(500) },
                    label = { Text(stringResource(R.string.ai_key)) },
                    placeholder = { Text(if (provider.keySet) "••••••••••••" else stringResource(R.string.ai_key_placeholder)) },
                    supportingText = if (provider.keySet) {
                        { Text(stringResource(R.string.ai_key_set)) }
                    } else if (provider.custom) {
                        { Text(stringResource(R.string.ai_key_optional)) }
                    } else {
                        null
                    },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (provider.id == "glm") {
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.ai_glm_note), style = MaterialTheme.typography.bodySmall, color = p.ink2)
                }
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = { scope.launch { save(change) } }, enabled = !busy && !change.isEmpty) {
                        Text(stringResource(R.string.action_save))
                    }
                    OutlinedButton(onClick = { check() }, enabled = !busy) { Text(stringResource(R.string.ai_check)) }
                    if (provider.keySet) {
                        TextButton(onClick = { scope.launch { save(AiProviderChange(key = "")) } }, enabled = !busy) {
                            Text(stringResource(R.string.ai_remove_key), color = p.burning)
                        }
                    }
                }
                note?.let { (ok, text) ->
                    Spacer(Modifier.height(6.dp))
                    Text(text, style = MaterialTheme.typography.bodySmall, color = if (ok) p.ok else p.burning)
                }
            }
        }
    }
}

/**
 * Telegram (этап 6): привязка одноразовой ссылкой и что присылать. Ссылку
 * открывает Telegram — там «Запустить»; пока ждём, экран заглядывает на сервер.
 */
@Composable
private fun TelegramSection(vm: MainViewModel) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val ai by vm.ai.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshAi() }
    var state by remember { mutableStateOf<TelegramState?>(null) }
    var problem by remember { mutableStateOf<FeedProblem?>(null) }
    var waiting by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }

    suspend fun load() {
        val result = vm.telegramState()
        if (result.value != null) {
            state = result.value
            if (result.value.linked) waiting = false
        }
        problem = result.problem
    }
    LaunchedEffect(Unit) { load() }
    // Пока ждём «Запустить» в Telegram — раз в три секунды, но не дольше 15 минут:
    // дальше ссылка всё равно не сработает.
    LaunchedEffect(waiting, attempt) {
        var polls = 0
        while (waiting && polls < 300) {
            kotlinx.coroutines.delay(3_000)
            load()
            polls++
        }
        waiting = false
    }

    fun connect() {
        scope.launch {
            busy = true
            val result = vm.telegramLink()
            val url = result.value
            if (url != null) {
                attempt++
                waiting = true
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } else {
                problem = result.problem
            }
            busy = false
        }
    }

    fun save(next: TelegramSettings) {
        scope.launch {
            val result = vm.telegramSettings(next)
            if (result.value != null) state = result.value else problem = result.problem
        }
    }

    val current = state
    when {
        current == null -> problem?.let {
            Text(feedProblemText(context, it), style = MaterialTheme.typography.bodyMedium, color = p.burning)
        }
        !current.available ->
            Text(stringResource(R.string.tg_not_available), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
        else -> {
            Text(stringResource(R.string.tg_intro), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
            Spacer(Modifier.height(8.dp))
            if (current.linked) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.tg_linked, current.bot ?: "Telegram"),
                        style = MaterialTheme.typography.bodyLarge,
                        color = p.ink,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                vm.telegramUnlink()
                                load()
                                busy = false
                            }
                        },
                    ) { Text(stringResource(R.string.tg_disconnect), color = p.burning) }
                }
                val s = current.settings
                SwitchRow(stringResource(R.string.tg_payments), checked = s.payments) { save(s.copy(payments = it)) }
                SwitchRow(stringResource(R.string.tg_tasks), checked = s.tasks) { save(s.copy(tasks = it)) }
                SwitchRow(stringResource(R.string.tg_summary), checked = s.summary) { save(s.copy(summary = it)) }
                if (s.summary) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.tg_summary_at), color = p.ink2)
                        val at = runCatching { LocalTime.parse(s.summaryAt) }.getOrDefault(LocalTime.of(9, 0))
                        Chip(Format.time(at), selected = false, onClick = {
                            pickTime(context, at) { picked -> save(s.copy(summaryAt = "%02d:%02d".format(java.util.Locale.ROOT, picked.hour, picked.minute))) }
                        })
                    }
                }
                // Ответы ИИ (этап 7) — если ИИ включён; выключенное видно всегда, чтобы его можно было вернуть.
                if (ai?.enabled == true || !s.ai) {
                    SwitchRow(stringResource(R.string.tg_ai), checked = s.ai) { save(s.copy(ai = it)) }
                }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.tg_privacy), style = MaterialTheme.typography.bodySmall, color = p.ink2)
            } else {
                Button(onClick = { connect() }, enabled = !busy) { Text(stringResource(R.string.tg_connect)) }
                if (waiting) {
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.tg_connect_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
                }
            }
            problem?.let {
                Spacer(Modifier.height(8.dp))
                Text(feedProblemText(context, it), style = MaterialTheme.typography.bodyMedium, color = p.burning)
            }
        }
    }
}

/**
 * Ссылка .ics для внешних календарей (этап 5). Выключена, пока её не включат;
 * сама ссылка видна один раз — сервер хранит только её отпечаток. В сохраняемое
 * состояние экрана она не попадает: это секрет.
 */
@Composable
private fun FeedSection(vm: MainViewModel) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<FeedState?>(null) }
    var problem by remember { mutableStateOf<FeedProblem?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        val result = vm.feedState()
        if (result.value != null) state = result.value
        problem = result.problem
    }
    LaunchedEffect(Unit) { load() }

    fun create() {
        scope.launch {
            busy = true
            val result = vm.feedCreate()
            if (result.value != null) {
                link = result.value
                copied = false
                load()
            } else {
                problem = result.problem
            }
            busy = false
        }
    }

    fun disable() {
        scope.launch {
            busy = true
            val result = vm.feedDelete()
            if (result.problem == null) {
                link = null
                load()
            } else {
                problem = result.problem
            }
            busy = false
        }
    }

    Text(stringResource(R.string.feed_intro), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
    problem?.let {
        Spacer(Modifier.height(8.dp))
        Text(feedProblemText(context, it), style = MaterialTheme.typography.bodyMedium, color = p.burning)
    }
    val fresh = link
    if (fresh != null) {
        Spacer(Modifier.height(10.dp))
        SelectionContainer {
            Text(
                fresh,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = p.ink,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(p.surface)
                    .padding(12.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = {
            copyFeedLink(context, fresh)
            copied = true
        }) { Text(stringResource(if (copied) R.string.feed_copied else R.string.feed_copy)) }
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.feed_link_once), style = MaterialTheme.typography.bodySmall, color = p.ink2)
    }
    val current = state
    if (current != null && !current.enabled && fresh == null) {
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.feed_off), style = MaterialTheme.typography.bodyLarge, color = p.ink2, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { create() }, enabled = !busy) { Text(stringResource(R.string.feed_enable)) }
        }
    }
    if (current != null && current.enabled) {
        Spacer(Modifier.height(10.dp))
        current.createdAt?.let {
            Text(stringResource(R.string.feed_on_since, feedMoment(context, it)), style = MaterialTheme.typography.bodyMedium, color = p.ink)
        }
        val fetched = current.lastFetchedAt
        Text(
            if (fetched != null) {
                stringResource(R.string.feed_last_fetch, feedMoment(context, fetched), current.lastFetchedFrom ?: "—")
            } else {
                stringResource(R.string.feed_never_fetched)
            },
            style = MaterialTheme.typography.bodySmall,
            color = p.ink2,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { confirm = "new" }, enabled = !busy) { Text(stringResource(R.string.feed_new_link)) }
            TextButton(onClick = { confirm = "off" }, enabled = !busy) {
                Text(stringResource(R.string.feed_disable), color = p.burning)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(stringResource(R.string.feed_google_note), style = MaterialTheme.typography.bodySmall, color = p.ink2)

    val asking = confirm
    if (asking != null) {
        val renew = asking == "new"
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(if (renew) R.string.feed_new_link_title else R.string.feed_disable_title)) },
            text = { Text(stringResource(if (renew) R.string.feed_new_link_text else R.string.feed_disable_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (renew) create() else disable()
                }) {
                    Text(
                        stringResource(if (renew) R.string.feed_new_link else R.string.feed_disable),
                        color = if (renew) p.accent else p.burning,
                    )
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Ссылка — в буфер обмена с пометкой «секрет»: Android 13+ не показывает её во всплывающем превью. */
private fun copyFeedLink(context: Context, link: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(context.getString(R.string.feed_title), link)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    clipboard.setPrimaryClip(clip)
}

@Composable
private fun SettingsSection(title: String) {
    val p = LocalPalette.current
    Spacer(Modifier.height(24.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, color = p.accent)
    Spacer(Modifier.height(8.dp))
}

/** Сервер: подключён ли, как дела со связью; нажатие ведёт на экран сервера. */
@Composable
private fun SyncRow(account: AccountState?, status: SyncStatus, now: Instant, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.surface)
            .clickable(onClick = onClick)
            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (account == null) {
                    stringResource(R.string.sync_not_connected)
                } else {
                    stringResource(R.string.account_connected, account.login, serverHost(account.server))
                },
                style = MaterialTheme.typography.bodyLarge,
                color = p.ink,
            )
            Text(
                syncStatusText(status, now),
                style = MaterialTheme.typography.bodySmall,
                color = if (status == SyncStatus.NeedsLogin) p.burning else p.ink2,
            )
        }
        TextButton(onClick = onClick) {
            Text(stringResource(if (account == null) R.string.sync_connect else R.string.action_open))
        }
    }
}

@Composable
private fun SoundOption(label: String, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = p.ink)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = p.ink, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

private fun durationLabel(context: Context, seconds: Int): String =
    if (seconds < 60) {
        context.getString(R.string.unit_seconds, seconds)
    } else {
        context.getString(R.string.unit_minutes, seconds / 60)
    }

private fun openRingtonePicker(context: Context, settings: SettingsState, launch: (Intent) -> Unit) {
    val existing = settings.soundUri?.let { Uri.parse(it) }
    val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, context.getString(R.string.sound_picker_title))
        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existing)
    runCatching { launch(intent) }
}

private fun pickTime(context: Context, initial: LocalTime, onPicked: (LocalTime) -> Unit) {
    TimePickerDialog(context, { _, hour, minute -> onPicked(LocalTime.of(hour, minute)) }, initial.hour, initial.minute, true).show()
}

/** Пробный звонок с полноэкранным окном — проверить мелодию, громкость и вибрацию. */
private fun testRing(context: Context) {
    val req = RingRequest(
        itemId = RingRequest.TEST_ID,
        title = context.getString(R.string.test_ring_title),
        deadlineAt = null,
        offsetMin = 0,
        kind = FireKind.DEADLINE,
        priority = Priority.NORMAL,
        firedAt = System.currentTimeMillis(),
    )
    RingService.start(context, req)
    context.startActivity(req.writeTo(Intent(context, AlarmActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Язык приложения отдельно от системного — штатная возможность Android 13+. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguagePicker() {
    val context = LocalContext.current
    val p = LocalPalette.current
    val manager = context.getSystemService(LocaleManager::class.java)
    var current by remember { mutableStateOf(manager.applicationLocales.toLanguageTags()) }
    Text(stringResource(R.string.language), style = MaterialTheme.typography.bodyLarge, color = p.ink)
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val options = listOf("" to R.string.language_system, "ru" to R.string.language_ru, "en" to R.string.language_en)
        for ((tag, label) in options) {
            Chip(stringResource(label), selected = current == tag, onClick = {
                manager.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
                current = tag
            })
        }
    }
}

/**
 * Что разрешить, чтобы звонок точно прозвучал, — с честным статусом каждого
 * пункта и кнопкой, ведущей в нужное место системных настроек.
 */
@Composable
fun PermissionsPanel(compact: Boolean = false) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val tick = rememberResumeTick()
    var refresh by remember { mutableIntStateOf(0) }
    val states = remember(tick, refresh) { Permissions.states(context) }
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (state in states) {
            if (compact && state.ok) continue
            PermissionRow(state) {
                if (state.check == Check.NOTIFICATIONS &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !askedNotifications
                ) {
                    askedNotifications = true
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    Permissions.open(context, state.check)
                }
            }
        }
        if (compact && states.all { it.ok }) {
            Text(stringResource(R.string.perm_all_ok), style = MaterialTheme.typography.bodyMedium, color = p.ok)
        }
        if (Permissions.isSamsung) {
            Text(stringResource(R.string.perm_samsung_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
        }
    }
}

@Composable
private fun PermissionRow(state: CheckState, onFix: () -> Unit) {
    val p = LocalPalette.current
    val (title, description) = when (state.check) {
        Check.NOTIFICATIONS -> R.string.perm_notifications to R.string.perm_notifications_text
        Check.EXACT_ALARMS -> R.string.perm_exact to R.string.perm_exact_text
        Check.FULL_SCREEN -> R.string.perm_full_screen to R.string.perm_full_screen_text
        Check.BATTERY -> R.string.perm_battery to R.string.perm_battery_text
        Check.ALARM_VOLUME -> R.string.perm_volume to R.string.perm_volume_text
        Check.DND -> R.string.perm_dnd to R.string.perm_dnd_text
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.surface)
            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge, color = p.ink)
            Text(stringResource(description), style = MaterialTheme.typography.bodySmall, color = p.ink2)
        }
        if (state.ok) {
            Text(
                stringResource(R.string.perm_ok),
                style = MaterialTheme.typography.labelLarge,
                color = p.ok,
                modifier = Modifier.padding(horizontal = 10.dp),
            )
        } else {
            TextButton(onClick = onFix) {
                Text(
                    stringResource(R.string.perm_fix),
                    color = if (state.critical) p.burning else p.accent,
                )
            }
        }
    }
}
