package com.programulsky.forgetmenot.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.programulsky.forgetmenot.alarm.Intents
import com.programulsky.forgetmenot.alarm.ReminderActions
import com.programulsky.forgetmenot.container
import com.programulsky.forgetmenot.ui.theme.ForgetMeNotTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val openRequests = MutableStateFlow<OpenRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleOpen(intent)

        val c = container()
        setContent {
            val settings by c.settings.state.collectAsStateWithLifecycle()
            ForgetMeNotTheme(settings.theme) {
                val vm: MainViewModel = viewModel { MainViewModel(c) }
                AppNav(vm, openRequests)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOpen(intent)
    }

    /**
     * Позвали снаружи. Виджет: плюс — новая запись, строка — карточка задачи.
     * «Открыть задачу» из уведомления: звонок по ней замолкает, открывается карточка.
     */
    private fun handleOpen(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_WIDGET_NEW, false)) {
            openRequests.value = OpenRequest.NewEntry
            return
        }
        val fromWidget = intent.getStringExtra(EXTRA_WIDGET_ITEM)
        if (fromWidget != null) {
            openRequests.value = OpenRequest.OpenItem(fromWidget)
            return
        }
        val id = intent.getStringExtra(Intents.EXTRA_OPEN_ITEM) ?: return
        val ringing = ReminderActions.ringingFor(id)
        val app = applicationContext
        container().appScope.launch { ReminderActions.opened(app, id, ringing) }
        openRequests.value = OpenRequest.OpenItem(id)
    }

    companion object {
        const val EXTRA_WIDGET_NEW = "fmn.widget.new"
        const val EXTRA_WIDGET_ITEM = "fmn.widget.item"
    }

    override fun onResume() {
        super.onResume()
        // Открыли приложение — заодно свериться с сервером.
        container().sync.requestSync(0)
    }
}
