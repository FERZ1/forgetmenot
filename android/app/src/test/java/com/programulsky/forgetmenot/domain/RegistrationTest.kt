package com.programulsky.forgetmenot.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Те же случаи, что у сервера (server/tests/integration/test_register.py) и компьютера. */
class RegistrationTest {
    @Test
    fun loginRulesMatchServer() {
        for (good in listOf("abc", "ColdPipa", "a.b-c_d", "1user", "a".repeat(32))) {
            assertTrue(good, Registration.validLogin(good))
        }
        for (bad in listOf("ab", "имя-по-русски", "с пробелом", ".точка", "a".repeat(33), "a/b", "-dash", "")) {
            assertFalse(bad, Registration.validLogin(bad))
        }
    }

    @Test
    fun passwordLengthIsCountedInCharacters() {
        assertTrue(Registration.longEnough("двенадцать12"))
        assertFalse(Registration.longEnough("одиннадцать"))
        // Шесть эмодзи — шесть символов для сервера, хотя в UTF-16 их двенадцать.
        assertFalse(Registration.longEnough("😀".repeat(6)))
        assertTrue(Registration.longEnough("😀".repeat(12)))
    }
}
