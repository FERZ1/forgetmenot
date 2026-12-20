package com.programulsky.forgetmenot.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.ui.MainViewModel
import com.programulsky.forgetmenot.ui.components.Segmented
import com.programulsky.forgetmenot.ui.theme.LocalPalette

/**
 * Стартовый экран (0.5.1): вход или регистрация прямо при запуске, а не через
 * настройки, — новое устройство подключается за минуту. «Пока без сервера»
 * оставляет телефон работать самим по себе; подключиться можно позже.
 */
@Composable
fun WelcomeScreen(vm: MainViewModel) {
    val p = LocalPalette.current
    var mode by rememberSaveable { mutableStateOf(LoginMode.SIGN_IN) }
    Scaffold { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.widget_flower), contentDescription = null, modifier = Modifier.size(34.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = p.ink,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.welcome_tagline), style = MaterialTheme.typography.bodyLarge, color = p.ink2)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.welcome_intro), style = MaterialTheme.typography.bodyMedium, color = p.ink2)
            Spacer(Modifier.height(18.dp))
            Segmented(
                options = listOf(stringResource(R.string.welcome_sign_in), stringResource(R.string.welcome_sign_up)),
                selected = mode.ordinal,
                onSelect = { mode = LoginMode.entries[it] },
                modifier = Modifier.fillMaxWidth(),
            )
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
            Spacer(Modifier.height(20.dp))
            HorizontalDivider(color = p.line)
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = { vm.skipWelcome() }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.welcome_offline))
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.welcome_offline_hint), style = MaterialTheme.typography.bodySmall, color = p.ink2)
            Spacer(Modifier.height(24.dp))
        }
    }
}
