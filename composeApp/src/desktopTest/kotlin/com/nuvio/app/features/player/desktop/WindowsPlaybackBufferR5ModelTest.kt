package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WindowsPlaybackBufferR5ModelTest {
    @Test fun explicitModesRoundTripAndDefaultKeepsSavedCustomValuesInactive() {
        val custom = WindowsPlaybackBuffers.defaults.withMode(WindowsBufferMode.CUSTOM)
            .copy(manualForwardBytes = 275_000_000L, manualBackBytes = 0L)
            .withMinAheadSeconds(5).withMaxAheadSeconds(95)
        for (mode in WindowsBufferMode.entries) {
            val state = custom.withMode(mode)
            val loaded = WindowsPlaybackBuffers.fromStored(state.stored())
            assertEquals(state, loaded)
            assertEquals(mode, loaded.mode)
            assertEquals(275_000_000L, loaded.requestedForwardBytes)
            assertEquals(95, loaded.maxAheadSeconds)
            assertEquals(custom, loaded.withMode(WindowsBufferMode.CUSTOM))
        }
    }

    @Test fun unsetAndLegacyRecordsChooseCompatibleModes() {
        assertEquals(WindowsBufferMode.DEFAULT, WindowsPlaybackBuffers.fromStored(null).mode)
        assertEquals(WindowsBufferMode.DEFAULT, WindowsPlaybackBuffers.fromStored("v3:150:50:0:0:0::").mode)
        assertEquals(WindowsBufferMode.AUTOMATIC, WindowsPlaybackBuffers.fromStored("v3:150:50:95:5:1:275000000:").mode)
        assertEquals(WindowsBufferMode.CUSTOM, WindowsPlaybackBuffers.fromStored("v3:150:50:95:5:0:275000000:").mode)
        assertEquals(WindowsBufferMode.CUSTOM, WindowsPlaybackBuffers.fromStored("v3:150:50:0:0:0::0").mode)
    }

    @Test fun legacyR3SizesDoNotChange() {
        assertEquals(WindowsPlaybackBuffers(1024, 50), WindowsPlaybackBuffers.fromStored("1024:50"))
        assertEquals(WindowsPlaybackBuffers.defaults, WindowsPlaybackBuffers.fromStored(null))
        assertEquals(WindowsPlaybackBuffers(150, 0), WindowsPlaybackBuffers.fromStored("broken:0"))
    }

    @Test fun r4PreferencesRestoreAllFields() {
        val record = WindowsPlaybackBuffers(900, 0, 1200, 10, true)
        assertEquals(record, WindowsPlaybackBuffers.fromStored(record.stored()))
        assertEquals(WindowsPlaybackBuffers.defaults, WindowsPlaybackBuffers.fromStored("v2:150:50:0:0:0"))
    }

    @Test fun loadingInvalidValuesUsesSafeFallbacksAndBounds() {
        assertEquals(WindowsPlaybackBuffers(175, 0, 5, 5), WindowsPlaybackBuffers.fromStored("v2:175:0:5:9:0"))
        assertEquals(WindowsPlaybackBuffers.defaults, WindowsPlaybackBuffers.fromStored("v2:0:1000:1201:-1:0"))
        assertFailsWith<IllegalArgumentException> { WindowsPlaybackBuffers(maxAheadSeconds = 5, minAheadSeconds = 6) }
        assertFailsWith<IllegalArgumentException> { WindowsPlaybackBuffers(minAheadSeconds = 1201) }
    }
    @Test fun bothSlidersHaveTheSameFixedSecondsForEverySelection() {
        assertEquals(1201, windowsAheadSecondsRange.count())
        assertEquals(0, windowsAheadSecondsRange.first)
        assertEquals(1200, windowsAheadSecondsRange.last)
        assertEquals(97, WindowsPlaybackBuffers.fromStored("v2:150:50:97:5:0").maxAheadSeconds)
    }

    @Test fun raisingMinRaisesMaxAndLoweringMaxStopsAtMin() {
        val settings = WindowsPlaybackBuffers(maxAheadSeconds = 100, minAheadSeconds = 50)
        assertEquals(settings.copy(maxAheadSeconds = 50), settings.withMaxAheadSeconds(49))
        assertEquals(settings.copy(minAheadSeconds = 1000, maxAheadSeconds = 1000), settings.withMinAheadSeconds(1000))
        assertEquals(settings.copy(maxAheadSeconds = 50), settings.withMaxAheadSeconds(0))
        assertEquals(settings.copy(minAheadSeconds = 30, maxAheadSeconds = 1000), settings.withMinAheadSeconds(1000).withMinAheadSeconds(30))
        assertEquals(settings.copy(minAheadSeconds = 0), settings.withMinAheadSeconds(0))
        val max = WindowsPlaybackBuffers.defaults.withMinAheadSeconds(1200).withMaxAheadSeconds(1)
        assertEquals(1200, max.minAheadSeconds)
        assertEquals(1200, max.maxAheadSeconds)
        assertEquals(max, WindowsPlaybackBuffers.fromStored(max.stored()))
    }

    @Test fun oldAutoAndPositiveMinSurviveUntilFirstTimeInteraction() {
        val old = WindowsPlaybackBuffers.fromStored("v2:150:50:0:5:0")
        assertEquals(0, old.maxAheadSeconds)
        assertEquals(5, old.minAheadSeconds)
        assertEquals(old, WindowsPlaybackBuffers.fromStored(old.stored()))
        assertEquals(old.copy(maxAheadSeconds = 5), old.withMaxAheadSeconds(0))
        assertEquals(old.copy(minAheadSeconds = 7, maxAheadSeconds = 7), old.withMinAheadSeconds(7))
    }

    @Test fun exactDecimalValuesRoundTripWithoutChangingLegacySizes() {
        val legacy = WindowsPlaybackBuffers.fromStored("v2:1024:50:95:5:0")
        assertEquals(1_073_741_824L, legacy.requestedForwardBytes)
        assertEquals(52_428_800L, legacy.requestedBackBytes)
        val changed = legacy.copy(manualForwardBytes = 2_000_000_000L, manualBackBytes = 0L)
        assertEquals(changed, WindowsPlaybackBuffers.fromStored(changed.stored()))
        assertEquals(2_000_000_000L, changed.requestedForwardBytes)
        assertEquals(0L, changed.requestedBackBytes)
        assertEquals(legacy, WindowsPlaybackBuffers.fromStored("v3:1024:50:95:5:0:2000000001:53"))
    }

    @Test fun exhaustiveFixedScaleNeverCrossesThePeerBound() {
        for (fixed in windowsAheadSecondsRange) {
            val a = WindowsPlaybackBuffers(minAheadSeconds = fixed)
            val b = WindowsPlaybackBuffers(maxAheadSeconds = fixed)
            for (requested in windowsAheadSecondsRange) {
                val max = a.withMaxAheadSeconds(requested)
                val min = b.withMinAheadSeconds(requested)
                check(max.minAheadSeconds == fixed && (max.maxAheadSeconds == 0 || max.maxAheadSeconds >= fixed))
                check(min.minAheadSeconds == requested && min.maxAheadSeconds == maxOf(fixed, requested))
            }
        }
    }
}
