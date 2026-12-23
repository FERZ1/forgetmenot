package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Обновление по кнопке (0.9.0). Те же случаи — у компьютера (windows/src/lib/update.test.ts). */
class UpdatesTest {
    private val release = Release(
        version = "0.9.1",
        build = 512,
        notes = "0.9.1: правки",
        size = 1000,
        sha256 = "ab".repeat(32),
        url = "https://forgetmenot.example.com/api/v1/updates/android/512",
    )

    @Test
    fun newerIsByBuildNumber() {
        assertTrue(UpdateRules.isNewer(release, 511))
        assertFalse(UpdateRules.isNewer(release, 512))
        assertFalse(UpdateRules.isNewer(release, 600))
    }

    @Test
    fun downloadOnlyFromOwnServerOverHttps() {
        val server = "https://forgetmenot.example.com"
        assertTrue(UpdateRules.sameServer(release.url, server))
        assertTrue(UpdateRules.sameServer("https://FORGETMENOT.example.com:443/api/v1/updates/android/512", server))
        assertFalse(UpdateRules.sameServer("https://evil.example.net/api/v1/updates/android/512", server))
        assertFalse(UpdateRules.sameServer("http://forgetmenot.example.com/api/v1/updates/android/512", server))
        assertFalse(UpdateRules.sameServer("https://forgetmenot.example.com:8443/x", server))
        assertFalse(UpdateRules.sameServer("не адрес", server))
    }

    @Test
    fun bannerOnlyWhileTheUpdateCanBeInstalled() {
        assertFalse(UpdateRules.bannerVisible(UpdateState()))
        assertFalse(UpdateRules.bannerVisible(UpdateState(stage = UpdateStage.LATEST)))
        assertTrue(UpdateRules.bannerVisible(UpdateState(stage = UpdateStage.AVAILABLE, release = release)))
        assertTrue(UpdateRules.bannerVisible(UpdateState(stage = UpdateStage.DOWNLOADING, release = release)))
        assertTrue(UpdateRules.bannerVisible(UpdateState(stage = UpdateStage.INSTALLING, release = release)))
        // Не удалось проверить — это для настроек, а не повод для плашки.
        assertFalse(UpdateRules.bannerVisible(UpdateState(stage = UpdateStage.ERROR, problem = UpdateProblem.OFFLINE)))
        val failed = UpdateState(stage = UpdateStage.ERROR, release = release, problem = UpdateProblem.DECLINED, failedInstall = true)
        assertTrue(UpdateRules.bannerVisible(failed))
    }

    @Test
    fun downloadedPercentAndChecksum() {
        assertEquals(45, UpdateRules.percent(UpdateState(received = 450, total = 1000)))
        assertEquals(100, UpdateRules.percent(UpdateState(received = 1000, total = 1000)))
        assertNull(UpdateRules.percent(UpdateState(received = 450)))
        assertTrue(UpdateRules.matches(release, 1000, "AB".repeat(32)))
        assertFalse(UpdateRules.matches(release, 999, "ab".repeat(32)))
        assertFalse(UpdateRules.matches(release, 1000, "cd".repeat(32)))
        // Сервер не назвал размер — сверяется только sha256.
        assertTrue(UpdateRules.matches(release.copy(size = 0), 1234, "ab".repeat(32)))
    }

    @Test
    fun checkByItselfAtMostEverySixHours() {
        val hour = 60 * 60 * 1000L
        assertTrue(UpdateRules.checkDue(0, 10 * hour))
        assertFalse(UpdateRules.checkDue(10 * hour, 15 * hour))
        assertTrue(UpdateRules.checkDue(10 * hour, 16 * hour))
        // Часы перевели назад — проверить, а не ждать.
        assertTrue(UpdateRules.checkDue(10 * hour, 5 * hour))
    }
}
