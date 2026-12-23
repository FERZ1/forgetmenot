package com.programulsky.forgetmenot.sync

import com.programulsky.forgetmenot.data.AccountState
import com.programulsky.forgetmenot.domain.AiProviderChange
import com.programulsky.forgetmenot.domain.AiRules
import com.programulsky.forgetmenot.domain.AiState
import com.programulsky.forgetmenot.domain.AiTestResult
import com.programulsky.forgetmenot.domain.Release
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant

/** Токен отозван или истёк — нужно войти заново. */
class AuthException : Exception("нужен вход")

/** Сервер ответил ошибкой. [detail] — его объяснение, если оно есть. */
class ServerException(val code: Int, val detail: String?) : Exception("HTTP $code: ${detail.orEmpty()}")

data class LoginResult(val token: String, val deviceId: String)

/**
 * Обращения к серверу. Обычный HttpURLConnection без сторонних библиотек:
 * запросов немного, они простые, а каждая зависимость — это обновления на годы.
 * Только HTTPS: открытые соединения Android запрещает и сам.
 */
class Api {
    suspend fun login(server: String, login: String, password: String, deviceName: String): LoginResult {
        val body = JSONObject()
            .put("login", login)
            .put("password", password)
            .put("device_name", deviceName)
            .put("platform", "android")
        val reply = call("POST", "$server/api/v1/auth/login", token = null, body = body) as JSONObject
        return LoginResult(token = reply.getString("token"), deviceId = reply.getString("device_id"))
    }

    /** Регистрация из приложения (0.5.1): новый пользователь и сразу вход — ответ как у входа. */
    suspend fun register(server: String, login: String, password: String, deviceName: String): LoginResult {
        val body = JSONObject()
            .put("login", login)
            .put("password", password)
            .put("device_name", deviceName)
            .put("platform", "android")
        val reply = call("POST", "$server/api/v1/auth/register", token = null, body = body) as JSONObject
        return LoginResult(token = reply.getString("token"), deviceId = reply.getString("device_id"))
    }

    suspend fun logout(account: AccountState) {
        call("POST", "${account.server}/api/v1/auth/logout", account.token, body = null)
    }

    suspend fun sync(account: AccountState, request: JSONObject): SyncReply =
        Protocol.parseReply(call("POST", "${account.server}/api/v1/sync", account.token, request) as JSONObject)

    suspend fun ackState(account: AccountState, itemId: String, fireAt: Instant): AckState {
        val url = "${account.server}/api/v1/acks?item_id=${enc(itemId)}&fire_at=${enc(Protocol.iso(fireAt))}"
        return Protocol.parseAckState(call("GET", url, account.token, body = null) as JSONObject)
    }

    suspend fun postAcks(account: AccountState, acks: JSONArray) {
        call("POST", "${account.server}/api/v1/acks", account.token, JSONObject().put("acks", acks))
    }

    suspend fun devices(account: AccountState): List<RemoteDevice> =
        Protocol.parseDevices(call("GET", "${account.server}/api/v1/devices", account.token, body = null) as JSONArray)

    suspend fun revokeDevice(account: AccountState, deviceId: String) {
        call("DELETE", "${account.server}/api/v1/devices/${enc(deviceId)}", account.token, body = null)
    }

    /** Лента календаря (этап 5): включена ли и когда её забирали. */
    suspend fun feedState(account: AccountState): FeedState =
        Protocol.parseFeedState(call("GET", "${account.server}/api/v1/calendar-feed", account.token, body = null) as JSONObject)

    /**
     * Включить ленту или заменить ссылку. Ссылка видна только в этом ответе:
     * сервер хранит хеш токена и показать её второй раз не сможет.
     */
    suspend fun feedCreate(account: AccountState): String {
        val reply = call("POST", "${account.server}/api/v1/calendar-feed", account.token, body = null) as? JSONObject
        val path = reply?.optString("path").orEmpty()
        if (!path.startsWith("/ics/")) throw ServerException(200, "ответ без ссылки")
        return account.server + path
    }

    suspend fun feedDelete(account: AccountState) {
        call("DELETE", "${account.server}/api/v1/calendar-feed", account.token, body = null)
    }

    /** Telegram (этап 6): состояние и настройки. */
    suspend fun telegramState(account: AccountState): TelegramState =
        Protocol.parseTelegramState(call("GET", "${account.server}/api/v1/telegram", account.token, body = null) as JSONObject)

    /** Одноразовая ссылка t.me/<бот>?start=<код> — живёт 15 минут. */
    suspend fun telegramLink(account: AccountState): String {
        val reply = call("POST", "${account.server}/api/v1/telegram/link", account.token, body = null) as? JSONObject
        val url = reply?.optString("url").orEmpty()
        if (!url.startsWith("https://t.me/")) throw ServerException(200, "ответ без ссылки")
        return url
    }

    suspend fun telegramUnlink(account: AccountState) {
        call("DELETE", "${account.server}/api/v1/telegram/link", account.token, body = null)
    }

    suspend fun telegramSettings(account: AccountState, settings: TelegramSettings): TelegramState =
        Protocol.parseTelegramState(
            call("PUT", "${account.server}/api/v1/telegram/settings", account.token, Protocol.telegramSettingsJson(settings)) as JSONObject,
        )

    // ------------------------------------------------------------- ИИ (этап 7)

    /** Настройки ИИ: включён ли он этой учётной записи, модели, модель по умолчанию. */
    suspend fun aiState(account: AccountState): AiState =
        Protocol.parseAiState(call("GET", "${account.server}/api/v1/ai", account.token, body = null) as JSONObject)

    /** Настроить модель. Ключ уходит на сервер один раз и обратно не приходит. */
    suspend fun aiProvider(account: AccountState, provider: String, change: AiProviderChange): AiState {
        val url = "${account.server}/api/v1/ai/providers/${known(provider)}"
        return Protocol.parseAiState(call("PUT", url, account.token, Protocol.aiProviderJson(change)) as JSONObject)
    }

    suspend fun aiDefault(account: AccountState, provider: String): AiState {
        val body = JSONObject().put("default_provider", known(provider))
        return Protocol.parseAiState(call("PUT", "${account.server}/api/v1/ai/settings", account.token, body) as JSONObject)
    }

    /** «Проверить»: короткий вопрос без данных задач. Модель может думать долго — ждём дольше обычного. */
    suspend fun aiTest(account: AccountState, provider: String): AiTestResult {
        val url = "${account.server}/api/v1/ai/providers/${known(provider)}/test"
        return Protocol.parseAiTest(call("POST", url, account.token, body = null, readTimeout = AI_TEST_TIMEOUT_MS) as JSONObject)
    }

    /** В адрес идут только известные модели. */
    private fun known(provider: String): String {
        require(AiRules.isProvider(provider)) { "неизвестная модель ИИ: $provider" }
        return provider
    }

    /**
     * Загрузить файл вложения. Описание вложения должно быть уже на сервере
     * (запись синхронизирована), иначе — 404. Файл идёт потоком, не целиком в памяти.
     */
    suspend fun uploadAttachment(account: AccountState, attachmentId: String, file: File) {
        withContext(Dispatchers.IO) {
            val connection = URL("${account.server}/api/v1/attachments/${enc(attachmentId)}").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "PUT"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = TRANSFER_TIMEOUT_MS
                connection.useCaches = false
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer ${account.token}")
                connection.setRequestProperty("Content-Type", "application/octet-stream")
                connection.setFixedLengthStreamingMode(file.length())
                connection.outputStream.use { out -> file.inputStream().use { it.copyTo(out, 64 * 1024) } }
                ensureOk(connection)
            } finally {
                connection.disconnect()
            }
        }
    }

    /** Скачать файл вложения; [read] получает поток с содержимым. Пока файл не загружен — 409. */
    suspend fun <T> downloadAttachment(account: AccountState, attachmentId: String, read: (InputStream) -> T): T =
        withContext(Dispatchers.IO) {
            val connection = URL("${account.server}/api/v1/attachments/${enc(attachmentId)}").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = TRANSFER_TIMEOUT_MS
                connection.useCaches = false
                connection.setRequestProperty("Authorization", "Bearer ${account.token}")
                ensureOk(connection)
                connection.inputStream.use(read)
            } finally {
                connection.disconnect()
            }
        }

    /** Последний выпуск приложения на своём сервере (0.9.0); выпусков нет — null. */
    suspend fun latestRelease(account: AccountState): Release? {
        val reply = call("GET", "${account.server}/api/v1/updates/android", account.token, body = null) ?: return null
        return (reply as? JSONObject)?.let(Protocol::parseRelease) ?: throw ServerException(502, null)
    }

    /**
     * Скачать выпуск в [target] потоком, попутно считая sha256. [onProgress] —
     * сколько скачано и сколько всего (0 — сервер не сказал). Перенаправления не
     * выполняются: токен уходит только туда, куда его отправили. Возвращает размер и sha256.
     */
    suspend fun downloadRelease(
        account: AccountState,
        url: String,
        target: File,
        onProgress: (Long, Long) -> Unit,
    ): Pair<Long, String> = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = TRANSFER_TIMEOUT_MS
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer ${account.token}")
            ensureOk(connection)
            val total = connection.contentLengthLong.coerceAtLeast(0L)
            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        received += n
                        onProgress(received, total)
                    }
                }
            }
            received to digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            connection.disconnect()
        }
    }

    /** Ответ не 2xx — исключение с объяснением сервера. */
    private fun ensureOk(connection: HttpURLConnection) {
        val code = connection.responseCode
        if (code == HttpURLConnection.HTTP_UNAUTHORIZED) throw AuthException()
        if (code !in 200..299) {
            val text = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            throw ServerException(code, detailOf(text))
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private suspend fun call(
        method: String,
        url: String,
        token: String?,
        body: JSONObject?,
        readTimeout: Int = READ_TIMEOUT_MS,
    ): Any? =
        withContext(Dispatchers.IO) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = readTimeout
                connection.useCaches = false
                connection.setRequestProperty("Accept", "application/json")
                if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                when {
                    code == HttpURLConnection.HTTP_UNAUTHORIZED -> throw AuthException()
                    code !in 200..299 -> throw ServerException(code, detailOf(text))
                    text.isBlank() -> null
                    else -> JSONTokener(text).nextValue()
                }
            } finally {
                connection.disconnect()
            }
        }

    private fun detailOf(text: String): String? = try {
        when (val detail = JSONObject(text).opt("detail")) {
            is String -> detail
            null -> null
            else -> detail.toString()
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000

        /** Файл до 25 МБ на медленной связи идёт долго — для передачи файлов ожидание длиннее. */
        private const val TRANSFER_TIMEOUT_MS = 5 * 60_000

        /** «Проверить» модель ИИ: сервер ждёт её до 90 секунд. */
        private const val AI_TEST_TIMEOUT_MS = 120_000

        /**
         * Адрес сервера в каноническом виде: только https, с именем сервера, без
         * слеша в конце, без логина в адресе и без «?…». null — адрес не годится.
         */
        fun normalizeServer(input: String): String? {
            val text = input.trim()
            if (text.isEmpty()) return null
            val withScheme = if (text.contains("://")) text else "https://$text"
            val uri = try {
                URI(withScheme)
            } catch (e: URISyntaxException) {
                return null
            }
            val host = uri.host
            if (!"https".equals(uri.scheme, ignoreCase = true) || host.isNullOrBlank()) return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            val port = if (uri.port == -1) "" else ":${uri.port}"
            val path = uri.rawPath.orEmpty().trimEnd('/')
            return "https://${host.lowercase()}$port$path"
        }

        /** Сеть пропала или сервер недоступен — это не ошибка, а обычный режим офлайн. */
        fun isOffline(error: Throwable): Boolean = error is IOException
    }
}
