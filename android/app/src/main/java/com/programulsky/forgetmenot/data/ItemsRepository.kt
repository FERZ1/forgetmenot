package com.programulsky.forgetmenot.data

import android.content.Context
import android.net.Uri
import com.programulsky.forgetmenot.alarm.AlarmScheduler
import com.programulsky.forgetmenot.alarm.ReminderActions
import com.programulsky.forgetmenot.domain.AiResult
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.AppTime
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.Category
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Freq
import com.programulsky.forgetmenot.domain.HistoryEntry
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.MoneyRules
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Reminders
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.RepeatRules
import com.programulsky.forgetmenot.domain.ServerInfo
import com.programulsky.forgetmenot.domain.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** Кому сообщать о правках: синхронизации — чтобы отправить их на сервер. */
interface ItemsListener {
    fun onLocalChange()

    suspend fun onDeletedForever(id: String, rev: Long)
}

/** Почему категория не сохранилась. */
enum class CategoryProblem { EMPTY, TAKEN }

class CategoryException(val problem: CategoryProblem) : Exception(problem.name)

/**
 * Задачи на телефоне. Любое изменение сразу переставляет будильник задачи,
 * а действие человека (закрыл, перенёс, удалил) ещё и глушит её звонок,
 * если он идёт прямо сейчас.
 *
 * Правка человека помечает запись «изменено здесь» — синхронизация отправит
 * её на сервер. Повтор звонка после «отложить» живёт только на этом
 * устройстве и такой отметки не ставит.
 *
 * Содержимое этапа 4 (категории, теги, чек-лист, вложения) лежит отдельной
 * базой (data/ContentDatabase.kt), но для экранов и синхронизации запись одна:
 * всё содержимое пишется до отметки «изменено здесь», и обмен всегда видит
 * запись целиком.
 */
class ItemsRepository(
    private val context: Context,
    private val dao: ItemDao,
    private val contentDao: ContentDao,
    val files: AttachmentFiles,
    private val scheduler: AlarmScheduler,
) {
    @Volatile
    var listener: ItemsListener? = null

    fun observeAll(): Flow<List<Item>> = combine(dao.observeAll(), contentDao.observeAll()) { rows, contents ->
        val byId = contents.associateBy({ it.id }, { it.json })
        rows.map { row -> row.toDomain().withContent(ContentCodec.decode(byId[row.id])) }
    }

    fun observeUnsent(): Flow<Int> = dao.observeDirtyCount()

    /** Ближайшие сроки — для виджета «Ближайшее»: открытые задачи по времени срока, просроченные первыми. */
    suspend fun upcoming(limit: Int): List<Item> =
        withContext(Dispatchers.IO) { upcomingOf(dao.schedulable().map { it.toDomain() }, limit) }

    /** Список виджета поменялся — новый список; одинаковые подряд не повторяются. */
    fun upcomingChanges(limit: Int): Flow<List<Item>> =
        dao.observeAll().map { rows -> upcomingOf(rows.map { it.toDomain() }, limit) }.distinctUntilChanged()

    private fun upcomingOf(items: List<Item>, limit: Int): List<Item> =
        items.filter { it.isOpen && it.deadlineAt != null }.sortedBy { it.deadlineAt }.take(limit)

    fun observeCategories(): Flow<List<Category>> = contentDao.observeCategories().map { rows -> rows.map { it.toDomain() } }

    fun observeFiles(): Flow<List<FileEntity>> = contentDao.observeFiles()

    suspend fun get(id: String): Item? = withContext(Dispatchers.IO) { load(id) }

    /** Запись как она лежит в базе: с ревизией сервера и отметкой «изменено здесь». */
    suspend fun raw(id: String): ItemEntity? = withContext(Dispatchers.IO) { dao.get(id) }

    /** Для будильников: содержимое им не нужно. */
    suspend fun schedulable(): List<Item> = withContext(Dispatchers.IO) { dao.schedulable().map { it.toDomain() } }

    suspend fun create(
        title: String,
        body: String,
        deadlineAt: Instant?,
        priority: Priority,
        reminders: List<Int>,
        categoryIds: List<String> = emptyList(),
        tags: List<String> = emptyList(),
        repeat: Repeat? = null,
        money: Money? = null,
        alert: Alert = Alert.RING,
        aiPrompt: String? = null,
        aiProvider: String? = null,
        server: ServerInfo? = null,
        aiMode: String = AiRules.STANDARD,
        now: Instant = Instant.now(),
    ): Item {
        val item = ContentRules.clean(
            fitRepeat(
                Item(
                    id = UUID.randomUUID().toString(),
                    title = title.trim().take(Item.MAX_TITLE),
                    body = body.take(Item.MAX_BODY),
                    deadlineAt = deadlineAt,
                    priority = priority,
                    // Без срока напоминаний не бывает — так же проверяет и сервер.
                    reminders = if (deadlineAt == null) emptyList() else Reminders.clean(reminders),
                    createdAt = now,
                    updatedAt = now,
                    categoryIds = categoryIds,
                    tags = tags,
                    repeat = repeat,
                    money = money,
                    alert = alert,
                    // Запрос к ИИ (этап 7): id и время даёт телефон, отвечает сервер.
                    ai = AiRules.next(null, aiPrompt, aiProvider, now, mode = aiMode),
                    // Сервер (этап 8): запись-сервер — платёж с карточкой.
                    server = server,
                ),
            ),
        )
        withContext(Dispatchers.IO) {
            saveContent(item)
            saveRow(item, markDirty = true)
        }
        listener?.onLocalChange()
        return item
    }

    /**
     * Записать задачу целиком: правка в редакторе и «Отменить» после смахивания.
     * Вложения меняются только своими действиями: файл должен лежать там, куда указывает запись.
     * Запрос к ИИ: тот же текст и модель — прежний запрос, иначе новый; ответ пишет только сервер.
     */
    suspend fun put(item: Item) {
        withContext(Dispatchers.IO) {
            val stored = contentDao.get(item.id)?.let { ContentCodec.decode(it.json) }
            val clean = ContentRules.clean(
                fitRepeat(
                    item.copy(
                        reminders = if (item.deadlineAt == null) emptyList() else Reminders.clean(item.reminders),
                        attachments = stored?.attachments.orEmpty(),
                        ai = AiRules.next(stored?.ai, item.ai?.prompt, item.ai?.provider, Instant.now(), mode = item.ai?.mode),
                        aiResult = stored?.aiResult,
                    ),
                ),
            )
            saveContent(clean)
            saveRow(clean, markDirty = true)
            ReminderActions.silence(context, item.id)
        }
        listener?.onLocalChange()
    }

    /**
     * «Готово». Повторяющаяся задача не закрывается: срок переезжает на
     * следующий раз, в историю ложится «сделано», чек-лист начинается заново.
     */
    suspend fun markDone(id: String, now: Instant = Instant.now()): Pair<Item, Item>? =
        complete(id, now)?.let { it.before to it.after }

    /** Итог «Готово»: прежняя и новая версия записи и трата, если это был повторяющийся платёж. */
    data class Completed(val before: Item, val after: Item, val expense: Item?)

    /**
     * «Готово» («Оплачено» у записи с суммой). У повторяющегося платежа ещё и
     * записывается трата — отдельная выполненная запись с той же суммой и
     * ссылкой на платёж; разовый платёж, закрываясь, сам становится тратой.
     * Так же делают программа для Windows и сервер на кнопку в Telegram.
     */
    suspend fun complete(id: String, now: Instant = Instant.now()): Completed? {
        var repeating = false
        val (before, after) = modify(id) { item ->
            val rule = item.repeat
            val deadline = item.deadlineAt
            if (rule != null && deadline != null && item.isOpen) {
                repeating = true
                advanced(item, RepeatRules.afterDone(rule, deadline, now), done = true, now = now)
            } else {
                item.copy(status = Status.DONE, completedAt = now, snoozeAt = null, updatedAt = now)
            }
        } ?: return null
        val money = before.money
        val expense = if (repeating && money != null) {
            val paid = ContentRules.clean(
                Item(
                    id = UUID.randomUUID().toString(),
                    title = before.title,
                    status = Status.DONE,
                    createdAt = now,
                    updatedAt = now,
                    completedAt = now,
                    categoryIds = before.categoryIds,
                    tags = before.tags,
                    money = money.copy(of = before.id),
                ),
            )
            withContext(Dispatchers.IO) {
                saveContent(paid)
                saveRow(paid, markDirty = true)
            }
            listener?.onLocalChange()
            paid
        } else {
            null
        }
        return Completed(before, after, expense)
    }

    /** «Отменить» после «Готово»: запись — как была, записанная трата — удаляется. */
    suspend fun undoComplete(before: Item, expenseId: String?) {
        put(before)
        if (expenseId != null) deleteForever(expenseId)
    }

    /** Трата — уже потраченное (этап 6): выполненная запись с суммой на этот день. */
    suspend fun recordExpense(title: String, money: Money, spentAt: Instant, now: Instant = Instant.now()): Item? {
        val clean = ContentRules.cleanLine(title, Item.MAX_TITLE)
        val amount = MoneyRules.clean(money.copy(of = null))
        if (clean.isEmpty() || amount == null) return null
        val item = Item(
            id = UUID.randomUUID().toString(),
            title = clean,
            status = Status.DONE,
            createdAt = now,
            updatedAt = now,
            completedAt = spentAt,
            money = amount,
        )
        withContext(Dispatchers.IO) {
            saveContent(item)
            saveRow(item, markDirty = true)
        }
        listener?.onLocalChange()
        return item
    }

    suspend fun setStatus(id: String, status: Status, now: Instant = Instant.now()): Pair<Item, Item>? {
        if (status == Status.DONE) return markDone(id, now)
        return modify(id) {
            it.copy(
                status = status,
                completedAt = null,
                snoozeAt = if (status.isOpen) it.snoozeAt else null,
                updatedAt = now,
            )
        }
    }

    /**
     * Невыполненные разы повторяющихся задач, которым пора смениться следующими:
     * срок переезжает, в историю ложится «пропущено». Зовут будильник
     * обслуживания повторов, запуск приложения и фоновый обмен.
     */
    suspend fun advanceRepeats(now: Instant = Instant.now()): List<String> {
        val moved = withContext(Dispatchers.IO) {
            val ids = ArrayList<String>()
            for (row in dao.schedulable()) {
                val item = load(row.id) ?: continue
                val rule = item.repeat ?: continue
                val deadline = item.deadlineAt ?: continue
                if (!item.isOpen) continue
                val next = RepeatRules.catchUp(rule, deadline, item.reminders, now) ?: continue
                val after = ContentRules.clean(advanced(item, next, done = false, now = now))
                saveContent(after)
                saveRow(after, markDirty = true)
                // Уведомление о пропущенном разе убирается: его «Готово» закрыло бы уже следующий.
                ReminderActions.silence(context, item.id)
                ids.add(item.id)
            }
            ids
        }
        if (moved.isNotEmpty()) listener?.onLocalChange()
        return moved
    }

    /** Ближайший момент, когда какой-нибудь невыполненный раз сменится следующим. */
    suspend fun nextAdvance(): Instant? = withContext(Dispatchers.IO) { nextAdvanceLocked() }

    private suspend fun nextAdvanceLocked(): Instant? = dao.schedulable().mapNotNull { row ->
        val item = load(row.id) ?: return@mapNotNull null
        val rule = item.repeat ?: return@mapNotNull null
        val deadline = item.deadlineAt ?: return@mapNotNull null
        if (!item.isOpen) return@mapNotNull null
        RepeatRules.advanceAt(rule, deadline, item.reminders)
    }.minOrNull()

    suspend fun reschedule(id: String, deadlineAt: Instant, now: Instant = Instant.now()) =
        modify(id) { it.copy(deadlineAt = deadlineAt, snoozeAt = null, updatedAt = now) }

    suspend fun trash(id: String, now: Instant = Instant.now()) =
        modify(id) { it.copy(deletedAt = now, snoozeAt = null, updatedAt = now) }

    suspend fun restore(id: String, now: Instant = Instant.now()) =
        modify(id) { it.copy(deletedAt = null, updatedAt = now) }

    /** Закрепить наверху списков или открепить (0.10.0) — на всех устройствах. Звонок не глушит. */
    suspend fun setPinned(id: String, pinned: Boolean) =
        modify(id, silence = false) { it.copy(pinned = pinned, updatedAt = later(it.updatedAt)) }

    /** Удалить навсегда по действию человека. Сервер узнает об этом при синхронизации. */
    suspend fun deleteForever(id: String) {
        val rev = withContext(Dispatchers.IO) {
            val existing = dao.get(id)
            forgetFiles(id)
            dao.delete(id)
            contentDao.delete(id)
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
        val purged = dao.purgeTrash(now.minus(TRASH_KEEP).toEpochMilli())
        if (purged > 0) cleanupLocked()
        purged
    }

    /** «Отложить 10/30/60 минут» на звонке: срок не меняется, появляется повтор. */
    suspend fun snooze(id: String, until: Instant): Item? = withContext(Dispatchers.IO) {
        val item = dao.get(id)?.toDomain() ?: return@withContext null
        if (!item.isOpen) return@withContext null
        val next = item.copy(snoozeAt = until)
        saveRow(next, markDirty = false)
        next
    }

    /** Повтор прозвенел — отметка больше не нужна. Звонок при этом не глушится. */
    suspend fun clearSnooze(id: String): Item? = withContext(Dispatchers.IO) {
        val item = dao.get(id)?.toDomain() ?: return@withContext null
        val next = item.copy(snoozeAt = null)
        saveRow(next, markDirty = false)
        next
    }

    // ---------------------------------------------------------------- ИИ (этап 7)

    /** «Спросить ещё раз»: тот же запрос с новым id — сервер ответит заново. false — запроса нет. */
    suspend fun aiAskAgain(id: String, now: Instant = Instant.now()): Boolean {
        if (get(id)?.ai == null) return false
        val changed = modify(id, silence = false) { item ->
            item.copy(ai = item.ai?.let { AiRules.askAgain(it, now) }, updatedAt = later(item.updatedAt))
        }
        return changed != null
    }

    /**
     * Ответ ИИ с сервера, пока здесь лежит неотправленная правка задачи: его пишет
     * только сервер, правке он не мешает. Запись не помечается изменённой.
     */
    suspend fun setAiResult(id: String, result: AiResult?) = withContext(Dispatchers.IO) {
        if (dao.get(id) == null) return@withContext
        val parts = ContentCodec.decode(contentDao.get(id)?.json)
        if (parts.aiResult == result) return@withContext
        contentDao.put(ContentEntity(id, ContentCodec.encode(parts.copy(aiResult = result))))
    }

    // ---------------------------------------------------------------- чек-лист

    suspend fun checkAdd(id: String, text: String) =
        modifyContent(id) { it.copy(checklist = ContentRules.addEntry(it.checklist, text)) }

    suspend fun checkSet(id: String, entryId: String, text: String? = null, done: Boolean? = null) =
        modifyContent(id) { it.copy(checklist = ContentRules.setEntry(it.checklist, entryId, text, done)) }

    suspend fun checkRemove(id: String, entryId: String) =
        modifyContent(id) { it.copy(checklist = ContentRules.removeEntry(it.checklist, entryId)) }

    /** Переставить пункт на место [index] (считая с нуля). */
    suspend fun checkMove(id: String, entryId: String, index: Int) =
        modifyContent(id) { it.copy(checklist = ContentRules.moveEntry(it.checklist, entryId, index)) }

    // ---------------------------------------------------------------- категории

    suspend fun categories(): List<Category> = withContext(Dispatchers.IO) { contentDao.categories().map { it.toDomain() } }

    private fun sameName(a: String, b: String): Boolean = a.lowercase(Locale.ROOT) == b.lowercase(Locale.ROOT)

    suspend fun createCategory(name: String, color: String): Category {
        val category = withContext(Dispatchers.IO) {
            val clean = ContentRules.cleanLine(name, ContentRules.MAX_CATEGORY_NAME)
            if (clean.isEmpty()) throw CategoryException(CategoryProblem.EMPTY)
            val all = contentDao.categories()
            if (all.any { sameName(it.name, clean) }) throw CategoryException(CategoryProblem.TAKEN)
            val position = ((all.maxOfOrNull { it.position } ?: -1) + 1).coerceAtMost(ContentRules.MAX_CATEGORY_POSITION)
            val created = Category(UUID.randomUUID().toString(), clean, ContentRules.cleanColor(color), position)
            contentDao.putCategory(created.toEntity(dirty = true, known = false))
            created
        }
        listener?.onLocalChange()
        return category
    }

    suspend fun updateCategory(category: Category) {
        withContext(Dispatchers.IO) {
            val row = contentDao.category(category.id) ?: return@withContext
            val clean = ContentRules.cleanLine(category.name, ContentRules.MAX_CATEGORY_NAME)
            if (clean.isEmpty()) throw CategoryException(CategoryProblem.EMPTY)
            if (contentDao.categories().any { it.id != category.id && sameName(it.name, clean) }) {
                throw CategoryException(CategoryProblem.TAKEN)
            }
            contentDao.putCategory(row.copy(name = clean, color = ContentRules.cleanColor(category.color), dirty = true))
        }
        listener?.onLocalChange()
    }

    /** Порядок категорий: id по порядку. */
    suspend fun reorderCategories(ids: List<String>) {
        withContext(Dispatchers.IO) {
            ids.forEachIndexed { index, id ->
                val row = contentDao.category(id) ?: return@forEachIndexed
                val position = index.coerceAtMost(ContentRules.MAX_CATEGORY_POSITION)
                if (row.position != position) contentDao.putCategory(row.copy(position = position, dirty = true))
            }
        }
        listener?.onLocalChange()
    }

    /**
     * Удалить категорию. Записи остаются — только без неё. Записи не помечаются
     * изменёнными: сервер, получив удаление, сам уберёт категорию у своих записей.
     */
    suspend fun deleteCategory(id: String) {
        withContext(Dispatchers.IO) {
            val row = contentDao.category(id) ?: return@withContext
            contentDao.deleteCategory(id)
            if (row.known) contentDao.putCategoryDeletion(CategoryDeletionEntity(id, System.currentTimeMillis()))
            replaceCategoryLocked(id, null)
        }
        listener?.onLocalChange()
    }

    /**
     * Сменить категорию во всех записях (повтор категории с другого устройства)
     * или убрать её (удалена). Записи не помечаются изменёнными: сервер сделал
     * ту же замену у себя. Возвращает id затронутых записей.
     */
    suspend fun replaceCategoryInItems(from: String, to: String?): List<String> =
        withContext(Dispatchers.IO) { replaceCategoryLocked(from, to) }

    private suspend fun replaceCategoryLocked(from: String, to: String?): List<String> {
        val touched = mutableListOf<String>()
        for (row in contentDao.all()) {
            val parts = ContentCodec.decode(row.json)
            if (from !in parts.categoryIds) continue
            val ids = parts.categoryIds.mapNotNull { if (it == from) to else it }.distinct()
            contentDao.put(ContentEntity(row.id, ContentCodec.encode(parts.copy(categoryIds = ids))))
            touched += row.id
        }
        return touched
    }

    /** Отметить запись изменённой — чтобы она уехала на сервер ещё раз. */
    suspend fun touch(id: String) {
        modify(id, silence = false) { it.copy(updatedAt = later(it.updatedAt)) }
    }

    // ----------------------------------------------------------------- вложения

    /** Прикрепить файл, выбранный человеком: копия ложится к приложению, описание — в запись. */
    suspend fun attach(id: String, uri: Uri): Attachment {
        val attachment = withContext(Dispatchers.IO) {
            val item = load(id) ?: throw AttachException(AttachProblem.NO_ITEM)
            if (item.inTrash) throw AttachException(AttachProblem.NO_ITEM)
            if (item.attachments.size >= ContentRules.MAX_ATTACHMENTS) throw AttachException(AttachProblem.TOO_MANY)
            val attachmentId = UUID.randomUUID().toString()
            val imported = files.importUri(attachmentId, uri)
            contentDao.putFile(FileEntity(attachmentId, id, FileEntity.UPLOAD))
            Attachment(
                id = attachmentId,
                name = imported.name,
                mime = imported.mime,
                size = imported.size,
                sha256 = imported.sha256,
                createdAt = Instant.now(),
                uploaded = false,
            )
        }
        modifyContent(id) { it.copy(attachments = it.attachments + attachment) }
        return attachment
    }

    suspend fun detach(id: String, attachmentId: String) {
        modifyContent(id) { item -> item.copy(attachments = item.attachments.filter { it.id != attachmentId }) }
        withContext(Dispatchers.IO) {
            files.remove(attachmentId)
            contentDao.deleteFile(attachmentId)
        }
    }

    /** Копия файла здесь есть — путь к ней. */
    fun localFile(attachmentId: String): File? = files.file(attachmentId)?.takeIf { it.isFile }

    suspend fun markFileLocal(attachmentId: String, itemId: String) = withContext(Dispatchers.IO) {
        contentDao.putFile(FileEntity(attachmentId, itemId, FileEntity.LOCAL))
    }

    /** Убрать содержимое и файлы, которые больше не принадлежат ни одной записи. */
    suspend fun cleanup() = withContext(Dispatchers.IO) { cleanupLocked() }

    private suspend fun cleanupLocked() {
        val ids = dao.ids().toHashSet()
        val keep = HashSet<String>()
        for (row in contentDao.all()) {
            if (row.id !in ids) {
                contentDao.delete(row.id)
            } else {
                ContentCodec.decode(row.json).attachments.mapTo(keep) { it.id }
            }
        }
        for (f in contentDao.files()) {
            if (f.id !in keep) contentDao.deleteFile(f.id)
        }
        files.retain(keep)
    }

    /** Файлы записи, которой больше не будет. */
    private suspend fun forgetFiles(id: String, keep: Set<String> = emptySet()) {
        val parts = ContentCodec.decode(contentDao.get(id)?.json)
        for (a in parts.attachments) {
            if (a.id in keep) continue
            files.remove(a.id)
            contentDao.deleteFile(a.id)
        }
    }

    // ------------------------------------------------------------ для синхронизации

    /** Изменённое здесь и не отправленное: запись и момент её последней правки. */
    suspend fun unsent(limit: Int): List<Pair<Item, ItemEntity>> = withContext(Dispatchers.IO) {
        dao.dirty(limit).map { it.toDomain().withContent(ContentCodec.decode(contentDao.get(it.id)?.json)) to it }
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
        // Файлы вложений, которые убрали на другом устройстве, здесь больше не нужны.
        forgetFiles(item.id, keep = item.attachments.map { it.id }.toSet())
        saveContent(item)
        dao.upsert(item.toEntity(rev = rev, dirty = false))
        // Задачу закрыли или удалили на другом устройстве — здесь она тоже замолкает.
        if (!item.isOpen) ReminderActions.silence(context, item.id)
        scheduler.reschedule(item)
        if (item.repeat != null) scheduler.armAdvance(nextAdvanceLocked())
    }

    /** Запись удалили навсегда на другом устройстве. */
    suspend fun deleteFromServer(id: String) = withContext(Dispatchers.IO) {
        forgetFiles(id)
        dao.delete(id)
        contentDao.delete(id)
        ReminderActions.silence(context, id)
        scheduler.cancel(id)
    }

    suspend fun markAllForUpload() = withContext(Dispatchers.IO) { dao.markAllForUpload() }

    /**
     * Переход на этап 4: содержимое, которое сервер уже знал, а прежняя версия
     * приложения не хранила, — объединить со своим (своё могли добавить уже
     * после обновления). Записи не помечаются изменёнными: это и так версия сервера.
     */
    suspend fun mergeContentFromServer(id: String, server: ContentParts) = withContext(Dispatchers.IO) {
        if (dao.get(id) == null) return@withContext
        val local = ContentCodec.decode(contentDao.get(id)?.json)
        val merged = mergeContent(server, local)
        if (merged != local) contentDao.put(ContentEntity(id, ContentCodec.encode(merged)))
    }

    /** Содержимое записи по версии сервера — без правки самой записи (та же ревизия). */
    suspend fun setContentFromServer(id: String, server: ContentParts) = withContext(Dispatchers.IO) {
        if (dao.get(id) == null) return@withContext
        forgetFiles(id, keep = server.attachments.map { it.id }.toSet())
        contentDao.put(ContentEntity(id, ContentCodec.encode(server)))
    }

    /**
     * Такой id на сервере уже занят записью другой учётной записи (телефон вошёл
     * под другим логином). Запись получает новый id и уходит на сервер как новая.
     */
    suspend fun rekey(id: String): String? = withContext(Dispatchers.IO) {
        val old = dao.get(id) ?: return@withContext null
        val fresh = old.copy(id = UUID.randomUUID().toString(), rev = 0, dirty = true)
        contentDao.get(id)?.let { contentDao.put(ContentEntity(fresh.id, it.json)) }
        contentDao.moveFiles(id, fresh.id)
        dao.upsert(fresh)
        dao.delete(id)
        contentDao.delete(id)
        ReminderActions.silence(context, id)
        scheduler.cancel(id)
        scheduler.reschedule(fresh.toDomain())
        fresh.id
    }

    // ----------------------------------------------------------------- внутреннее

    private suspend fun load(id: String): Item? =
        dao.get(id)?.toDomain()?.withContent(ContentCodec.decode(contentDao.get(id)?.json))

    /**
     * Изменить задачу по действию человека. Возвращает пару «было — стало» для «Отменить».
     * [silence] — заглушить её звонок, если он идёт (закрыл, перенёс, удалил).
     */
    private suspend fun modify(id: String, silence: Boolean = true, transform: (Item) -> Item): Pair<Item, Item>? {
        val result = withContext(Dispatchers.IO) {
            val before = load(id) ?: return@withContext null
            val after = ContentRules.clean(transform(before))
            if (after.contentParts() != before.contentParts()) saveContent(after)
            saveRow(after, markDirty = true)
            if (silence) ReminderActions.silence(context, id)
            before to after
        }
        if (result != null) listener?.onLocalChange()
        return result
    }

    /** Правка содержимого: чек-лист, вложения. Звонок она не глушит. */
    private suspend fun modifyContent(id: String, transform: (Item) -> Item) =
        modify(id, silence = false) { before -> transform(before).copy(updatedAt = later(before.updatedAt)) }

    /** «Сейчас», но строго позже прежней правки: по этому моменту синхронизация узнаёт новую правку. */
    private fun later(previous: Instant): Instant {
        val now = Instant.now()
        return if (now.isAfter(previous)) now else previous.plusMillis(1)
    }

    private suspend fun saveContent(item: Item) {
        val parts = item.contentParts()
        if (parts.isEmpty && contentDao.get(item.id) == null) return
        contentDao.put(ContentEntity(item.id, ContentCodec.encode(parts)))
    }

    private suspend fun saveRow(item: Item, markDirty: Boolean) {
        val existing = dao.get(item.id)
        val dirty = markDirty || existing?.dirty ?: true
        dao.upsert(item.toEntity(rev = existing?.rev ?: 0, dirty = dirty))
        scheduler.reschedule(item)
        // Будильник обслуживания повторов — на ближайшую смену раза. Повтор сняли —
        // лишний будильник прозвенит впустую и переставится сам.
        if (item.repeat != null) scheduler.armAdvance(nextAdvanceLocked())
    }

    /** Следующий раз: срок переезжает, прежний — в историю, чек-лист — заново; в работе, если новый срок сегодня. */
    private fun advanced(item: Item, next: Instant, done: Boolean, now: Instant): Item {
        val deadline = item.deadlineAt
        val history = if (deadline == null) item.history else item.history + HistoryEntry(deadline, done, now)
        val today = now.atZone(AppTime.ZONE).toLocalDate()
        val day = next.atZone(AppTime.ZONE).toLocalDate()
        return item.copy(
            deadlineAt = next,
            status = if (day.isAfter(today)) Status.PLANNED else Status.ACTIVE,
            completedAt = null,
            snoozeAt = null,
            updatedAt = if (now.isAfter(item.updatedAt)) now else item.updatedAt.plusMillis(1),
            checklist = item.checklist.map { it.copy(done = false) },
            history = RepeatRules.cleanHistory(history),
        )
    }

    /**
     * Повтор без срока не бывает. Если расписание только что заведено (якорь —
     * сам срок), а день недели срока в него не входит, срок встаёт на первый
     * день по расписанию: «по пн и пт», заведённое в среду, начинается с пятницы.
     */
    private fun fitRepeat(item: Item): Item {
        val rule = item.repeat ?: return item
        val deadline = item.deadlineAt ?: return item.copy(repeat = null)
        val clean = RepeatRules.clean(rule)
        if (clean.anchor == deadline && clean.freq == Freq.WEEK && RepeatRules.weekdayOf(deadline) !in clean.days) {
            return item.copy(deadlineAt = RepeatRules.nextAfter(clean, deadline))
        }
        return item
    }

    private companion object {
        val TRASH_KEEP: Duration = Duration.ofDays(30)
    }
}

fun CategoryEntity.toDomain(): Category = Category(id = id, name = name, color = color, position = position)

fun Category.toEntity(dirty: Boolean, known: Boolean): CategoryEntity =
    CategoryEntity(id = id, name = name, color = color, position = position, dirty = dirty, known = known)
