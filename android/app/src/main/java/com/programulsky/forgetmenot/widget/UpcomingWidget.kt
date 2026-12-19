package com.programulsky.forgetmenot.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.os.UserManagerCompat
import com.programulsky.forgetmenot.R
import com.programulsky.forgetmenot.container
import com.programulsky.forgetmenot.data.ItemsRepository
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.UrgencyScale
import com.programulsky.forgetmenot.ui.Format
import com.programulsky.forgetmenot.ui.MainActivity
import com.programulsky.forgetmenot.ui.theme.DarkPalette
import com.programulsky.forgetmenot.ui.theme.LightPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Виджет «Ближайшее» (этап 5): четыре ближайших срока с цветом срочности и
 * плюс, который открывает сразу новую запись. Строка открывает карточку задачи.
 *
 * Обновляется сам: изменения задач (здесь, с сервера, смена раза повтора)
 * приходят из базы ([watch]), а сроки и цвета по времени система обновляет
 * раз в полчаса (res/xml/widget_upcoming_info.xml). До первой разблокировки
 * база закрыта — тогда виджет остаётся каким был.
 */
class UpcomingWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (UserManagerCompat.isUserUnlocked(app)) {
                    val items = app.container().repository.upcoming(ROWS)
                    appWidgetManager.updateAppWidget(appWidgetIds, build(app, items, Instant.now()))
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val ROWS = 4
        private const val REQUEST_ADD = 100
        private const val REQUEST_APP = 101
        private const val REQUEST_ROW = 110

        /** Следить за базой: список виджета поменялся — перерисовать. Зовётся, когда база открыта. */
        fun watch(context: Context, repository: ItemsRepository, scope: CoroutineScope) {
            val app = context.applicationContext
            scope.launch {
                repository.upcomingChanges(ROWS).collect { items -> show(app, items) }
            }
        }

        /** Перерисовать сейчас: время сдвинулось (перезагрузка, смена часов) — подписи сроков другие. */
        suspend fun refresh(context: Context) {
            val app = context.applicationContext
            if (!UserManagerCompat.isUserUnlocked(app)) return
            show(app, app.container().repository.upcoming(ROWS))
        }

        private fun show(context: Context, items: List<Item>) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, UpcomingWidget::class.java))
            if (ids.isEmpty()) return
            manager.updateAppWidget(ids, build(context, items, Instant.now()))
        }

        private fun build(context: Context, items: List<Item>, now: Instant): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_upcoming)
            views.setOnClickPendingIntent(
                R.id.widget_add,
                activity(context, REQUEST_ADD, open(context).putExtra(MainActivity.EXTRA_WIDGET_NEW, true)),
            )
            views.setOnClickPendingIntent(R.id.widget_title, activity(context, REQUEST_APP, open(context)))
            views.removeAllViews(R.id.widget_rows)
            val night = isNight(context)
            items.forEachIndexed { index, item ->
                val deadline = item.deadlineAt ?: return@forEachIndexed
                val row = RemoteViews(context.packageName, R.layout.widget_row)
                row.setTextViewText(R.id.widget_row_title, item.title)
                row.setTextViewText(R.id.widget_row_time, Format.deadline(context, deadline, now))
                val level = UrgencyScale.of(item, now)
                val light = LightPalette.urgency(level).toArgb()
                val dark = DarkPalette.urgency(level).toArgb()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Android 12+: рабочий стол сам берёт светлый или тёмный цвет при смене темы.
                    row.setColorInt(R.id.widget_row_stripe, "setColorFilter", light, dark)
                } else {
                    row.setInt(R.id.widget_row_stripe, "setColorFilter", if (night) dark else light)
                }
                row.setOnClickPendingIntent(
                    R.id.widget_row,
                    activity(context, REQUEST_ROW + index, open(context).putExtra(MainActivity.EXTRA_WIDGET_ITEM, item.id)),
                )
                views.addView(R.id.widget_rows, row)
            }
            views.setViewVisibility(R.id.widget_empty, if (items.isEmpty()) View.VISIBLE else View.GONE)
            return views
        }

        private fun open(context: Context): Intent =
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private fun activity(context: Context, request: Int, intent: Intent): PendingIntent =
            PendingIntent.getActivity(context, request, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun isNight(context: Context): Boolean =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}
