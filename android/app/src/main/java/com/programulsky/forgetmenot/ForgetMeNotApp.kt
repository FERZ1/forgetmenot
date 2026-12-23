package com.programulsky.forgetmenot

import android.app.Application
import android.content.Context
import com.programulsky.forgetmenot.alarm.AlarmMirror
import com.programulsky.forgetmenot.alarm.AlarmScheduler
import com.programulsky.forgetmenot.alarm.Notifications
import com.programulsky.forgetmenot.alarm.PendingQueue
import com.programulsky.forgetmenot.data.Account
import com.programulsky.forgetmenot.data.AppDatabase
import com.programulsky.forgetmenot.data.AppSettings
import com.programulsky.forgetmenot.data.AttachmentFiles
import com.programulsky.forgetmenot.data.ContentDao
import com.programulsky.forgetmenot.data.ContentDatabase
import com.programulsky.forgetmenot.data.ItemsRepository
import com.programulsky.forgetmenot.sync.Api
import com.programulsky.forgetmenot.sync.SyncDao
import com.programulsky.forgetmenot.sync.SyncDatabase
import com.programulsky.forgetmenot.sync.SyncEngine
import com.programulsky.forgetmenot.update.Updater
import com.programulsky.forgetmenot.widget.UpcomingWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class ForgetMeNotApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        // Работает и до первой разблокировки: каналы уведомлений не трогают базу.
        Notifications.createChannels(this)
    }
}

/**
 * Связка частей приложения. Всё, что нужно звонку до первой разблокировки
 * (настройки, копия расписания, очередь действий), создаётся сразу и лежит в
 * хранилище, доступном до ввода PIN. База открывается только по требованию —
 * до разблокировки к ней обращаться нельзя.
 */
class AppContainer(app: Context) {
    val appContext: Context = app
    val settings = AppSettings(app)
    val mirror = AlarmMirror(app)
    val pending = PendingQueue(app)
    val scheduler = AlarmScheduler(app, settings, mirror)

    private val database: AppDatabase by lazy { AppDatabase.create(app) }

    // Содержимое этапа 4 (категории, теги, чек-листы, вложения) — своей базой, рядом с основной.
    private val contentDatabase: ContentDatabase by lazy { ContentDatabase.create(app) }
    val contentDao: ContentDao by lazy { contentDatabase.content() }
    val files: AttachmentFiles by lazy { AttachmentFiles(app) }

    val repository: ItemsRepository by lazy {
        ItemsRepository(app, database.items(), contentDao, files, scheduler).also {
            it.listener = sync
            // База открыта — виджет «Ближайшее» следит за ней и перерисовывается при изменениях.
            UpcomingWidget.watch(app, it, appScope)
        }
    }

    // Синхронизация (этап 2). Вход хранится в обычном хранилище, поэтому всё это —
    // только после разблокировки, как и база.
    val account: Account by lazy { Account(app) }
    val api = Api()
    private val syncDatabase: SyncDatabase by lazy { SyncDatabase.create(app) }
    val syncDao: SyncDao by lazy { syncDatabase.sync() }
    val sync: SyncEngine by lazy { SyncEngine(app, this) }

    // Обновление по кнопке (0.9.0): новая версия — со своего сервера, тем же входом.
    val updater: Updater by lazy { Updater(app, account, api) }

    /** Для работы, которая должна пережить закрытие экрана: нажатия на звонке и т. п. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

fun Context.container(): AppContainer = (applicationContext as ForgetMeNotApp).container
