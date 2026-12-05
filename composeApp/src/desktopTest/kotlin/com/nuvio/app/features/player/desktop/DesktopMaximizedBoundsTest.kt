package com.nuvio.app.features.player.desktop

import java.awt.Insets
import java.awt.Rectangle
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopMaximizedBoundsTest {
    @Test
    fun `bounds start at the work area and are one pixel larger`() {
        val bounds = maximizedBoundsForWorkArea(
            screen = Rectangle(1920, 0, 2560, 1440),
            insets = Insets(0, 0, 48, 0),
        )

        assertEquals(Rectangle(1920, 0, 2561, 1393), bounds)
    }

    @Test
    fun `missing insets fall back to the whole screen`() {
        val screen = Rectangle(0, 0, 1920, 1080)

        assertEquals(screen, maximizedBoundsForWorkArea(screen = screen, insets = null))
    }

    @Test
    fun `device size is not short of the work area at 125 percent`() {
        // 3840x2160 at 125% with a 72 px taskbar. In user space the screen is
        // 3072x1728 and the 57.6 px inset rounds up to 58.
        val scale = 1.25
        val deviceWorkAreaHeight = 2160 - 72
        val bounds = maximizedBoundsForWorkArea(
            screen = Rectangle(0, 0, 3072, 1728),
            insets = Insets(0, 0, 58, 0),
        )

        assertTrue(awtDeviceSize(bounds.height, scale) >= deviceWorkAreaHeight)
        assertTrue(awtDeviceSize(bounds.width, scale) >= 3840)
    }

    // AWT converts user-space sizes to device pixels by rounding half down.
    private fun awtDeviceSize(userSize: Int, scale: Double): Int = ceil(userSize * scale - 0.5).toInt()
}
