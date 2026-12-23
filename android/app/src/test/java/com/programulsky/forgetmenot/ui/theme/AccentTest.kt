package com.programulsky.forgetmenot.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Свой акцентный цвет (0.10.0): общие с компьютером примеры из tools/themes (Palettes.kt). */
class AccentTest {
    @Test
    fun matchesTheSharedVectors() {
        assertTrue(ACCENT_VECTORS.size > 100)
        for (v in ACCENT_VECTORS) {
            val what = "${v.theme} ${Accent.hex(v.accent)}"
            val readable = Accent.readable(v.accent, v.paper, v.dark)
            assertEquals(what, Accent.hex(v.readable), Accent.hex(readable))
            assertEquals(what, Accent.hex(v.soft), Accent.hex(Accent.soft(readable, v.surface)))
            assertEquals(what, Accent.hex(v.on), Accent.hex(Accent.on(readable)))
        }
    }

    @Test
    fun adjustedAccentIsVisibleOnEveryTheme() {
        for (v in ACCENT_VECTORS) {
            assertTrue("${v.theme} ${Accent.hex(v.accent)}", Accent.contrast(v.readable, v.paper) >= AccentRules.MIN_CONTRAST)
        }
    }

    @Test
    fun parsesWhatPeopleType() {
        assertEquals(0xAABBCC, Accent.parse(" #abc "))
        assertEquals(0x17654F, Accent.parse("17654f"))
        assertNull(Accent.parse("#12345"))
        assertNull(Accent.parse("синий"))
        assertEquals("#17654F", Accent.hex(0x17654F))
    }
}
