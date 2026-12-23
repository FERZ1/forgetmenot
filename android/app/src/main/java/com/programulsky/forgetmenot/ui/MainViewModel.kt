package com.programulsky.forgetmenot.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.programulsky.forgetmenot.AppContainer
import com.programulsky.forgetmenot.alarm.ReminderEngine
import com.programulsky.forgetmenot.data.AccountState
import com.programulsky.forgetmenot.data.AttachException
import com.programulsky.forgetmenot.data.AttachProblem
import com.programulsky.forgetmenot.data.CategoryException
import com.programulsky.forgetmenot.data.CategoryProblem
import com.programulsky.forgetmenot.data.FileEntity
import com.programulsky.forgetmenot.data.ItemsRepository
import com.programulsky.forgetmenot.data.SettingsState
import com.programulsky.forgetmenot.sync.Api
import com.programulsky.forgetmenot.sync.AuthException
import com.programulsky.forgetmenot.sync.ConflictEntity
import com.programulsky.forgetmenot.sync.FeedState
import com.programulsky.forgetmenot.sync.RemoteDevice
import com.programulsky.forgetmenot.sync.ServerException
import com.programulsky.forgetmenot.sync.SyncStatus
import com.programulsky.forgetmenot.sync.TelegramSettings
import com.programulsky.forgetmenot.sync.TelegramState
import com.programulsky.forgetmenot.domain.AiProviderChange
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.AiState
import com.programulsky.forgetmenot.domain.UpdateState
import com.programulsky.forgetmenot.domain.AiTestResult
import com.programulsky.forgetmenot.domain.Alert
import com.programulsky.forgetmenot.domain.Attachment
import com.programulsky.forgetmenot.domain.Category
import com.programulsky.forgetmenot.domain.ContentRules
import com.programulsky.forgetmenot.domain.Item
import com.programulsky.forgetmenot.domain.Money
import com.programulsky.forgetmenot.domain.Postpone
import com.programulsky.forgetmenot.domain.Priority
import com.programulsky.forgetmenot.domain.Repeat
import com.programulsky.forgetmenot.domain.ServerInfo
import com.programulsky.forgetmenot.domain.Status
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant

/** Какие файлы вложений есть на телефоне и какие ещё ждут загрузки на сервер. */
data class FilesState(val local: Set<String> = emptySet(), val pending: Set<String> = emptySet())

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

    // ------------------------------------------------------------- содержимое

    val categories: StateFlow<List<Category>> = c.repository.observeCategories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val files: StateFlow<FilesState> = c.repository.observeFiles()
        .map { rows ->
            FilesState(
                local = rows.map { it.id }.toSet(),
                pending = rows.filter { it.state == FileEntity.UPLOAD }.map { it.id }.toSet(),
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FilesState())

    /** Сервер не принимает файлы: "quota" или "disk". */
    val storageProblem: StateFlow<String?> = c.account.storageProblem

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
            onResult(loginProblem { c.sync.signIn(server, login, password, deviceName) })
        }
    }

    /**
     * Регистрация из приложения (0.5.1): новый пользователь и сразу вход.
     * Пароль сбросить можно только на сервере — писем нет.
     */
    fun signUp(server: String, login: String, password: String, deviceName: String, onResult: (LoginProblem?) -> Unit) {
        viewModelScope.launch {
            onResult(loginProblem { c.sync.signUp(server, login, password, deviceName) })
        }
    }

    private suspend fun loginProblem(block: suspend () -> Unit): LoginProblem? = try {
        block()
        null
    } catch (e: AuthException) {
        LoginProblem.WRONG_PASSWORD
    } catch (e: ServerException) {
        when (e.code) {
            429 -> LoginProblem.TOO_MANY_ATTEMPTS
            503 -> LoginProblem.BUSY
            409 -> LoginProblem.LOGIN_TAKEN
            403 -> LoginProblem.REGISTRATION_CLOSED
            422 -> LoginProblem.BAD_INPUT
            else -> LoginProblem.SERVER
        }
    } catch (e: Exception) {
        if (Api.isOffline(e)) LoginProblem.NO_CONNECTION else LoginProblem.SERVER
    }

    /** На стартовом экране выбрали «Пока без сервера» — дальше он не показывается. */
    val welcomeSkipped: StateFlow<Boolean> = c.account.welcomeSkipped

    fun skipWelcome() = c.account.skipWelcome()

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

    // ---------------------------------------------------------- лента календаря

    /** Лента календаря: [FeedResult.state] или почему не вышло. */
    suspend fun feedState(): FeedResult<FeedState> = feedCall { c.api.feedState(it) }

    /** Включить ленту или выдать новую ссылку взамен старой — ссылка видна только сейчас. */
    suspend fun feedCreate(): FeedResult<String> = feedCall { c.api.feedCreate(it) }

    suspend fun feedDelete(): FeedResult<Unit> = feedCall { c.api.feedDelete(it) }

    // ------------------------------------------------------------------ Telegram

    /** Telegram (этап 6): состояние и настройки или почему не вышло. */
    suspend fun telegramState(): FeedResult<TelegramState> = feedCall { c.api.telegramState(it) }

    /** Ссылка для привязки: её открывает Telegram, там — «Запустить». 409 — бот на сервере не настроен. */
    suspend fun telegramLink(): FeedResult<String> = feedCall { c.api.telegramLink(it) }

    suspend fun telegramUnlink(): FeedResult<Unit> = feedCall { c.api.telegramUnlink(it) }

    suspend fun telegramSettings(settings: TelegramSettings): FeedResult<TelegramState> =
        feedCall { c.api.telegramSettings(it, settings) }

    // ---------------------------------------------------------------- ИИ (этап 7)

    /** Настройки ИИ с сервера вместе с учётной записью, для которой они получены. */
    private val aiCache = MutableStateFlow<Pair<String, AiState>?>(null)
    private var aiFetchedAt = 0L

    private fun accountKey(account: AccountState): String = "${account.server}|${account.login}"

    /** Настройки ИИ этой учётной записи; null — нет сервера или ещё не знаем. */
    val ai: StateFlow<AiState?> = combine(aiCache, c.account.state) { cached, account ->
        if (account != null && cached != null && cached.first == accountKey(account)) cached.second else null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Освежить настройки ИИ — для редактора и карточки; не чаще раза в пять минут. */
    fun refreshAi() {
        val account = c.account.current ?: return
        val fresh = aiCache.value?.first == accountKey(account) && System.currentTimeMillis() - aiFetchedAt < AI_FRESH_MS
        if (!fresh) viewModelScope.launch { aiState() }
    }

    suspend fun aiState(): FeedResult<AiState> = aiCall { c.api.aiState(it) }

    /** Настроить модель. Ключ уходит на сервер и обратно не приходит. */
    suspend fun aiProvider(provider: String, change: AiProviderChange): FeedResult<AiState> =
        aiCall { c.api.aiProvider(it, provider, change) }

    suspend fun aiDefault(provider: String): FeedResult<AiState> = aiCall { c.api.aiDefault(it, provider) }

    /** «Проверить»: короткий вопрос без данных задач. */
    suspend fun aiTest(provider: String): FeedResult<AiTestResult> = feedCall { c.api.aiTest(it, provider) }

    private suspend fun aiCall(block: suspend (AccountState) -> AiState): FeedResult<AiState> {
        val account = c.account.current
        val result = feedCall(block)
        val state = result.value
        if (account != null && state != null) {
            aiCache.value = accountKey(account) to state
            aiFetchedAt = System.currentTimeMillis()
        }
        return result
    }

    /** «Спросить ещё раз»: сервер ответит заново. onDone(true) — запрос уйдёт при обмене. */
    fun aiAskAgain(id: String, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch { onDone(c.repository.aiAskAgain(id)) }
    }

    /** Ответ ИИ — в конец описания задачи; «Отменить» — put(item) с прежней версией. */
    fun aiInsertAnswer(item: Item, heading: String) {
        val answer = item.aiResult?.answer ?: return
        put(item.copy(body = AiRules.appendAnswer(item.body, heading, answer.text, Item.MAX_BODY), updatedAt = Instant.now()))
    }

    private suspend fun <T> feedCall(block: suspend (AccountState) -> T): FeedResult<T> {
        val account = c.account.current
        if (account == null || c.account.needsLogin) return FeedResult(problem = FeedProblem.NEEDS_SERVER)
        return try {
            FeedResult(value = block(account))
        } catch (e: AuthException) {
            FeedResult(problem = FeedProblem.NEEDS_SERVER)
        } catch (e: ServerException) {
            // 403 и 422 — сервер сам объясняет, что не так (ИИ не включён, адрес не подходит…).
            val detail = e.detail?.takeIf { (e.code == 403 || e.code == 422) && it.isNotBlank() && it.first() !in "[{" }
            FeedResult(problem = FeedProblem.FAILED, detail = detail)
        } catch (e: Exception) {
            FeedResult(problem = if (Api.isOffline(e)) FeedProblem.OFFLINE else FeedProblem.FAILED)
        }
    }

    // ------------------------------------------------ обновление по кнопке (0.9.0)

    /** Есть ли на сервере версия новее и что с её установкой. */
    val update: StateFlow<UpdateState> = c.updater.state

    fun checkUpdate() {
        c.appScope.launch { c.updater.check(manual = true) }
    }

    /** «Установить» — в фоне приложения: скачивание переживёт поворот экрана. */
    fun installUpdate() {
        c.appScope.launch { c.updater.install() }
    }

    /** Экран снова на виду: разрешение на установку могли дать в настройках Android. */
    fun updateResumed() = c.updater.refreshPermission()

    /** Экран Android «Установка неизвестных приложений» для forgetmenot. */
    fun updatePermissionIntent(): android.content.Intent = c.updater.permissionIntent()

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
        // Файлы и содержимое записей, которых больше нет (вычищенная корзина, сбой посреди удаления).
        c.appScope.launch { runCatching { c.repository.cleanup() } }
        // Обновление по кнопке (0.9.0): есть ли версия новее — не чаще раза в шесть часов.
        c.appScope.launch { runCatching { c.updater.checkIfDue() } }
    }

    fun create(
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
        onCreated: (Item) -> Unit = {},
    ) {
        viewModelScope.launch {
            val item = c.repository.create(
                title, body, deadlineAt, priority, reminders, categoryIds, tags, repeat, money, alert,
                aiPrompt = aiPrompt,
                aiProvider = aiProvider,
                server = server,
                aiMode = aiMode,
            )
            onCreated(item)
        }
    }

    // ---------------------------------------------------------------- чек-лист

    fun checkAdd(id: String, text: String) {
        c.appScope.launch { c.repository.checkAdd(id, text) }
    }

    fun checkToggle(id: String, entryId: String, done: Boolean) {
        c.appScope.launch { c.repository.checkSet(id, entryId, done = done) }
    }

    fun checkEdit(id: String, entryId: String, text: String) {
        c.appScope.launch { c.repository.checkSet(id, entryId, text = text) }
    }

    fun checkRemove(id: String, entryId: String) {
        c.appScope.launch { c.repository.checkRemove(id, entryId) }
    }

    fun checkMove(id: String, entryId: String, index: Int) {
        c.appScope.launch { c.repository.checkMove(id, entryId, index) }
    }

    // ---------------------------------------------------------------- категории

    /** Новая категория. onResult получает её или причину неудачи. */
    fun createCategory(name: String, onResult: (Category?, CategoryProblem?) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            try {
                val created = c.repository.createCategory(name, ContentRules.nextColor(c.repository.categories()))
                onResult(created, null)
            } catch (e: CategoryException) {
                onResult(null, e.problem)
            }
        }
    }

    fun updateCategory(category: Category, onProblem: (CategoryProblem) -> Unit = {}) {
        viewModelScope.launch {
            try {
                c.repository.updateCategory(category)
            } catch (e: CategoryException) {
                onProblem(e.problem)
            }
        }
    }

    fun deleteCategory(id: String) {
        c.appScope.launch { c.repository.deleteCategory(id) }
    }

    /** Переставить категорию на место [index]. */
    fun moveCategory(id: String, index: Int) {
        c.appScope.launch {
            val ids = c.repository.categories().map { it.id }.toMutableList()
            if (!ids.remove(id)) return@launch
            ids.add(index.coerceIn(0, ids.size), id)
            c.repository.reorderCategories(ids)
        }
    }

    // ----------------------------------------------------------------- вложения

    /** Прикрепить файлы. onResult: сколько прикреплено и первая причина, почему что-то не прикрепилось. */
    fun attach(id: String, uris: List<Uri>, onResult: (Int, AttachProblem?) -> Unit) {
        viewModelScope.launch {
            var added = 0
            var problem: AttachProblem? = null
            for (uri in uris) {
                try {
                    c.repository.attach(id, uri)
                    added++
                } catch (e: AttachException) {
                    if (problem == null) problem = e.problem
                    if (e.problem == AttachProblem.TOO_MANY || e.problem == AttachProblem.NO_ITEM) break
                }
            }
            onResult(added, problem)
        }
    }

    fun detach(id: String, attachmentId: String) {
        c.appScope.launch { c.repository.detach(id, attachmentId) }
    }

    /** Копия файла под настоящим именем — открыть в другом приложении. Бросает FetchException. */
    suspend fun openableCopy(itemId: String, attachment: Attachment): File {
        val file = c.sync.fetchAttachment(itemId, attachment.id)
        return withContext(Dispatchers.IO) { c.files.shareable(attachment.id, attachment.name) } ?: file
    }

    /** Сохранить файл вложения туда, куда выбрал человек. Бросает FetchException и IOException. */
    suspend fun saveAttachment(itemId: String, attachment: Attachment, target: Uri) {
        val file = c.sync.fetchAttachment(itemId, attachment.id)
        withContext(Dispatchers.IO) {
            val out = c.appContext.contentResolver.openOutputStream(target) ?: throw IOException("нет доступа")
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
        }
    }

    /** Записать задачу целиком: правка и «Отменить». */
    fun put(item: Item) {
        c.appScope.launch { c.repository.put(item) }
    }

    /** «Готово» в работе: «Отменить» дожидается его, чтобы убрать и записанную трату. */
    private val completing = java.util.concurrent.ConcurrentHashMap<String, Deferred<ItemsRepository.Completed?>>()

    fun markDone(id: String) {
        completing[id] = c.appScope.async { c.repository.complete(id) }
    }

    /** «Отменить» после «Готово» («Оплачено»): запись — как была, трата платежа — удалена. */
    fun undoDone(before: Item) {
        c.appScope.launch {
            val done = completing.remove(before.id)?.await()
            c.repository.undoComplete(before, done?.expense?.id)
        }
    }

    /** Записать трату (этап 6). */
    fun recordExpense(title: String, money: Money, spentAt: Instant, onDone: (Item?) -> Unit = {}) {
        viewModelScope.launch { onDone(c.repository.recordExpense(title, money, spentAt)) }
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

    /** Закрепить наверху списков или открепить (0.10.0) — на всех устройствах. */
    fun setPinned(id: String, pinned: Boolean) {
        c.appScope.launch { c.repository.setPinned(id, pinned) }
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

enum class LoginProblem {
    WRONG_PASSWORD,
    TOO_MANY_ATTEMPTS,
    BUSY,
    NO_CONNECTION,
    SERVER,

    /** Регистрация: логин уже занят. */
    LOGIN_TAKEN,

    /** Регистрация на сервере выключена. */
    REGISTRATION_CLOSED,

    /** Сервер не принял логин или пароль по своим правилам. */
    BAD_INPUT,
}

enum class FeedProblem { NEEDS_SERVER, OFFLINE, FAILED }

/**
 * Итог обращения к серверу (лента календаря, Telegram, ИИ): значение или причина
 * неудачи. [detail] — объяснение сервера, если он его дал (ИИ не включён, адрес не подходит).
 */
data class FeedResult<T>(val value: T? = null, val problem: FeedProblem? = null, val detail: String? = null)

/** Настройки ИИ считаются свежими пять минут. */
private const val AI_FRESH_MS = 5 * 60_000L
