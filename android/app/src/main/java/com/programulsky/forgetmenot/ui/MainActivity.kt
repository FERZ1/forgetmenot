package com.programulsky.forgetmenot.ui

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.programulsky.forgetmenot.alarm.Intents
import com.programulsky.forgetmenot.alarm.ReminderActions
import com.programulsky.forgetmenot.container
import com.programulsky.forgetmenot.ui.theme.ForgetMeNotTheme
import com.programulsky.forgetmenot.ui.theme.paletteFor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val openRequests = MutableStateFlow<OpenRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Обычный запуск, а не ради записи из уведомления или виджета, — экран при запуске
        // (0.10.2). После поворота и возврата из фона экран остаётся тем, где был.
        if (savedInstanceState == null && !handleOpen(intent)) openRequests.value = OpenRequest.Start

        val c = container()
        setContent {
            val settings by c.settings.state.collectAsStateWithLifecycle()
            // Значки строки состояния — по теме приложения, а не системы: тёмная тема на
            // светлой системе иначе получила бы тёмные значки на тёмном фоне.
            val dark = paletteFor(settings, isSystemInDarkTheme()).dark
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            ForgetMeNotTheme(settings) {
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
     * Возвращает, было ли что открыть.
     */
    private fun handleOpen(intent: Intent?): Boolean {
        if (intent == null) return false
        if (intent.getBooleanExtra(EXTRA_WIDGET_NEW, false)) {
            openRequests.value = OpenRequest.NewEntry
            return true
        }
        val fromWidget = intent.getStringExtra(EXTRA_WIDGET_ITEM)
        if (fromWidget != null) {
            openRequests.value = OpenRequest.OpenItem(fromWidget)
            return true
        }
        val id = intent.getStringExtra(Intents.EXTRA_OPEN_ITEM) ?: return false
        val ringing = ReminderActions.ringingFor(id)
        val app = applicationContext
        container().appScope.launch { ReminderActions.opened(app, id, ringing) }
        openRequests.value = OpenRequest.OpenItem(id)
        return true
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
