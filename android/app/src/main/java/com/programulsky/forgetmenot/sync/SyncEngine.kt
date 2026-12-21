package com.programulsky.forgetmenot.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.programulsky.forgetmenot.AppContainer
import com.programulsky.forgetmenot.alarm.ReminderEngine
import com.programulsky.forgetmenot.container
import com.programulsky.forgetmenot.data.AccountState
import com.programulsky.forgetmenot.data.CONTENT_VERSION
import com.programulsky.forgetmenot.data.CategoryEntity
import com.programulsky.forgetmenot.data.FileEntity
import com.programulsky.forgetmenot.data.ItemEntity
import com.programulsky.forgetmenot.data.ItemsListener
import com.programulsky.forgetmenot.data.toDomain
import com.programulsky.forgetmenot.data.toEntity
import com.programulsky.forgetmenot.domain.Category
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.QuietHours
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Что показывает индикатор связи. */
sealed interface SyncStatus {
    /** Сервер не подключён — телефон работает сам по себе, как на этапе 1. */
    data object Off : SyncStatus

    data object Running : SyncStatus

    /** На связи, всё отправлено. */
    data class Ok(val at: Instant) : SyncStatus

    /** Нет связи. Это обычный режим, а не ошибка: напоминания звонят, правки уедут позже. */
    data class Offline(val since: Instant) : SyncStatus

    /** Устройство отключили или срок входа истёк. Единственное состояние, которое требует действия. */
    data object NeedsLogin : SyncStatus

    data class Failed(val message: String) : SyncStatus
}

/** Почему файл вложения не открылся. */
enum class FetchProblem { NOT_UPLOADED, OFFLINE, NOT_SIGNED_IN, DAMAGED, UNKNOWN }

class FetchException(val problem: FetchProblem, cause: Throwable? = null) : Exception(problem.name, cause)

/**
 * Синхронизация с сервером.
 *
 * Один обмен — один запрос: отправить свои правки (с базой — версией, которую
 * устройство видело от сервера последней), удаления навсегда и реакции на
 * звонки, принять изменения с прошлого раза. Сливает правки сервер
 * (server/fmn/sync.py); здесь только применяются его ответы.
 *
 * Когда: сразу после любой правки (с паузой в полторы секунды, чтобы серия
 * правок ушла одним запросом), при открытии приложения, раз в 15 минут в фоне
 * и, если связи не было, — как только она появится.
 */
class SyncEngine(private val app: Context, private val c: AppContainer) : ItemsListener {
    private val mutex = Mutex()

    private val _status = MutableStateFlow(initialStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    // Под замком самого объекта (@Synchronized): просьба об обмене не должна потеряться
    // в тот момент, когда предыдущий обмен как раз заканчивается.
    private var requested = false
    private var worker: Job? = null

    private fun initialStatus(): SyncStatus {
        if (c.account.current == null) return SyncStatus.Off
        if (c.account.needsLogin) return SyncStatus.NeedsLogin
        val last = c.account.lastSyncAt
        return if (last > 0) SyncStatus.Ok(Instant.ofEpochMilli(last)) else SyncStatus.Running
    }

    private val active: Boolean get() = c.account.current != null && !c.account.needsLogin

    override fun onLocalChange() = requestSync()

    /** Пишется и без входа: удалённое здесь должно исчезнуть и на сервере, как только вход появится. */
    override suspend fun onDeletedForever(id: String, rev: Long) {
        val dao = c.syncDao
        dao.putDeletion(DeletionEntity(id, rev, System.currentTimeMillis()))
        dao.deleteBase(id)
        dao.deleteConflict(id)
    }

    /** Попросить обмен. Серия просьб подряд сливается в один обмен; идущий обмен не прерывается. */
    @Synchronized
    fun requestSync(delayMs: Long = DEBOUNCE_MS) {
        if (!active) return
        requested = true
        if (worker != null) return
        worker = c.appScope.launch {
            delay(delayMs)
            while (takeRequest()) {
                try {
                    syncNow()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // syncNow сам сообщает о сбоях; здесь — только чтобы очередь обменов не встала.
                }
            }
        }
    }

    @Synchronized
    private fun takeRequest(): Boolean {
        if (!requested) {
            worker = null
            return false
        }
        requested = false
        return true
    }

    suspend fun syncNow(): SyncStatus {
        val result = mutex.withLock {
            val account = c.account.current
            when {
                account == null -> SyncStatus.Off
                c.account.needsLogin -> SyncStatus.NeedsLogin
                else -> {
                    // «На связи» не мигает «синхронизацией» на каждой правке;
                    // после ошибки или без связи видно, что попытка идёт.
                    if (_status.value !is SyncStatus.Ok) _status.value = SyncStatus.Running
                    attempt(account)
                }
            }
        }
        // Пока шёл обмен, могли выйти из учётной записи — тогда индикатор гаснет.
        val shown = if (c.account.current == null) SyncStatus.Off else result
        _status.value = shown
        return shown
    }

    private suspend fun attempt(account: AccountState): SyncStatus = try {
        // Разбор сотен записей — не для главного потока, даже если обмен попросил экран.
        withContext(Dispatchers.IO) { exchange(account) }
        c.account.lastSyncAt = System.currentTimeMillis()
        SyncStatus.Ok(Instant.now())
    } catch (e: AuthException) {
        // Ключ устройства отозван или истёк. Стучаться с ним дальше бессмысленно — ждём нового входа.
        c.account.needsLogin = true
        cancelWork()
        SyncStatus.NeedsLogin
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        scheduleRetry()
        if (Api.isOffline(e)) SyncStatus.Offline(Instant.now()) else SyncStatus.Failed(e.message ?: e.javaClass.simpleName)
    }

    // ------------------------------------------------------------------ вход

    suspend fun signIn(server: String, login: String, password: String, deviceName: String) {
        signedIn(server, login, deviceName, c.api.login(server, login, password, deviceName))
    }

    /**
     * Регистрация из приложения (0.5.1): новый пользователь на сервере и сразу
     * вход с этого телефона. Всё, что уже есть здесь, уезжает в новую учётную запись.
     */
    suspend fun signUp(server: String, login: String, password: String, deviceName: String) {
        signedIn(server, login, deviceName, c.api.register(server, login, password, deviceName))
    }

    private suspend fun signedIn(server: String, login: String, deviceName: String, reply: LoginResult) {
        val key = "${server.lowercase()}|${login.lowercase()}"
        mutex.withLock {
            if (c.account.boundTo != key) startOver()
            c.account.boundTo = key
            c.account.signIn(AccountState(server, login, deviceName, reply.deviceId, reply.token))
        }
        schedulePeriodic()
        syncNow()
    }

    /**
     * Первый вход или вход под другой учётной записью: прежние сверки с сервером
     * не годятся. Всё, что есть на телефоне, уезжает на сервер как новое; что
     * совпадёт с уже лежащим там — сольётся, что разойдётся — придёт на выбор.
     */
    private suspend fun startOver() {
        val dao = c.syncDao
        c.account.cursor = null
        c.account.instanceId = null
        c.account.lastSyncAt = 0L
        // Свои тихие часы, если их здесь меняли, едут на сервер; нетронутые — берутся с сервера.
        c.account.settingsDirty = c.settings.current.quiet != QuietHours.DEFAULT
        dao.clearBases()
        dao.clearConflicts()
        dao.clearDeletions()
        dao.clearAcks()
        c.account.categoriesTag = null
        c.contentDao.markAllCategoriesForUpload()
        c.contentDao.clearCategoryDeletions()
        c.repository.markAllForUpload()
    }

    /** Выход: задачи остаются на телефоне и звонят как прежде, обмен прекращается. */
    suspend fun signOut() {
        val account = c.account.current ?: return
        val revoke = !c.account.needsLogin
        c.account.signOut()
        cancelWork()
        _status.value = SyncStatus.Off
        // Ключ устройства отзывается и на сервере; без связи он просто истечёт сам.
        if (revoke) runCatching { c.api.logout(account) }
    }

    // -------------------------------------------------------------- конфликты

    /** Оставить версию этого телефона: отправить её поверх серверной. */
    suspend fun keepMine(id: String) {
        val dao = c.syncDao
        val conflict = dao.conflict(id) ?: return
        val server = conflict.serverJson?.let { Protocol.parseItem(it) }
        if (server == null) {
            // На другом устройстве её удалили навсегда — создать заново.
            c.repository.setRev(id, 0)
            dao.deleteBase(id)
        } else {
            // База = нынешняя версия сервера: сервер увидит, что её с тех пор не трогали, и возьмёт нашу целиком.
            c.repository.setRev(id, server.rev)
            dao.putBase(BaseEntity(id, server.json))
        }
        dao.deleteConflict(id)
        requestSync(0)
    }

    /** Взять версию сервера (или согласиться с удалением). */
    suspend fun takeServer(id: String) {
        val dao = c.syncDao
        val conflict = dao.conflict(id) ?: return
        val server = conflict.serverJson?.let { Protocol.parseItem(it) }
        if (server == null) {
            c.repository.deleteFromServer(id)
            dao.deleteBase(id)
        } else {
            c.repository.applyFromServer(server.toItem(c.repository.get(id)), server.rev)
            dao.putBase(BaseEntity(id, server.json))
        }
        dao.deleteConflict(id)
    }

    // ---------------------------------------------------------- реакции на звонок

    suspend fun recordAck(itemId: String, fireAt: Long, offsetMin: Int, action: String, snoozeUntil: Long?) {
        if (!active) return
        c.syncDao.addAck(
            AckEntity(
                itemId = itemId,
                fireAt = fireAt,
                offsetMin = offsetMin,
                action = action,
                snoozeUntil = snoozeUntil,
                actedAt = System.currentTimeMillis(),
            ),
        )
        requestSync(0)
    }

    /** Тихие часы поменяли здесь — отправить на сервер, они общие для всех устройств. */
    fun quietChangedLocally() {
        if (c.account.current == null) return
        c.account.settingsDirty = true
        requestSync()
    }

    // ------------------------------------------------------------- расписание

    fun schedulePeriodic() {
        if (!active) return
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(networkConstraint())
            .build()
        workManager()?.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun scheduleRetry() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(networkConstraint())
            .setInitialDelay(30, TimeUnit.SECONDS)
            .build()
        workManager()?.enqueueUniqueWork(RETRY_WORK, ExistingWorkPolicy.KEEP, request)
    }

    private fun cancelWork() {
        val wm = workManager() ?: return
        wm.cancelUniqueWork(PERIODIC_WORK)
        wm.cancelUniqueWork(RETRY_WORK)
    }

    /** WorkManager поднимается вместе с приложением; если это ещё не случилось — обмен подождёт следующего повода. */
    private fun workManager(): WorkManager? = try {
        WorkManager.getInstance(app)
    } catch (e: IllegalStateException) {
        null
    }

    private fun networkConstraint(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    // ------------------------------------------------------------------ обмен

    private suspend fun exchange(account: AccountState) {
        val dao = c.syncDao
        val repo = c.repository
        prepareContent()
        var rounds = 0
        while (rounds < MAX_ROUNDS) {
            rounds++
            val conflicted = dao.conflictIds().toSet()

            val changes = JSONArray()
            val sent = mutableMapOf<String, Pair<Item, ItemEntity>>()
            var budget = MAX_REQUEST_BYTES
            val candidates = repo.unsent(MAX_CHANGES * 2).filter { it.first.id !in conflicted }
            for ((item, entity) in candidates) {
                if (sent.size >= MAX_CHANGES) break
                val base = dao.base(item.id)?.json
                val change = JSONObject()
                    .put("item", Protocol.itemJson(item))
                    .put("base", if (base == null) JSONObject.NULL else JSONObject(base))
                    .put("base_rev", entity.rev)
                    .put("force", false)
                val size = change.toString().toByteArray(Charsets.UTF_8).size
                if (size > budget && sent.isNotEmpty()) break
                budget -= size
                changes.put(change)
                sent[item.id] = item to entity
            }

            val deletions = dao.deletions(MAX_DELETIONS)
            val deletionsJson = JSONArray()
            for (d in deletions) {
                deletionsJson.put(JSONObject().put("id", d.id).put("base_rev", d.baseRev).put("force", false))
            }

            val acks = dao.acks(MAX_ACKS)
            val acksJson = JSONArray()
            for (a in acks) {
                acksJson.put(
                    JSONObject()
                        .put("item_id", a.itemId)
                        .put("fire_at", Protocol.iso(Instant.ofEpochMilli(a.fireAt)))
                        .put("offset_min", a.offsetMin)
                        .put("action", a.action)
                        .put("snooze_until", a.snoozeUntil?.let { Protocol.iso(Instant.ofEpochMilli(it)) } ?: JSONObject.NULL)
                        .put("acted_at", Protocol.iso(Instant.ofEpochMilli(a.actedAt))),
                )
            }

            // Категории — отдельным списком: новая запись может ссылаться на только что заведённую.
            val sentCategories = c.contentDao.categories().filter { it.dirty }
            val categoryChanges = JSONArray()
            for (row in sentCategories) categoryChanges.put(Protocol.categoryJson(row.toDomain()))
            val categoryDeletions = JSONArray()
            for (d in c.contentDao.categoryDeletions()) categoryDeletions.put(d.id)

            val request = JSONObject()
                .put("instance_id", c.account.instanceId ?: JSONObject.NULL)
                .put("cursor", c.account.cursor ?: JSONObject.NULL)
                .put("changes", changes)
                .put("deletions", deletionsJson)
                .put("acks", acksJson)
                .put("limit", PULL_LIMIT)
                .put("categories_tag", c.account.categoriesTag ?: JSONObject.NULL)
                .put("category_changes", categoryChanges)
                .put("category_deletions", categoryDeletions)
            val sendSettings = c.account.settingsDirty
            val sentQuiet = c.settings.current.quiet
            if (sendSettings) {
                request.put(
                    "settings",
                    JSONObject()
                        .put("quiet_enabled", sentQuiet.enabled)
                        .put("quiet_from", sentQuiet.from.toString())
                        .put("quiet_to", sentQuiet.to.toString()),
                )
            }

            val reply = c.api.sync(account, request)

            if (reply.reset) {
                // Сервер — другой экземпляр базы: подняли заново или восстановили из копии.
                // Всё своё уходит на сервер заново, но не «поверх»: что совпало с сервером —
                // тихо сойдётся, что разошлось — придёт на выбор. Перезаписывать нельзя:
                // устройство со старыми данными, синхронизированное последним, молча затёрло
                // бы более свежие правки остальных.
                c.account.instanceId = reply.instanceId
                c.account.cursor = null
                c.account.categoriesTag = null
                c.contentDao.markAllCategoriesForUpload()
                c.contentDao.clearCategoryDeletions()
                repo.markAllForUpload()
                dao.clearBases()
                dao.clearConflicts()
                continue
            }
            if (c.account.instanceId == null) c.account.instanceId = reply.instanceId

            var again = false
            val sentById = sentCategories.associateBy { it.id }
            for (result in reply.categoryResults) {
                if (applyCategoryResult(result, sentById[result.id])) again = true
            }
            reply.categories?.let { applyCategories(it) }
            if (reply.categoriesTag.isNotEmpty()) c.account.categoriesTag = reply.categoriesTag
            for (result in reply.results) {
                if (applyResult(result, sent[result.id])) again = true
            }
            for (result in reply.deletionResults) applyDeletionResult(result)
            if (acks.isNotEmpty()) dao.deleteAcksUpTo(acks.last().seq)
            // Если тихие часы успели поменять ещё раз, пока шёл запрос, — отметка остаётся до следующего обмена.
            if (sendSettings && c.settings.current.quiet == sentQuiet) c.account.settingsDirty = false

            val pendingDeletions = dao.deletionIds().toSet()
            for (server in reply.items) applyPulled(server, pendingDeletions)
            for (id in reply.deleted) applyDeleted(id)
            c.account.cursor = reply.cursor
            reply.quiet?.let { applyQuiet(it) }
            // Полная перекачка ради содержимого дошла до конца.
            if (c.account.contentRefresh && !reply.more) {
                c.account.contentRefresh = false
                c.account.contentReady = true
            }
            uploadPending(account)

            val moreToSend = candidates.size > sent.size || deletions.size >= MAX_DELETIONS || acks.size >= MAX_ACKS
            if (!reply.more && !moreToSend && !again) break
        }
    }

    // ------------------------------------------------- переход на этап 4

    private fun contentOf(server: ServerItem) = server.content

    /**
     * Прежняя версия приложения не хранила категории, теги, чек-листы и вложения,
     * но базы (версии сервера) с ними у неё есть. Если отправить правку записи
     * без них, сервер решит, что их здесь убрали, — поэтому до первой отправки
     * содержимое берётся из баз (один раз), а затем все записи перекачиваются
     * с сервера, чтобы содержимое появилось и у тех, чья база его не несёт.
     */
    private suspend fun prepareContent() {
        if (c.account.contentVersion < CONTENT_VERSION) {
            // Новые поля записи (этап 5: повтор и история): прежняя версия их не
            // хранила — тот же переход, что и на этап 4, ещё раз.
            c.account.contentFromBases = false
            c.account.contentRefresh = false
            c.account.contentReady = false
            c.account.contentVersion = CONTENT_VERSION
        }
        if (!c.account.contentFromBases) {
            for (base in c.syncDao.bases()) {
                val json = runCatching { JSONObject(base.json) }.getOrNull() ?: continue
                val parts = Protocol.contentOf(json)
                if (!parts.isEmpty) c.repository.mergeContentFromServer(base.id, parts)
            }
            c.account.contentFromBases = true
        }
        if (!c.account.contentReady && !c.account.contentRefresh) {
            c.account.cursor = null
            c.account.contentRefresh = true
        }
    }

    // ------------------------------------------------------------- категории

    /** Ответ сервера на правку категории. true — нужен ещё один круг обмена. */
    private suspend fun applyCategoryResult(result: CategoryResultEntry, sent: CategoryEntity?): Boolean {
        val content = c.contentDao
        when (result.result) {
            "ok" -> if (sent != null) content.markCategorySynced(sent.id, sent.name, sent.color, sent.position)
            "duplicate" -> {
                // Такую же категорию раньше завели на другом устройстве — переходим на неё.
                val existing = result.category ?: return false
                c.repository.replaceCategoryInItems(result.id, existing.id)
                content.deleteCategory(result.id)
                content.putCategory(existing.toEntity(dirty = false, known = true))
            }
            "gone" -> content.deleteCategoryDeletion(result.id)
            "rejected" -> {
                content.deleteCategoryDeletion(result.id)
                val server = result.category
                when {
                    // Имя занято другой категорией — остаётся версия сервера.
                    server != null -> content.putCategory(server.toEntity(dirty = false, known = true))
                    result.detail == ID_TAKEN -> {
                        // Чужой id (вход под другой учётной записью): категория уходит под новым.
                        val row = content.category(result.id) ?: return false
                        val fresh = row.copy(id = UUID.randomUUID().toString(), dirty = true, known = false)
                        content.putCategory(fresh)
                        content.deleteCategory(result.id)
                        for (id in c.repository.replaceCategoryInItems(result.id, fresh.id)) c.repository.touch(id)
                        return true
                    }
                    // Сервер такую правку не примет и в следующий раз — не слать её вечно.
                    sent != null -> content.markCategorySynced(sent.id, sent.name, sent.color, sent.position)
                }
            }
        }
        return false
    }

    /**
     * Весь список категорий с сервера. Категория, которую сервер уже видел и
     * которой в списке нет, удалена на другом устройстве.
     */
    private suspend fun applyCategories(list: List<Category>) {
        val content = c.contentDao
        val server = list.map { it.id }.toSet()
        for (row in content.categories()) {
            if (row.id in server || !row.known || row.dirty) continue
            content.deleteCategory(row.id)
            c.repository.replaceCategoryInItems(row.id, null)
        }
        for (category in list) {
            val row = content.category(category.id)
            if (row != null && row.dirty) continue
            content.putCategory(category.toEntity(dirty = false, known = true))
        }
    }

    // -------------------------------------------------------------- вложения

    /** Описание вложения уже на сервере: оно есть в базе — последней версии, которую сервер принял. */
    private suspend fun knownToServer(itemId: String, attachmentId: String): Boolean {
        val base = c.syncDao.base(itemId)?.json ?: return false
        val list = runCatching { JSONObject(base).optJSONArray("attachments") }.getOrNull() ?: return false
        for (i in 0 until list.length()) {
            if (list.optJSONObject(i)?.optString("id") == attachmentId) return true
        }
        return false
    }

    /** Загрузить файлы, прикреплённые здесь, — когда их описание уже на сервере. */
    private suspend fun uploadPending(account: AccountState) {
        val content = c.contentDao
        for (pending in content.pendingUploads()) {
            val item = c.repository.get(pending.itemId)
            if (item == null) {
                content.deleteFile(pending.id)
                continue
            }
            if (item.attachments.none { it.id == pending.id }) {
                c.files.remove(pending.id)
                content.deleteFile(pending.id)
                continue
            }
            if (!knownToServer(pending.itemId, pending.id)) continue
            val file = c.repository.localFile(pending.id)
            if (file == null) {
                // Файл пропал с телефона — загрузить нечего.
                content.deleteFile(pending.id)
                continue
            }
            try {
                c.api.uploadAttachment(account, pending.id, file)
                content.putFile(pending.copy(state = FileEntity.LOCAL))
                c.account.setStorageProblem(null)
            } catch (e: ServerException) {
                when (e.code) {
                    // Описание ещё не доехало — в следующий раз.
                    404 -> continue
                    // Файл здесь не совпал со своим описанием — повторять бесполезно.
                    409 -> content.putFile(pending.copy(state = FileEntity.LOCAL))
                    507 -> {
                        c.account.setStorageProblem(e.detail ?: "disk")
                        break
                    }
                    else -> throw e
                }
            }
        }
    }

    /** Файл вложения: копия на телефоне или скачанный с сервера (с проверкой sha256). */
    suspend fun fetchAttachment(itemId: String, attachmentId: String): File {
        val item = c.repository.get(itemId) ?: throw FetchException(FetchProblem.UNKNOWN)
        val attachment = item.attachments.firstOrNull { it.id == attachmentId } ?: throw FetchException(FetchProblem.UNKNOWN)
        c.repository.localFile(attachmentId)?.let { return it }
        val account = c.account.current ?: throw FetchException(FetchProblem.NOT_SIGNED_IN)
        if (c.account.needsLogin) throw FetchException(FetchProblem.NOT_SIGNED_IN)
        val saved = try {
            c.api.downloadAttachment(account, attachmentId) { input -> c.files.save(attachmentId, input, attachment.sha256) }
        } catch (e: AuthException) {
            throw FetchException(FetchProblem.NOT_SIGNED_IN, e)
        } catch (e: ServerException) {
            throw FetchException(if (e.code == 409) FetchProblem.NOT_UPLOADED else FetchProblem.UNKNOWN, e)
        } catch (e: IOException) {
            throw FetchException(FetchProblem.OFFLINE, e)
        }
        if (!saved) throw FetchException(FetchProblem.DAMAGED)
        c.repository.markFileLocal(attachmentId, itemId)
        return c.repository.localFile(attachmentId) ?: throw FetchException(FetchProblem.UNKNOWN)
    }

    /** Применить ответ сервера на отправленную правку. true — нужен ещё один круг обмена. */
    private suspend fun applyResult(result: SyncResultEntry, sent: Pair<Item, ItemEntity>?): Boolean {
        val dao = c.syncDao
        val repo = c.repository
        val (item, entity) = sent ?: return false
        when (result.result) {
            "ok" -> {
                val rev = result.rev ?: return false
                repo.markSynced(item.id, rev, entity.updatedAt)
                // Сервер теперь держит ровно то, что мы отправили, — это и есть новая база.
                dao.putBase(BaseEntity(item.id, Protocol.itemJson(item).toString()))
            }
            "merged" -> {
                val server = result.item ?: return false
                val rev = result.rev ?: server.rev
                if (repo.markSynced(item.id, rev, entity.updatedAt)) {
                    // Здесь с момента отправки ничего не меняли — берём слитую версию.
                    repo.applyFromServer(server.toItem(repo.get(item.id)), rev)
                } else {
                    // Поменяли ещё раз — правка уйдёт следующим обменом, а ответ ИИ
                    // (его пишет только сервер) берём уже сейчас.
                    repo.setAiResult(item.id, server.aiResult)
                }
                dao.putBase(BaseEntity(item.id, server.json))
            }
            "conflict" -> dao.putConflict(
                ConflictEntity(item.id, result.item?.json, result.detail, System.currentTimeMillis()),
            )
            "rejected" -> if (result.detail == ID_TAKEN) {
                // Вход под другой учётной записью того же сервера: запись уходит туда как новая.
                repo.rekey(item.id)
                return true
            } else {
                // Сервер правку не примет и в следующий раз — не слать её вечно.
                repo.markSynced(item.id, entity.rev, entity.updatedAt)
            }
            else -> repo.markSynced(item.id, entity.rev, entity.updatedAt)
        }
        return false
    }

    private suspend fun applyDeletionResult(result: SyncResultEntry) {
        val dao = c.syncDao
        val server = result.item
        if (result.result == "conflict" && server != null) {
            // Пока запись лежала здесь в корзине, её поменяли на другом устройстве — свежая правка важнее.
            c.repository.applyFromServer(server.toItem(null), server.rev)
            dao.putBase(BaseEntity(server.id, server.json))
        }
        dao.deleteDeletion(result.id)
    }

    private suspend fun applyPulled(server: ServerItem, pendingDeletions: Set<String>) {
        val dao = c.syncDao
        val repo = c.repository
        val raw = repo.raw(server.id)
        if (raw == null) {
            if (server.id in pendingDeletions) return
            repo.applyFromServer(server.toItem(null), server.rev)
            dao.putBase(BaseEntity(server.id, server.json))
            return
        }
        if (raw.rev >= server.rev) {
            // Перекачка после обновления: ревизия та же, но содержимое этапа 4 телефон раньше не хранил.
            if (c.account.contentRefresh && !raw.dirty && dao.conflict(server.id) == null) {
                repo.setContentFromServer(server.id, contentOf(server))
                dao.putBase(BaseEntity(server.id, server.json))
            }
            return
        }
        val conflict = dao.conflict(server.id)
        if (conflict != null) {
            // Выбор ещё не сделан — показывать будем самую свежую версию сервера.
            dao.putConflict(conflict.copy(serverJson = server.json))
            return
        }
        // Здесь есть неотправленная правка: её сольёт сервер при следующей отправке.
        // Ответ ИИ (этап 7) пишет только сервер — его берём сразу, он правке не мешает.
        if (raw.dirty) {
            repo.setAiResult(server.id, server.aiResult)
            return
        }
        repo.applyFromServer(server.toItem(repo.get(server.id)), server.rev)
        dao.putBase(BaseEntity(server.id, server.json))
    }

    private suspend fun applyDeleted(id: String) {
        val dao = c.syncDao
        val raw = c.repository.raw(id) ?: return
        if (raw.dirty) {
            dao.putConflict(ConflictEntity(id, null, DELETED_ELSEWHERE, System.currentTimeMillis()))
            return
        }
        c.repository.deleteFromServer(id)
        dao.deleteBase(id)
        dao.deleteConflict(id)
    }

    private suspend fun applyQuiet(incoming: QuietSettings) {
        if (c.account.settingsDirty) return
        val next = QuietHours(incoming.enabled, incoming.from, incoming.to)
        if (c.settings.current.quiet == next) return
        c.settings.update { it.copy(quiet = next) }
        // Тихие часы решают, звонить ли со звуком, — расписание пересчитывается.
        ReminderEngine.rescheduleAll(app)
    }

    companion object {
        const val DELETED_ELSEWHERE = "deleted_elsewhere"

        /** Ответ сервера на чужой id (server/fmn/api/sync.py, apply_change). */
        private const val ID_TAKEN = "id занят"
        private const val DEBOUNCE_MS = 1_500L
        private const val MAX_ROUNDS = 50
        private const val MAX_CHANGES = 100
        private const val MAX_DELETIONS = 200
        private const val MAX_ACKS = 200
        private const val PULL_LIMIT = 200
        private const val MAX_REQUEST_BYTES = 1_200_000
        private const val PERIODIC_WORK = "sync-periodic"
        private const val RETRY_WORK = "sync-retry"
    }
}

/** Фоновый обмен по расписанию WorkManager. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        when (applicationContext.container().sync.syncNow()) {
            is SyncStatus.Offline, is SyncStatus.Failed -> Result.retry()
            else -> Result.success()
        }
}
