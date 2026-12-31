package com.nuvio.app.features.settings

import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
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
    fun onlyExistingShortcutsWithThePreviousArtworkAreRefreshed() {
        val icon = AppIconOption.ORIGINAL
        val root = Files.createTempDirectory("shortcut-icons")
        try {
            val file = root.resolve("${icon.desktopIconPath}.ico")
            WindowsAppShortcutIconUpdater.replaceLegacyIcon(icon, root)
            assertFalse(Files.exists(file))
            Files.createDirectories(file.parent)
            val legacy = ByteArray(22) + javaClass.getResourceAsStream("/${icon.desktopIconPath}.png")!!.use { it.readBytes() }
            val custom = legacy.copyOf().apply { this[lastIndex] = 1 }
            Files.write(file, custom)
            WindowsAppShortcutIconUpdater.replaceLegacyIcon(icon, root)
            assertContentEquals(custom, Files.readAllBytes(file))
            Files.write(file, legacy)
            WindowsAppShortcutIconUpdater.replaceLegacyIcon(icon, root)
            val expected = javaClass.getResourceAsStream("/${icon.desktopIconPath}.ico")!!.use { it.readBytes() }
            assertContentEquals(expected, Files.readAllBytes(file))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun foldersOfAccountsWithNonAsciiNamesAreReadIntact() {
        if (DesktopHostOs.current != DesktopHostOs.WINDOWS) return
        for (folder in listOf("C:\\Users\\Müller Жук", "C:\\Users\\O\u2019Connor's")) {
            val quoted = WindowsAppShortcutIconUpdater.powerShellQuoted(folder)
            assertEquals(folder, WindowsAppShortcutIconUpdater.evaluatePowerShell(quoted))
        }
        assertEquals("", WindowsAppShortcutIconUpdater.evaluatePowerShell("''"))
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
