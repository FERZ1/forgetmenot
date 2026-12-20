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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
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
import com.programulsky.forgetmenot.domain.Lists
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.sync.FeedState
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.sync.TelegramSettings
import com.programulsky.forgetmenot.sync.TelegramState
import com.programulsky.forgetmenot.ui.Check
import com.programulsky.forgetmenot.ui.CheckState
import com.programulsky.forgetmenot.ui.FeedProblem
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.Permissions
import com.programulsky.forgetmenot.ui.components.Chip
import com.programulsky.forgetmenot.ui.components.serverHost
import com.programulsky.forgetmenot.ui.components.syncStatusText
import com.programulsky.forgetmenot.ui.rememberResumeTick
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import kotlinx.coroutines.launch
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

            // ——— Telegram и ссылка для календаря (.ics) — только с сервером: их обслуживает он.
            if (account != null) {
                SettingsSection(stringResource(R.string.tg_title))
                TelegramSection(vm)
                SettingsSection(stringResource(R.string.feed_title))
                FeedSection(vm)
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

/**
 * Telegram (этап 6): привязка одноразовой ссылкой и что присылать. Ссылку
 * открывает Telegram — там «Запустить»; пока ждём, экран заглядывает на сервер.
 */
@Composable
private fun TelegramSection(vm: MainViewModel) {
    val context = LocalContext.current
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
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
