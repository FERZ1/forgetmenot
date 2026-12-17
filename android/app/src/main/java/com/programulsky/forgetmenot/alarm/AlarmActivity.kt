package com.programulsky.forgetmenot.alarm

import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.container
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainActivity
import com.programulsky.forgetmenot.ui.theme.AlarmTheme
import com.programulsky.forgetmenot.ui.theme.LocalPalette
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Полноэкранное напоминание поверх экрана блокировки. Три действия и ничего
 * лишнего — решение принимается за полсекунды, не разблокируя телефон.
 *
 * Работает и до первой разблокировки после перезагрузки: показывает только
 * то, что пришло в Intent, а нажатия передаёт в ReminderActions, который сам
 * знает, можно ли сейчас трогать базу.
 */
class AlarmActivity : ComponentActivity() {
    private var request by mutableStateOf<RingRequest?>(null)
    private var sawRinging = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        request = RingRequest.readFrom(intent)
        if (request == null) {
            finish()
            return
        }

        // Звонок кончился (ответили в уведомлении, вышло время) — окно закрывается само.
        lifecycleScope.launch {
            RingService.ringing.collect { current ->
                val shown = request ?: return@collect
                if (current?.itemId == shown.itemId) {
                    sawRinging = true
                } else if (sawRinging) {
                    finish()
                }
            }
        }

        setContent {
            AlarmTheme {
                val req = request
                if (req != null) {
                    AlarmScreen(
                        req = req,
                        onDone = { act { ReminderActions.done(applicationContext, req.itemId, req) } },
                        onSnooze = { minutes -> act { ReminderActions.snooze(applicationContext, req.itemId, minutes, req) } },
                        onOpen = { openItem(req) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Новый звонок, пока окно открыто, — показать его.
        RingRequest.readFrom(intent)?.let {
            setIntent(intent)
            sawRinging = false
            request = it
        }
    }

    private fun act(block: suspend () -> Unit) {
        container().appScope.launch { block() }
        finish()
    }

    private fun openItem(req: RingRequest) {
        val app = applicationContext
        container().appScope.launch { ReminderActions.opened(app, req.itemId, req) }
        val open = Intent(this, MainActivity::class.java)
            .putExtra(Intents.EXTRA_OPEN_ITEM, req.itemId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard.isKeyguardLocked) {
            // Сначала разблокировка, потом карточка задачи.
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        startActivity(open)
                        finish()
                    }
                },
            )
        } else {
            startActivity(open)
            finish()
        }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

@Composable
private fun AlarmScreen(
    req: RingRequest,
    onDone: () -> Unit,
    onSnooze: (Int) -> Unit,
    onOpen: () -> Unit,
) {
    val p = LocalPalette.current
    val context = LocalContext.current
    Column(
        Modifier
            .fillMaxSize()
            .background(p.paper)
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Text(
            Notifications.subtitle(context, req),
            style = MaterialTheme.typography.titleMedium,
            color = p.ink2,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            Format.time(Instant.ofEpochMilli(req.firedAt)),
            fontSize = 64.sp,
            fontWeight = FontWeight.Light,
            color = p.ink,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            Notifications.title(context, req),
            style = MaterialTheme.typography.headlineSmall,
            color = p.ink,
            textAlign = TextAlign.Center,
        )
        if (req.title == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.reminder_generic_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = p.ink2,
                textAlign = TextAlign.Center,
            )
        }
        if (req.priority == Priority.HIGH || req.priority == Priority.CRITICAL) {
            Spacer(Modifier.height(8.dp))
            Text(
                Format.priority(context, req.priority),
                style = MaterialTheme.typography.bodyLarge,
                color = if (req.priority == Priority.CRITICAL) p.burning else p.pressing,
            )
        }
        Spacer(Modifier.weight(1.2f))

        Button(
            onClick = onDone,
            colors = ButtonDefaults.buttonColors(containerColor = p.ok, contentColor = p.paper),
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            Text(stringResource(R.string.action_done), style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (minutes in listOf(10, 30, 60)) {
                OutlinedButton(onClick = { onSnooze(minutes) }, modifier = Modifier.weight(1f).height(52.dp)) {
                    Text(stringResource(R.string.snooze_minutes, minutes), color = p.ink)
                }
            }
        }
        if (!req.isTest) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onOpen) {
                Text(stringResource(R.string.action_open_task), color = p.accent)
            }
        }
    }
}
