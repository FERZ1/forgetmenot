package com.programulsky.forgetmenot.domain

import java.net.URI
import java.net.URISyntaxException
import java.time.Instant

/**
 * Выпуск в канале обновлений (0.9.0): что лежит на своём сервере для телефона.
 * Его выкладывает GitHub Actions после сборки, телефон ставит его по «Установить».
 */
data class Release(
    val version: String,
    /** Номер сборки — тот же, что versionCode APK: растёт с каждым коммитом. */
    val build: Long,
    val notes: String,
    val size: Long,
    val sha256: String,
    val url: String,
)

enum class UpdateStage { IDLE, CHECKING, LATEST, AVAILABLE, DOWNLOADING, INSTALLING, ERROR }

/** Почему не вышло. */
enum class UpdateProblem {
    SIGNED_OUT,
    NEEDS_LOGIN,
    OFFLINE,

    /** Сервер до 0.9.0: адреса обновлений у него нет. */
    SERVER_OLD,
    SERVER,

    /** Сервер предложил скачать файл с другого адреса — туда ушёл бы токен. */
    FOREIGN,
    DOWNLOAD,

    /** Скачанный файл не совпал с описанием (размер или sha256). */
    CHECKSUM,

    /** Скачанный файл — не forgetmenot или не новее установленного. */
    PACKAGE,
    SPACE,

    /** Установку отменили в окне Android. */
    DECLINED,
    INSTALL,
    UNKNOWN,
}

data class UpdateState(
    val stage: UpdateStage = UpdateStage.IDLE,
    val release: Release? = null,
    val received: Long = 0,
    val total: Long = 0,
    val problem: UpdateProblem? = null,
    /** Ошибка случилась при установке, а не при проверке. */
    val failedInstall: Boolean = false,
    /** Android ещё не разрешил приложению ставить обновления — нужно разрешение в настройках. */
    val needsPermission: Boolean = false,
    val checkedAt: Instant? = null,
)

/** Правила обновления по кнопке — без Android, чтобы их можно было проверить. */
object UpdateRules {
    /** Проверка сама по себе — не чаще раза в шесть часов. */
    const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L

    /** Новее ли выпуск. По номеру сборки: его же сравнивает Android, и он не повторяется. */
    fun isNewer(release: Release, installedBuild: Long): Boolean = release.build > installedBuild

    /**
     * Скачивать можно только с того сервера, на который вошли, и только по HTTPS:
     * туда уходит токен устройства.
     */
    fun sameServer(url: String, server: String): Boolean {
        val a = uri(url) ?: return false
        val b = uri(server) ?: return false
        return a.scheme.equals("https", ignoreCase = true) &&
            b.scheme.equals("https", ignoreCase = true) &&
            a.host != null && a.host.equals(b.host, ignoreCase = true) &&
            port(a) == port(b)
    }

    private fun uri(text: String): URI? = try {
        URI(text)
    } catch (e: URISyntaxException) {
        null
    }

    private fun port(uri: URI): Int = if (uri.port == -1) 443 else uri.port

    /** Плашка над списками — пока обновление можно поставить или оно ставится. */
    fun bannerVisible(state: UpdateState): Boolean = when (state.stage) {
        UpdateStage.AVAILABLE, UpdateStage.DOWNLOADING, UpdateStage.INSTALLING -> true
        UpdateStage.ERROR -> state.failedInstall
        else -> false
    }

    /** Сколько скачано, в процентах; размер неизвестен — null. */
    fun percent(state: UpdateState): Int? =
        if (state.total > 0) ((state.received * 100) / state.total).toInt().coerceIn(0, 100) else null

    /** Скачанный файл совпал с описанием: размер (если сервер его назвал) и sha256. */
    fun matches(release: Release, size: Long, sha256: String): Boolean =
        (release.size <= 0 || release.size == size) && release.sha256.equals(sha256, ignoreCase = true)

    /** Пора ли проверить самому: вошли на сервер и с прошлой проверки прошло шесть часов. */
    fun checkDue(lastCheckMs: Long, nowMs: Long): Boolean = nowMs - lastCheckMs >= CHECK_EVERY_MS || nowMs < lastCheckMs
}
