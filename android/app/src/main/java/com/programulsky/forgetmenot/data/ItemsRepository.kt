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

/** Кому сообщать о правках: синхронизации — чтобы отправить их на сервер. */
interface ItemsListener {
    fun onLocalChange()

    suspend fun onDeletedForever(id: String, rev: Long)
}

/**
 * Задачи на телефоне. Любое изменение сразу переставляет будильник задачи,
 * а действие человека (закрыл, перенёс, удалил) ещё и глушит её звонок,
 * если он идёт прямо сейчас.
 *
 * Правка человека помечает запись «изменено здесь» — синхронизация отправит
 * её на сервер. Повтор звонка после «отложить» живёт только на этом
 * устройстве и такой отметки не ставит.
 */
class ItemsRepository(
    private val context: Context,
    private val dao: ItemDao,
    private val scheduler: AlarmScheduler,
) {
    @Volatile
    var listener: ItemsListener? = null

    fun observeAll(): Flow<List<Item>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    fun observeUnsent(): Flow<Int> = dao.observeDirtyCount()

    suspend fun get(id: String): Item? = withContext(Dispatchers.IO) { dao.get(id)?.toDomain() }

    /** Запись как она лежит в базе: с ревизией сервера и отметкой «изменено здесь». */
    suspend fun raw(id: String): ItemEntity? = withContext(Dispatchers.IO) { dao.get(id) }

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
    suspend fun put(item: Item) {
        withContext(Dispatchers.IO) {
            val clean = item.copy(reminders = if (item.deadlineAt == null) emptyList() else Reminders.clean(item.reminders))
            save(clean, markDirty = true)
            ReminderActions.silence(context, item.id)
        }
        listener?.onLocalChange()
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

    /** Удалить навсегда по действию человека. Сервер узнает об этом при синхронизации. */
    suspend fun deleteForever(id: String) {
        val rev = withContext(Dispatchers.IO) {
            val existing = dao.get(id)
            dao.delete(id)
            ReminderActions.silence(context, id)
            scheduler.cancel(id)
            existing?.rev ?: 0L
        }
        // Запись, которой сервер не видел, удалять там незачем.
        if (rev > 0) listener?.onDeletedForever(id, rev)
        listener?.onLocalChange()
    }

    suspend fun emptyTrash() {
        val ids = withContext(Dispatchers.IO) { dao.trashIds() }
        for (id in ids) deleteForever(id)
    }

    /** Корзина хранит 30 дней. Сервер чистит свою так же, поэтому на него это не отправляется. */
    suspend fun purgeTrash(now: Instant = Instant.now()): Int = withContext(Dispatchers.IO) {
        dao.purgeTrash(now.minus(TRASH_KEEP).toEpochMilli())
    }

    /** «Отложить 10/30/60 минут» на звонке: срок не меняется, появляется повтор. */
    suspend fun snooze(id: String, until: Instant): Item? = withContext(Dispatchers.IO) {
        val item = dao.get(id)?.toDomain() ?: return@withContext null
        if (!item.isOpen) return@withContext null
        val next = item.copy(snoozeAt = until)
        save(next, markDirty = false)
        next
    }

    /** Повтор прозвенел — отметка больше не нужна. Звонок при этом не глушится. */
    suspend fun clearSnooze(id: String): Item? = withContext(Dispatchers.IO) {
        val item = dao.get(id)?.toDomain() ?: return@withContext null
        val next = item.copy(snoozeAt = null)
        save(next, markDirty = false)
        next
    }

    // ------------------------------------------------------------ для синхронизации

    /** Изменённое здесь и не отправленное: запись и момент её последней правки. */
    suspend fun unsent(limit: Int): List<Pair<Item, ItemEntity>> = withContext(Dispatchers.IO) {
        dao.dirty(limit).map { it.toDomain() to it }
    }

    /** Сервер принял правку с ревизией [rev]. false — запись успели поменять ещё раз. */
    suspend fun markSynced(id: String, rev: Long, updatedAt: Long): Boolean = withContext(Dispatchers.IO) {
        val updated = dao.markSynced(id, rev, updatedAt) > 0
        if (!updated) dao.setRev(id, rev)
        updated
    }

    suspend fun setRev(id: String, rev: Long) = withContext(Dispatchers.IO) { dao.setRev(id, rev) }

    /** Версия с сервера: записывается как отправленная, будильник переставляется. */
    suspend fun applyFromServer(item: Item, rev: Long) = withContext(Dispatchers.IO) {
        dao.upsert(item.toEntity(rev = rev, dirty = false))
        // Задачу закрыли или удалили на другом устройстве — здесь она тоже замолкает.
        if (!item.isOpen) ReminderActions.silence(context, item.id)
        scheduler.reschedule(item)
    }

    /** Запись удалили навсегда на другом устройстве. */
    suspend fun deleteFromServer(id: String) = withContext(Dispatchers.IO) {
        dao.delete(id)
        ReminderActions.silence(context, id)
        scheduler.cancel(id)
    }

    suspend fun markAllForUpload() = withContext(Dispatchers.IO) { dao.markAllForUpload() }

    /**
     * Такой id на сервере уже занят записью другой учётной записи (телефон вошёл
     * под другим логином). Запись получает новый id и уходит на сервер как новая.
     */
    suspend fun rekey(id: String): String? = withContext(Dispatchers.IO) {
        val old = dao.get(id) ?: return@withContext null
        val fresh = old.copy(id = UUID.randomUUID().toString(), rev = 0, dirty = true)
        dao.upsert(fresh)
        dao.delete(id)
        ReminderActions.silence(context, id)
        scheduler.cancel(id)
        scheduler.reschedule(fresh.toDomain())
        fresh.id
    }

    // ----------------------------------------------------------------- внутреннее

    /** Изменить задачу по действию человека. Возвращает пару «было — стало» для «Отменить». */
    private suspend fun modify(id: String, transform: (Item) -> Item): Pair<Item, Item>? {
        val result = withContext(Dispatchers.IO) {
            val before = dao.get(id)?.toDomain() ?: return@withContext null
            val after = transform(before)
            save(after, markDirty = true)
            ReminderActions.silence(context, id)
            before to after
        }
        if (result != null) listener?.onLocalChange()
        return result
    }

    private suspend fun save(item: Item, markDirty: Boolean) {
        val existing = dao.get(item.id)
        val dirty = markDirty || existing?.dirty ?: true
        dao.upsert(item.toEntity(rev = existing?.rev ?: 0, dirty = dirty))
        scheduler.reschedule(item)
    }

    private companion object {
        val TRASH_KEEP: Duration = Duration.ofDays(30)
    }
}
