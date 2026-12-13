package com.nuvio.app.features.player.desktop

import java.awt.Insets
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopWindowGeometryTest {
    @Test
    fun primaryScreenUsesNativeMaximizeBounds() {
        assertNull(desktopMaximizedBounds(true, Rectangle(0, 0, 2327, 1309), Insets(0, 0, 44, 0)))
    }

    @Test
    fun secondaryScreenKeepsItsOwnTaskbarAndNegativeOrigin() {
        val screen = Rectangle(-1920, -120, 1920, 1080)
        val taskbar = Insets(0, 50, 0, 0)
        assertEquals(Rectangle(-1870, -120, 1870, 1080), desktopMaximizedBounds(false, screen, taskbar))
    }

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
