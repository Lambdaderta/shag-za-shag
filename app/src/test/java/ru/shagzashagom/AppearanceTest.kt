package ru.shagzashagom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceTest {
    @Test fun defaultsToSystemAndRestoresSavedModes() {
        assertEquals(Appearance.SYSTEM, Appearance.fromSetting(null))
        assertEquals(Appearance.SYSTEM, Appearance.fromSetting("unknown"))
        for (mode in Appearance.entries) assertEquals(mode, Appearance.fromSetting(mode.name))
        assertTrue(Appearance.SYSTEM.useDark(true))
        assertFalse(Appearance.SYSTEM.useDark(false))
        assertTrue(Appearance.DARK.useDark(false))
        assertFalse(Appearance.LIGHT.useDark(true))
    }
}
