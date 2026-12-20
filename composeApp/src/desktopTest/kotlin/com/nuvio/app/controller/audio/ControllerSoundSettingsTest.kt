package com.nuvio.app.controller.audio

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ControllerSoundSettingsTest {
    private var previousValue: Boolean = true

    @AfterTest
    fun restore() {
        ControllerSoundSettings.setEnabled(previousValue)
    }

    @Test
    fun desktopToggleUpdatesAndPersistsPreference() {
        assertTrue(ControllerSoundSettings.isSupported)
        previousValue = ControllerSoundSettings.isEnabled()

        ControllerSoundSettings.setEnabled(false)
        assertFalse(ControllerSoundSettings.isEnabled())
        assertFalse(ControllerSoundSettings.enabled.value)
        assertEquals(false, ControllerSoundSettingsStorage.loadEnabled())

        ControllerSoundSettings.setEnabled(true)
        assertTrue(ControllerSoundSettings.isEnabled())
        assertTrue(ControllerSoundSettings.enabled.value)
        assertEquals(true, ControllerSoundSettingsStorage.loadEnabled())
    }
}
