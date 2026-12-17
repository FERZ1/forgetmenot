package com.programulsky.forgetmenot.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.programulsky.forgetmenot.AppContainer
import com.programulsky.forgetmenot.alarm.ReminderEngine
import com.programulsky.forgetmenot.data.AccountState
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.sync.Api
import com.programulsky.forgetmenot.sync.AuthException
import com.programulsky.forgetmenot.sync.ConflictEntity
import com.programulsky.forgetmenot.sync.RemoteDevice
import com.programulsky.forgetmenot.sync.ServerException
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Postpone
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Status
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Один ViewModel на всё приложение: записей немного, и все экраны — разные
 * срезы одного списка. Срезы считает пакет domain, здесь только данные и действия.
 */
class MainViewModel(private val c: AppContainer) : ViewModel() {
    val items: StateFlow<List<Item>?> = c.repository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** «Сейчас», обновляемое в начале каждой минуты: цвета срочности и «осталось» живые. */
    val now: StateFlow<Instant> = flow {
        while (true) {
            val current = Instant.now()
            emit(current)
            delay(60_000L - current.toEpochMilli() % 60_000L)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Instant.now())

    val settings: StateFlow<SettingsState> = c.settings.state

    // ------------------------------------------------------------- синхронизация

    val account: StateFlow<AccountState?> = c.account.state
    val syncStatus: StateFlow<SyncStatus> = c.sync.status

    val conflicts: StateFlow<List<ConflictEntity>> = c.syncDao.observeConflicts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Сколько правок ждут отправки: изменённые записи и удаления навсегда. */
    val unsent: StateFlow<Int> = combine(c.repository.observeUnsent(), c.syncDao.observeDeletionCount()) { a, b -> a + b }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Адрес сервера и логин с прошлого входа — подставить в форму. */
    val lastServer: String get() = c.account.lastServer
    val lastLogin: String get() = c.account.lastLogin

    fun syncNow() {
        c.appScope.launch { c.sync.syncNow() }
    }

    /** Вход на сервер. onResult получает null при успехе или причину неудачи. */
    fun signIn(server: String, login: String, password: String, deviceName: String, onResult: (LoginProblem?) -> Unit) {
        viewModelScope.launch {
            val problem = try {
                c.sync.signIn(server, login, password, deviceName)
                null
            } catch (e: AuthException) {
                LoginProblem.WRONG_PASSWORD
            } catch (e: ServerException) {
                when (e.code) {
                    429 -> LoginProblem.TOO_MANY_ATTEMPTS
                    503 -> LoginProblem.BUSY
                    else -> LoginProblem.SERVER
                }
            } catch (e: Exception) {
                if (Api.isOffline(e)) LoginProblem.NO_CONNECTION else LoginProblem.SERVER
            }
            onResult(problem)
        }
    }

    fun signOut() {
        c.appScope.launch { c.sync.signOut() }
    }

    suspend fun devices(): List<RemoteDevice>? {
        val account = c.account.current ?: return null
        return runCatching { c.api.devices(account) }.getOrNull()
    }

    suspend fun revokeDevice(id: String): Boolean {
        val account = c.account.current ?: return false
        return runCatching { c.api.revokeDevice(account, id) }.isSuccess
    }

    fun keepMine(id: String) {
        c.appScope.launch { c.sync.keepMine(id) }
    }

    fun takeServer(id: String) {
        c.appScope.launch { c.sync.takeServer(id) }
    }

    init {
        // Страховка при каждом запуске: если систему перезапускали или приложение
        // останавливали принудительно, будильники ставятся заново.
        c.appScope.launch { ReminderEngine.rescheduleAll(c.appContext) }
        // Фоновый обмен раз в 15 минут — если сервер подключён (повторная постановка ничего не дублирует).
        c.sync.schedulePeriodic()
    }

    fun create(
        title: String,
        body: String,
        deadlineAt: Instant?,
        priority: Priority,
        reminders: List<Int>,
        onCreated: (Item) -> Unit = {},
    ) {
        viewModelScope.launch {
            val item = c.repository.create(title, body, deadlineAt, priority, reminders)
            onCreated(item)
        }
    }

    /** Записать задачу целиком: правка и «Отменить». */
    fun put(item: Item) {
        c.appScope.launch { c.repository.put(item) }
    }

    fun markDone(id: String) {
        c.appScope.launch { c.repository.markDone(id) }
    }

    fun setStatus(id: String, status: Status) {
        c.appScope.launch { c.repository.setStatus(id, status) }
    }

    /** Отложить смахиванием: на день позже, не раньше завтра. Возвращает новый срок для подписи. */
    fun postponeByDay(item: Item, now: Instant = Instant.now()): Instant? {
        val deadline = item.deadlineAt ?: return null
        val next = Postpone.byDay(deadline, now)
        c.appScope.launch { c.repository.reschedule(item.id, next) }
        return next
    }

    fun postponeByHours(item: Item, hours: Long, now: Instant = Instant.now()): Instant? {
        val deadline = item.deadlineAt ?: return null
        val next = Postpone.byHours(deadline, now, hours)
        c.appScope.launch { c.repository.reschedule(item.id, next) }
        return next
    }

    fun setDeadline(id: String, deadline: Instant) {
        c.appScope.launch { c.repository.reschedule(id, deadline) }
    }

    fun trash(id: String) {
        c.appScope.launch { c.repository.trash(id) }
    }

    fun restore(id: String) {
        c.appScope.launch { c.repository.restore(id) }
    }

    fun deleteForever(id: String) {
        c.appScope.launch { c.repository.deleteForever(id) }
    }

    fun emptyTrash() {
        c.appScope.launch { c.repository.emptyTrash() }
    }

    fun updateSettings(transform: (SettingsState) -> SettingsState) {
        val before = c.settings.current.quiet
        c.settings.update(transform)
        // Тихие часы общие для всех устройств: поменяли здесь — уходят на сервер.
        if (c.settings.current.quiet != before) c.sync.quietChangedLocally()
        // Тихие часы меняют, звонить ли со звуком, — расписание пересчитывается.
        c.appScope.launch { ReminderEngine.rescheduleAll(c.appContext) }
    }
}

enum class LoginProblem { WRONG_PASSWORD, TOO_MANY_ATTEMPTS, BUSY, NO_CONNECTION, SERVER }
