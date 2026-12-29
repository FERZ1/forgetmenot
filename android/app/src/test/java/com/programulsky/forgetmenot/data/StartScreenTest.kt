package com.programulsky.forgetmenot.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Экран при запуске (0.10.2). Те же случаи — у компьютера (windows/src/lib/domain.test.ts). */
class StartScreenTest {
    @Test
    fun chosenScreenButHiddenServersMeanToday() {
        assertEquals(StartScreen.PAYMENTS, StartScreen.PAYMENTS.effective(serversShown = false))
        assertEquals(StartScreen.CALENDAR, StartScreen.CALENDAR.effective(serversShown = false))
        assertEquals(StartScreen.NOTES, StartScreen.NOTES.effective(serversShown = true))
        assertEquals(StartScreen.SERVERS, StartScreen.SERVERS.effective(serversShown = true))
        assertEquals(StartScreen.TODAY, StartScreen.SERVERS.effective(serversShown = false))
    }

    @Test
    fun todayByDefault() {
        // Незнакомое сохранённое значение AppSettings читает как значение по умолчанию.
        assertEquals(StartScreen.TODAY, SettingsState().startScreen)
    }
}
