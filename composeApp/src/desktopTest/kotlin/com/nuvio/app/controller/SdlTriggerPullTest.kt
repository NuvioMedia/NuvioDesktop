package com.nuvio.app.controller

import kotlin.test.Test
import kotlin.test.assertEquals

class SdlTriggerPullTest {
    @Test
    fun coversTheWholeTravelFromReleasedToFullyPulled() {
        assertEquals(0f, DesktopControllerInput.sdlTriggerPull(0))
        assertEquals(0.5f, DesktopControllerInput.sdlTriggerPull(16_384), absoluteTolerance = 0.001f)
        assertEquals(1f, DesktopControllerInput.sdlTriggerPull(Short.MAX_VALUE))
    }
}
