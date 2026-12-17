package com.programulsky.forgetmenot.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.programulsky.forgetmenot.AppContainer
import com.programulsky.forgetmenot.alarm.ReminderEngine
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Postpone
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Status
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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

    init {
        // Страховка при каждом запуске: если систему перезапускали или приложение
        // останавливали принудительно, будильники ставятся заново.
        c.appScope.launch { ReminderEngine.rescheduleAll(c.appContext) }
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
        c.settings.update(transform)
        // Тихие часы меняют, звонить ли со звуком, — расписание пересчитывается.
        c.appScope.launch { ReminderEngine.rescheduleAll(c.appContext) }
    }
}
