package com.programulsky.forgetmenot.sync

import com.programulsky.forgetmenot.data.AccountState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.URLEncoder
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

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private suspend fun call(method: String, url: String, token: String?, body: JSONObject?): Any? =
        withContext(Dispatchers.IO) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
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
