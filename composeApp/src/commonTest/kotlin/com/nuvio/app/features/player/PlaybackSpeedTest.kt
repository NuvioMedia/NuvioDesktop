package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackSpeedTest {
    @Test
    fun cycleIncludesSpeedsAboveTwoX() {
        assertEquals(2.5f, nextPlaybackSpeed(2f))
        assertEquals(3f, nextPlaybackSpeed(2.5f))
        assertEquals(4f, nextPlaybackSpeed(3f))
        assertEquals(1f, nextPlaybackSpeed(4f))
    }

    @Test
    fun cycleAdvancesFromCustomSpeedToNextPreset() {
        assertEquals(2.5f, nextPlaybackSpeed(2.3f))
        assertEquals(4f, nextPlaybackSpeed(3.7f))
        assertEquals(1f, nextPlaybackSpeed(0.5f))
    }

    @Test
    fun clampsPlaybackSpeedToSupportedRange() {
        assertEquals(0.25f, clampPlaybackSpeed(0.1f))
        assertEquals(4f, clampPlaybackSpeed(8f))
        assertEquals(2.35f, clampPlaybackSpeed(2.35f))
        assertEquals(1f, clampPlaybackSpeed(Float.NaN))
    }
}
