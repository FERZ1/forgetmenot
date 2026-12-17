package com.programulsky.forgetmenot.data

import android.content.Context
import com.programulsky.forgetmenot.alarm.AlarmScheduler
import com.programulsky.forgetmenot.alarm.ReminderActions
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Reminders
import com.programulsky.forgetmenot.domain.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Задачи на телефоне. Любое изменение сразу переставляет будильник задачи,
 * а действие человека (закрыл, перенёс, удалил) ещё и глушит её звонок,
 * если он идёт прямо сейчас.
 */
class ItemsRepository(
    private val context: Context,
    private val dao: ItemDao,
    private val scheduler: AlarmScheduler,
) {
    fun observeAll(): Flow<List<Item>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    suspend fun get(id: String): Item? = withContext(Dispatchers.IO) { dao.get(id)?.toDomain() }

    suspend fun schedulable(): List<Item> = withContext(Dispatchers.IO) { dao.schedulable().map { it.toDomain() } }

    suspend fun create(
        title: String,
        body: String,
        deadlineAt: Instant?,
        priority: Priority,
        reminders: List<Int>,
        now: Instant = Instant.now(),
    ): Item {
        val item = Item(
            id = UUID.randomUUID().toString(),
            title = title.trim().take(Item.MAX_TITLE),
            body = body.take(Item.MAX_BODY),
            deadlineAt = deadlineAt,
            priority = priority,
            // Без срока напоминаний не бывает — так же проверяет и сервер.
            reminders = if (deadlineAt == null) emptyList() else Reminders.clean(reminders),
            createdAt = now,
            updatedAt = now,
        )
        put(item)
        return item
    }

    /** Записать задачу целиком: правка в редакторе и «Отменить» после смахивания. */
    suspend fun put(item: Item) = withContext(Dispatchers.IO) {
        val existing = dao.get(item.id)
        val clean = item.copy(reminders = if (item.deadlineAt == null) emptyList() else Reminders.clean(item.reminders))
        dao.upsert(clean.toEntity(rev = existing?.rev ?: 0, dirty = true))
        ReminderActions.silence(context, item.id)
        scheduler.reschedule(clean)
    }

    suspend fun markDone(id: String, now: Instant = Instant.now()) =
        modify(id) { it.copy(status = Status.DONE, completedAt = now, snoozeAt = null, updatedAt = now) }

    suspend fun setStatus(id: String, status: Status, now: Instant = Instant.now()) = modify(id) {
        it.copy(
            status = status,
            completedAt = if (status == Status.DONE) now else null,
            snoozeAt = if (status.isOpen) it.snoozeAt else null,
            updatedAt = now,
        )
    }

    suspend fun reschedule(id: String, deadlineAt: Instant, now: Instant = Instant.now()) =
        modify(id) { it.copy(deadlineAt = deadlineAt, snoozeAt = null, updatedAt = now) }

    suspend fun trash(id: String, now: Instant = Instant.now()) =
        modify(id) { it.copy(deletedAt = now, snoozeAt = null, updatedAt = now) }

    suspend fun restore(id: String, now: Instant = Instant.now()) =
        modify(id) { it.copy(deletedAt = null, updatedAt = now) }

    suspend fun deleteForever(id: String) = withContext(Dispatchers.IO) {
        dao.delete(id)
        ReminderActions.silence(context, id)
        scheduler.cancel(id)
    }

    suspend fun emptyTrash() = withContext(Dispatchers.IO) {
        for (id in dao.trashIds()) deleteForever(id)
    }

    /** Корзина хранит 30 дней. */
    suspend fun purgeTrash(now: Instant = Instant.now()): Int = withContext(Dispatchers.IO) {
        dao.purgeTrash(now.minus(TRASH_KEEP).toEpochMilli())
    }

    /** «Отложить 10/30/60 минут» на звонке: срок не меняется, появляется повтор. */
    suspend fun snooze(id: String, until: Instant): Item? = withContext(Dispatchers.IO) {
        val item = dao.get(id)?.toDomain() ?: return@withContext null
        if (!item.isOpen) return@withContext null
        val next = item.copy(snoozeAt = until)
        save(next)
        next
    }

    /** Повтор прозвенел — отметка больше не нужна. Звонок при этом не глушится. */
    suspend fun clearSnooze(id: String): Item? = withContext(Dispatchers.IO) {
        val item = dao.get(id)?.toDomain() ?: return@withContext null
        val next = item.copy(snoozeAt = null)
        save(next)
        next
    }

    /** Изменить задачу по действию человека. Возвращает пару «было — стало» для «Отменить». */
    private suspend fun modify(id: String, transform: (Item) -> Item): Pair<Item, Item>? = withContext(Dispatchers.IO) {
        val before = dao.get(id)?.toDomain() ?: return@withContext null
        val after = transform(before)
        save(after)
        ReminderActions.silence(context, id)
        before to after
    }

    private suspend fun save(item: Item) {
        val existing = dao.get(item.id)
        dao.upsert(item.toEntity(rev = existing?.rev ?: 0, dirty = true))
        scheduler.reschedule(item)
    }

    private companion object {
        val TRASH_KEEP: Duration = Duration.ofDays(30)
    }
}
