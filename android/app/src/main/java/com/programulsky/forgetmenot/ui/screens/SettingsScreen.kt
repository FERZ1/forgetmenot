package com.programulsky.forgetmenot.ui.screens

import android.Manifest
import android.app.Activity
import android.app.LocaleManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.BuildConfig
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.alarm.RingRequest
import com.programulsky.forgetmenot.alarm.RingService
import com.programulsky.forgetmenot.alarm.AlarmActivity
import com.programulsky.forgetmenot.data.AccountState
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.data.SoundMode
import com.programulsky.forgetmenot.data.ThemeMode
import com.programulsky.forgetmenot.domain.FireKind
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.ui.Check
import com.programulsky.forgetmenot.ui.CheckState
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.Permissions
import com.programulsky.forgetmenot.ui.components.Chip
import com.programulsky.forgetmenot.ui.components.serverHost
import com.programulsky.forgetmenot.ui.components.syncStatusText
import com.programulsky.forgetmenot.ui.rememberResumeTick
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import java.time.Instant
import java.time.LocalTime

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: MainViewModel, nav: Navigator) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nav_settings)) },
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
            // ——— Синхронизация
            SettingsSection(stringResource(R.string.settings_sync))
            SyncRow(account, syncStatus, now, onClick = { nav.account() })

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

            // ——— Оформление
            SettingsSection(stringResource(R.string.settings_appearance))
            Text(stringResource(R.string.theme), style = MaterialTheme.typography.bodyLarge, color = p.ink)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val themes = listOf(
                    ThemeMode.SYSTEM to R.string.theme_system,
                    ThemeMode.LIGHT to R.string.theme_light,
                    ThemeMode.DARK to R.string.theme_dark,
                )
                for ((mode, label) in themes) {
                    Chip(stringResource(label), selected = settings.theme == mode, onClick = {
                        vm.updateSettings { it.copy(theme = mode) }
                    })
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Spacer(Modifier.height(16.dp))
                LanguagePicker()
            }

            // ——— О приложении
            SettingsSection(stringResource(R.string.settings_about))
            Text(
                stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                style = MaterialTheme.typography.bodyMedium,
                color = p.ink2,
            )
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.about_timezone), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.about_offline), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
            Spacer(Modifier.height(40.dp))
        }
    }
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
