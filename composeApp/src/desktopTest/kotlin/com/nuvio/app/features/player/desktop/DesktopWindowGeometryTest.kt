package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopWindowGeometryTest {
    private fun geometry(width: Float, height: Float) =
        DesktopWindowGeometry(x = 100f, y = 100f, width = width, height = height)

    @Test
    fun slivers_saved_during_window_transitions_are_not_usable() {
        assertFalse(geometry(width = 1f, height = 38f).hasUsableSize)
        assertFalse(geometry(width = 1f, height = 133f).hasUsableSize)
        assertFalse(geometry(width = 1280f, height = 1f).hasUsableSize)
    }

    @Test
    fun normal_window_sizes_are_usable() {
        assertTrue(geometry(width = 1280f, height = 820f).hasUsableSize)
        assertTrue(geometry(width = 200f, height = 200f).hasUsableSize)
    }
}
