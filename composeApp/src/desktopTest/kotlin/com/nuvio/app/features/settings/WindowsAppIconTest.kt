package com.nuvio.app.features.settings

import com.nuvio.app.features.player.desktop.DesktopHostOs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowsAppIconTest {
    @Test
    fun everyWindowsIconHasTransparentFramesForTaskbarAndExplorerSizes() {
        for (icon in AppIconOption.entries) {
            val frames = icon.windowIcons(DesktopHostOs.WINDOWS)
            assertEquals(listOf(16, 20, 24, 28, 32, 40, 48, 64, 96, 128, 256), frames.map { it.width })
            for (frame in frames) {
                val size = frame.width
                val label = "${icon.key} ${size}px"
                assertEquals(size, frame.height, label)
                assertEquals(0, frame.getRGB(0, 0) ushr 24, label)
                val center = (0 until size).map { frame.getRGB(it, size / 2) }
                val play = center.subList(size * 2 / 5, size / 2)
                assertTrue(play.any { it ushr 24 >= 200 && it and 255 >= 230 }, label)
                val gap = center.subList(size * 3 / 10, size * 2 / 5)
                assertTrue(gap.any { it ushr 24 in 30..220 }, label)
                if (size >= 32) assertTrue(gap.any { it ushr 24 < 20 }, label)
            }
        }
    }

    @Test
    fun otherDesktopsKeepTheirExistingPng() {
        for (os in listOf(DesktopHostOs.MACOS, DesktopHostOs.LINUX)) {
            val frame = AppIconOption.ORIGINAL.windowIcons(os).single()
            assertEquals(256, frame.width)
            assertEquals(0xff000000.toInt(), frame.getRGB(82, 128))
        }
    }
}
