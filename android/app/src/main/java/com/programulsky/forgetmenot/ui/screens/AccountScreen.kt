package com.programulsky.forgetmenot.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.data.AccountState
import com.programulsky.forgetmenot.domain.Registration
import com.programulsky.forgetmenot.sync.Api
import com.programulsky.forgetmenot.sync.ConflictEntity
import com.programulsky.forgetmenot.sync.RemoteDevice
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.LoginProblem
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.Navigator
import com.programulsky.forgetmenot.ui.components.ConflictsBanner
import com.programulsky.forgetmenot.ui.components.SyncIndicator
import com.programulsky.forgetmenot.ui.components.serverHost
import com.programulsky.forgetmenot.ui.components.syncStatusText
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Сервер: вход и регистрация с этого телефона, состояние синхронизации,
 * устройства и выход. Без входа телефон работает сам по себе, как на этапе 1.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountScreen(vm: MainViewModel, nav: Navigator) {
    val account by vm.account.collectAsStateWithLifecycle()
    val status by vm.syncStatus.collectAsStateWithLifecycle()
    val unsent by vm.unsent.collectAsStateWithLifecycle()
    val conflicts by vm.conflicts.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val p = LocalPalette.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.account_title)) },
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
            val current = account
            if (current == null) {
                var mode by rememberSaveable { mutableStateOf(LoginMode.SIGN_IN) }
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.account_intro), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
                Spacer(Modifier.height(16.dp))
                key(mode) {
                    LoginForm(
                        vm,
                        server = vm.lastServer,
                        login = if (mode == LoginMode.SIGN_IN) vm.lastLogin else "",
                        deviceName = defaultDeviceName(),
                        mode = mode,
                        onMode = { mode = it },
                    )
                }
            } else {
                if (status == SyncStatus.NeedsLogin) {
                    Notice(stringResource(R.string.account_needs_login))
                    Spacer(Modifier.height(16.dp))
                    LoginForm(
                        vm,
                        server = current.server,
                        login = current.login,
                        deviceName = current.deviceName.ifBlank { defaultDeviceName() },
                    )
                    Spacer(Modifier.height(8.dp))
                }
                ConnectedPanel(vm, nav, current, status, unsent, conflicts, now)
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

/** Вход или регистрация (0.5.1). */
enum class LoginMode { SIGN_IN, SIGN_UP }

/**
 * Форма входа или регистрации. Пароль не попадает в сохраняемое состояние
 * экрана: живёт, только пока открыт экран. [onMode] — ссылка «Нет учётной
 * записи? / Уже есть?» под кнопкой.
 */
@Composable
fun LoginForm(
    vm: MainViewModel,
    server: String,
    login: String,
    deviceName: String,
    mode: LoginMode = LoginMode.SIGN_IN,
    onMode: ((LoginMode) -> Unit)? = null,
) {
    val p = LocalPalette.current
    val focus = LocalFocusManager.current
    val signUp = mode == LoginMode.SIGN_UP
    var serverText by rememberSaveable { mutableStateOf(server) }
    var loginText by rememberSaveable { mutableStateOf(login) }
    var device by rememberSaveable { mutableStateOf(deviceName) }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }

    fun submit() {
        if (busy) return
        val normalized = Api.normalizeServer(serverText)
        if (normalized == null) {
            problem = R.string.account_bad_server
            return
        }
        val loginValue = loginText.trim()
        if (loginValue.isBlank() || password.isEmpty()) {
            problem = R.string.account_fill_all
            return
        }
        if (signUp) {
            // Писем нет, сбросить пароль можно только на сервере — ошибки ловим здесь.
            problem = when {
                !Registration.validLogin(loginValue) -> R.string.registration_bad_login
                !Registration.longEnough(password) -> R.string.registration_short_password
                password != repeat -> R.string.registration_password_mismatch
                else -> null
            }
            if (problem != null) return
        }
        busy = true
        problem = null
        focus.clearFocus()
        val name = device.trim().ifBlank { deviceName }.take(MAX_DEVICE_NAME)
        val done: (LoginProblem?) -> Unit = { result ->
            busy = false
            problem = result?.message(signUp)
            if (result == null) {
                password = ""
                repeat = ""
            }
        }
        if (signUp) vm.signUp(normalized, loginValue, password, name, done) else vm.signIn(normalized, loginValue, password, name, done)
    }

    OutlinedTextField(
        value = serverText,
        onValueChange = { serverText = it.trim() },
        label = { Text(stringResource(R.string.account_server)) },
        singleLine = true,
        enabled = !busy,
        isError = problem == R.string.account_bad_server,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        value = loginText,
        onValueChange = { loginText = it.take(if (signUp) Registration.MAX_LOGIN else MAX_LOGIN) },
        label = { Text(stringResource(R.string.account_login)) },
        supportingText = if (signUp) {
            { Text(stringResource(R.string.account_login_rules)) }
        } else {
            null
        },
        singleLine = true,
        enabled = !busy,
        isError = problem == R.string.registration_bad_login || problem == R.string.registration_login_taken,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        value = password,
        onValueChange = { password = it.take(MAX_PASSWORD) },
        label = { Text(stringResource(R.string.account_password)) },
        singleLine = true,
        enabled = !busy,
        visualTransformation = PasswordVisualTransformation(),
        isError = problem == R.string.registration_short_password,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    if (signUp) {
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = repeat,
            onValueChange = { repeat = it.take(MAX_PASSWORD) },
            label = { Text(stringResource(R.string.account_password_repeat)) },
            supportingText = { Text(stringResource(R.string.account_password_rules)) },
            singleLine = true,
            enabled = !busy,
            visualTransformation = PasswordVisualTransformation(),
            isError = problem == R.string.registration_password_mismatch,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        value = device,
        onValueChange = { device = it.take(MAX_DEVICE_NAME) },
        label = { Text(stringResource(R.string.account_device)) },
        supportingText = { Text(stringResource(R.string.account_device_hint)) },
        singleLine = true,
        enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        modifier = Modifier.fillMaxWidth(),
    )
    val shown = problem
    if (shown != null) {
        Spacer(Modifier.height(8.dp))
        Text(stringResource(shown), style = MaterialTheme.typography.bodyMedium, color = p.burning)
    }
    Spacer(Modifier.height(14.dp))
    Button(onClick = { submit() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        val label = when {
            signUp && busy -> R.string.account_signing_up
            signUp -> R.string.account_sign_up
            busy -> R.string.account_signing_in
            else -> R.string.account_sign_in
        }
        Text(stringResource(label))
    }
    if (onMode != null) {
        TextButton(
            onClick = { onMode(if (signUp) LoginMode.SIGN_IN else LoginMode.SIGN_UP) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(if (signUp) R.string.account_have_account else R.string.account_no_account))
        }
    }
    Spacer(Modifier.height(10.dp))
    Text(stringResource(R.string.account_password_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
}

private fun LoginProblem.message(signUp: Boolean): Int = when (this) {
    LoginProblem.WRONG_PASSWORD -> R.string.login_wrong_password
    LoginProblem.TOO_MANY_ATTEMPTS -> if (signUp) R.string.registration_too_many else R.string.login_too_many
    LoginProblem.BUSY -> R.string.login_busy
    LoginProblem.NO_CONNECTION -> R.string.login_no_connection
    LoginProblem.SERVER -> R.string.login_server_error
    LoginProblem.LOGIN_TAKEN -> R.string.registration_login_taken
    LoginProblem.REGISTRATION_CLOSED -> R.string.registration_closed
    LoginProblem.BAD_INPUT -> R.string.registration_bad_input
}

@Composable
private fun ConnectedPanel(
    vm: MainViewModel,
    nav: Navigator,
    account: AccountState,
    status: SyncStatus,
    unsent: Int,
    conflicts: List<ConflictEntity>,
    now: Instant,
) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var confirmSignOut by remember { mutableStateOf(false) }

    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(R.string.account_connected, account.login, serverHost(account.server)),
        style = MaterialTheme.typography.titleMedium,
        color = p.ink,
    )
    if (account.deviceName.isNotBlank()) {
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(R.string.account_this_device, account.deviceName),
            style = MaterialTheme.typography.bodyMedium,
            color = p.ink2,
        )
    }

    Spacer(Modifier.height(14.dp))
    SyncIndicator(status, unsent, onClick = { vm.syncNow() })
    Text(syncStatusText(status, now), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
    if (unsent > 0) {
        Text(
            context.resources.getQuantityString(R.plurals.account_unsent, unsent, unsent),
            style = MaterialTheme.typography.bodyMedium,
            color = p.ink2,
        )
    }
    Spacer(Modifier.height(10.dp))
    OutlinedButton(
        onClick = { vm.syncNow() },
        enabled = status != SyncStatus.Running && status != SyncStatus.NeedsLogin,
    ) { Text(stringResource(R.string.account_sync_now)) }

    if (conflicts.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        ConflictsBanner(conflicts.size) { conflicts.firstOrNull()?.let { nav.open(it.id) } }
    }

    if (status != SyncStatus.NeedsLogin) {
        Section(stringResource(R.string.account_devices))
        DevicesList(vm, account, now)
    }

    Spacer(Modifier.height(24.dp))
    TextButton(onClick = { confirmSignOut = true }) {
        Text(stringResource(R.string.account_sign_out), color = p.burning)
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(stringResource(R.string.sign_out_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.sign_out_text))
                    if (unsent > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.sign_out_unsent, unsent))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    vm.signOut()
                }) { Text(stringResource(R.string.sign_out_confirm), color = p.burning) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** Устройства учётной записи: какое когда было на связи, и кнопка отключить потерянное. */
@Composable
private fun DevicesList(vm: MainViewModel, account: AccountState, now: Instant) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<RemoteDevice>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var revoking by remember { mutableStateOf<RemoteDevice?>(null) }
    var revokeFailed by remember { mutableStateOf(false) }

    LaunchedEffect(account.token, reload) {
        val loaded = vm.devices()
        devices = loaded?.sortedWith(compareByDescending<RemoteDevice> { it.current }.thenByDescending { it.lastSeenAt })
        failed = loaded == null
    }

    val list = devices
    when {
        failed -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.account_devices_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = p.ink2,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { reload++ }) { Text(stringResource(R.string.retry)) }
        }
        list == null -> Text(stringResource(R.string.loading), style = MaterialTheme.typography.bodyMedium, color = p.ink3)
        else -> for (device in list) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        device.name.ifBlank { device.platform },
                        style = MaterialTheme.typography.bodyLarge,
                        color = p.ink,
                    )
                    val seen = device.lastSeenAt
                    val subtitle = when {
                        device.current -> stringResource(R.string.device_current)
                        seen != null -> stringResource(R.string.device_seen, Format.deadline(context, seen, now))
                        else -> null
                    }
                    if (subtitle != null) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = p.ink2)
                    }
                }
                if (!device.current) {
                    TextButton(onClick = { revoking = device }) {
                        Text(stringResource(R.string.device_revoke), color = p.burning)
                    }
                }
            }
        }
    }
    if (revokeFailed) {
        Text(stringResource(R.string.device_revoke_failed), style = MaterialTheme.typography.bodySmall, color = p.burning)
    }

    val target = revoking
    if (target != null) {
        AlertDialog(
            onDismissRequest = { revoking = null },
            title = { Text(stringResource(R.string.device_revoke_title, target.name.ifBlank { target.platform })) },
            text = { Text(stringResource(R.string.device_revoke_text)) },
            confirmButton = {
                TextButton(onClick = {
                    revoking = null
                    scope.launch {
                        revokeFailed = !vm.revokeDevice(target.id)
                        reload++
                    }
                }) { Text(stringResource(R.string.device_revoke), color = p.burning) }
            },
            dismissButton = {
                TextButton(onClick = { revoking = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun Section(title: String) {
    val p = LocalPalette.current
    Spacer(Modifier.height(24.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, color = p.accent)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun Notice(text: String) {
    val p = LocalPalette.current
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = p.ink,
        modifier = Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.burning.copy(alpha = 0.12f))
            .padding(14.dp),
    )
}

/** «Samsung SM-S916B» — так телефон будет подписан в списке устройств. */
internal fun defaultDeviceName(): String {
    val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercaseChar() }
    val model = Build.MODEL.orEmpty()
    val name = when {
        model.isBlank() -> maker
        model.startsWith(maker, ignoreCase = true) -> model
        else -> "$maker $model"
    }
    return name.take(MAX_DEVICE_NAME)
}

private const val MAX_DEVICE_NAME = 100
private const val MAX_LOGIN = 100
private const val MAX_PASSWORD = 500
