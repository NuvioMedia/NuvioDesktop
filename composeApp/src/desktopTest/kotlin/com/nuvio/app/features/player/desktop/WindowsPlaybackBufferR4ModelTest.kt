package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WindowsPlaybackBufferR4ModelTest {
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
    @Test fun fixedMaximumOptions() {
        assertEquals(0, windowsAheadSecondsRange.first)
        assertEquals(1200, windowsAheadSecondsRange.last)
    }
}
