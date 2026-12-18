package com.nuvio.app.features.player.desktop

import androidx.compose.ui.unit.IntSize
import com.nuvio.app.features.player.PlayerResizeMode
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopPlayerPipSizingTest {
    @Test
    fun `uses display dimensions and falls back as a pair`() {
        val properties = mutableMapOf(
            "video-out-params/dw" to "1920",
            "video-out-params/dh" to "804",
            "video-params/dw" to "720",
            "video-params/dh" to "576",
        )
        fun size() = desktopMpvVideoSize { properties[it].orEmpty() }
        assertEquals(IntSize(1920, 804), size())
        properties["video-out-params/dh"] = "0"
        assertEquals(IntSize(720, 576), size())
        properties["video-params/dw"] = ""
        assertEquals(IntSize.Zero, size())
    }

    @Test
    fun `pip fits video without changing inline resize selection`() {
        for (mode in PlayerResizeMode.entries) {
            assertEquals(PlayerResizeMode.Fit, desktopEffectiveResizeMode(mode, true))
            assertEquals(mode, desktopEffectiveResizeMode(mode, false))
        }
    }

    @Test
    fun `window follows media ratio while retaining its right edge`() {
        val bounds = Rectangle(100, 50, 480, 270)
        val wide = desktopPipBoundsForAspectRatio(bounds, 1920f / 804f)
        assertEquals(Rectangle(100, 50, 480, 201), wide)
        val portrait = desktopPipBoundsForAspectRatio(bounds, 9f / 16f)
        assertEquals(Rectangle(100, 50, 480, 853), portrait)
        val veryWide = desktopPipBoundsForAspectRatio(bounds, 3f)
        assertEquals(Rectangle(40, 50, 540, 180), veryWide)
    }

    @Test
    fun `remembered pip bounds survive a restore on the same display`() {
        val workArea = Rectangle(0, 0, 1920, 1040)
        val remembered = Rectangle(300, 120, 640, 360)
        assertEquals(remembered, desktopPipBoundsWithinWorkArea(remembered, workArea, 16f / 9f))
    }

    @Test
    fun `remembered pip bounds are pulled back onto the display without rescaling`() {
        val workArea = Rectangle(0, 0, 1920, 1040)
        val offScreen = Rectangle(2500, 1200, 640, 360)
        assertEquals(
            Rectangle(1280, 680, 640, 360),
            desktopPipBoundsWithinWorkArea(offScreen, workArea, 16f / 9f),
        )
    }

    @Test
    fun `oversized remembered pip bounds shrink proportionally into the display`() {
        val workArea = Rectangle(0, 0, 1000, 500)
        val oversized = Rectangle(100, 50, 1600, 900)
        val result = desktopPipBoundsWithinWorkArea(oversized, workArea, 16f / 9f)
        assertTrue(result.x >= workArea.x && result.y >= workArea.y)
        assertTrue(result.x + result.width <= workArea.x + workArea.width)
        assertTrue(result.y + result.height <= workArea.y + workArea.height)
        assertTrue(result.width < 1600)
        assertEquals(16f / 9f, result.width.toFloat() / result.height.toFloat(), 0.02f)
    }

    @Test
    fun `remembered pip bounds adopt the next video aspect ratio inside the display`() {
        val workArea = Rectangle(0, 0, 1920, 1040)
        val remembered = Rectangle(300, 120, 640, 360)
        val portrait = desktopPipBoundsWithinWorkArea(remembered, workArea, 9f / 16f)
        assertEquals(9f / 16f, portrait.width.toFloat() / portrait.height.toFloat(), 0.02f)
        assertTrue(portrait.x >= workArea.x && portrait.y >= workArea.y)
        assertTrue(portrait.x + portrait.width <= workArea.x + workArea.width)
        assertTrue(portrait.y + portrait.height <= workArea.y + workArea.height)
    }
}
