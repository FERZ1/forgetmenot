package com.programulsky.forgetmenot.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Набор полей записи этой версии приложения: 5 — повтор и история (этап 5),
 * 6 — сумма и способ напоминания, 7 — запрос к ИИ и ответ на него,
 * 8 — сведения о сервере, 9 — режим запроса к ИИ (глубокий анализ), 10 — закрепление.
 */
const val CONTENT_VERSION = 10

/** Вход на сервер с этого устройства. */
data class AccountState(
    val server: String,
    val login: String,
    val deviceName: String,
    val deviceId: String,
    val token: String,
) {
    companion object {
        const val DEFAULT_SERVER = "https://forgetmenot.programulsky.com"
    }
}

/**
 * Вход и состояние синхронизации.
 *
 * Хранится в обычном (зашифрованном системой) хранилище приложения, а не в
 * доступном до разблокировки: токен устройства не должен быть читаем, пока
 * телефон не разблокирован, а синхронизации до разблокировки и не нужно.
 */
class Account(context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(read())
    val state: StateFlow<AccountState?> = _state.asStateFlow()

    private val _storageProblem = MutableStateFlow(prefs.getString(KEY_STORAGE_PROBLEM, null))

    /** Сервер не принимает файлы: "quota" — кончилось место пользователя, "disk" — диск сервера. */
    val storageProblem: StateFlow<String?> = _storageProblem.asStateFlow()

    private val _welcomeSkipped = MutableStateFlow(prefs.getBoolean(KEY_WELCOME_SKIPPED, false))

    /**
     * На стартовом экране выбрали «Пока без сервера» (0.5.1): дальше он не
     * показывается. Стартовый экран виден, пока телефон не вошёл и этого не выбрали.
     */
    val welcomeSkipped: StateFlow<Boolean> = _welcomeSkipped.asStateFlow()

    fun skipWelcome() {
        prefs.edit().putBoolean(KEY_WELCOME_SKIPPED, true).apply()
        _welcomeSkipped.value = true
    }

    val current: AccountState? get() = _state.value

    private fun read(): AccountState? {
        val token = prefs.getString(KEY_TOKEN, null) ?: return null
        return AccountState(
            server = prefs.getString(KEY_SERVER, null) ?: AccountState.DEFAULT_SERVER,
            login = prefs.getString(KEY_LOGIN, null).orEmpty(),
            deviceName = prefs.getString(KEY_DEVICE_NAME, null).orEmpty(),
            deviceId = prefs.getString(KEY_DEVICE_ID, null).orEmpty(),
            token = token,
        )
    }

    @Synchronized
    fun signIn(state: AccountState) {
        prefs.edit()
            .putString(KEY_SERVER, state.server)
            .putString(KEY_LOGIN, state.login)
            .putString(KEY_DEVICE_NAME, state.deviceName)
            .putString(KEY_DEVICE_ID, state.deviceId)
            .putString(KEY_TOKEN, state.token)
            .remove(KEY_NEEDS_LOGIN)
            .apply()
        _state.value = state
    }

    /**
     * Выход: токен забывается, задачи на телефоне остаются. Стартовый экран после
     * выхода не возвращается — войти снова можно в «Учётной записи».
     */
    @Synchronized
    fun signOut() {
        prefs.edit()
            .remove(KEY_TOKEN)
            .remove(KEY_DEVICE_ID)
            .remove(KEY_NEEDS_LOGIN)
            .putBoolean(KEY_WELCOME_SKIPPED, true)
            .apply()
        _welcomeSkipped.value = true
        _state.value = null
    }

    /** Последний адрес сервера и логин — подставить в форму входа. */
    val lastServer: String get() = prefs.getString(KEY_SERVER, null) ?: AccountState.DEFAULT_SERVER
    val lastLogin: String get() = prefs.getString(KEY_LOGIN, null).orEmpty()

    /**
     * С какой учётной записью («сервер|логин») сверены ревизии, курсор и базы.
     * Вход под другой записью начинает синхронизацию с чистого листа.
     */
    var boundTo: String?
        get() = prefs.getString(KEY_BOUND_TO, null)
        set(value) = prefs.edit().putString(KEY_BOUND_TO, value).apply()

    /** Сервер больше не принимает ключ этого устройства: вход истёк или устройство отключили. */
    var needsLogin: Boolean
        get() = prefs.getBoolean(KEY_NEEDS_LOGIN, false)
        set(value) = prefs.edit().putBoolean(KEY_NEEDS_LOGIN, value).apply()

    var cursor: String?
        get() = prefs.getString(KEY_CURSOR, null)
        set(value) = prefs.edit().putString(KEY_CURSOR, value).apply()

    var instanceId: String?
        get() = prefs.getString(KEY_INSTANCE, null)
        set(value) = prefs.edit().putString(KEY_INSTANCE, value).apply()

    /** Тихие часы поменяли здесь и ещё не отправили на сервер. */
    var settingsDirty: Boolean
        get() = prefs.getBoolean(KEY_SETTINGS_DIRTY, false)
        set(value) = prefs.edit().putBoolean(KEY_SETTINGS_DIRTY, value).apply()

    var lastSyncAt: Long
        get() = prefs.getLong(KEY_LAST_SYNC, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_SYNC, value).apply()

    /** Версия списка категорий, которую телефон уже видел (сервер присылает список, только если она другая). */
    var categoriesTag: String?
        get() = prefs.getString(KEY_CATEGORIES_TAG, null)
        set(value) = prefs.edit().putString(KEY_CATEGORIES_TAG, value).apply()

    /**
     * Переход на этап 4 (один раз после обновления приложения): содержимое записей
     * (категории, теги, чек-лист, вложения) восстановлено из баз — версий сервера,
     * которые прежняя версия приложения видела, но не хранила.
     */
    var contentFromBases: Boolean
        get() = prefs.getBoolean(KEY_CONTENT_FROM_BASES, false)
        set(value) = prefs.edit().putBoolean(KEY_CONTENT_FROM_BASES, value).apply()

    /** Идёт полная перекачка записей с сервера ради их содержимого — продолжается и после обрыва связи. */
    var contentRefresh: Boolean
        get() = prefs.getBoolean(KEY_CONTENT_REFRESH, false)
        set(value) = prefs.edit().putBoolean(KEY_CONTENT_REFRESH, value).apply()

    /** Перекачка закончена: содержимое всех записей на телефоне. */
    var contentReady: Boolean
        get() = prefs.getBoolean(KEY_CONTENT_READY, false)
        set(value) = prefs.edit().putBoolean(KEY_CONTENT_READY, value).apply()

    /**
     * Какой набор полей содержимого уже перекачан (см. CONTENT_VERSION). Вырос —
     * переход повторяется: прежняя версия приложения новых полей не хранила.
     */
    var contentVersion: Int
        get() = prefs.getInt(KEY_CONTENT_VERSION, 0)
        set(value) = prefs.edit().putInt(KEY_CONTENT_VERSION, value).apply()

    fun setStorageProblem(value: String?) {
        if (_storageProblem.value == value) return
        prefs.edit().putString(KEY_STORAGE_PROBLEM, value).apply()
        _storageProblem.value = value
    }

    private companion object {
        const val KEY_SERVER = "server"
        const val KEY_LOGIN = "login"
        const val KEY_DEVICE_NAME = "device_name"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_TOKEN = "token"
        const val KEY_CURSOR = "cursor"
        const val KEY_INSTANCE = "instance_id"
        const val KEY_SETTINGS_DIRTY = "settings_dirty"
        const val KEY_LAST_SYNC = "last_sync_at"
        const val KEY_BOUND_TO = "bound_to"
        const val KEY_NEEDS_LOGIN = "needs_login"
        const val KEY_CATEGORIES_TAG = "categories_tag"
        const val KEY_STORAGE_PROBLEM = "storage_problem"
        const val KEY_CONTENT_FROM_BASES = "content_from_bases"
        const val KEY_CONTENT_REFRESH = "content_refresh"
        const val KEY_CONTENT_READY = "content_ready"
        const val KEY_CONTENT_VERSION = "content_version"
        const val KEY_WELCOME_SKIPPED = "welcome_skipped"
    }
}
