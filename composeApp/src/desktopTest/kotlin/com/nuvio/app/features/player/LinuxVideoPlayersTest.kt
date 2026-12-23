package com.nuvio.app.features.player

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinuxVideoPlayersTest {
    private val directory = createTempDirectory("video players").toFile()
    private val binary = executable("player")

    @AfterTest
    fun cleanup() {
        directory.deleteRecursively()
    }

    @Test
    fun resolvesAbsoluteAndPathExecutablesWithoutSplittingSpaces() {
        val expected = VideoHandler(binary, "Videos")
        assertEquals(expected, handler(binary.path))
        assertEquals(expected, handler(binary.name))
        assertNull(handler("./player"))
        assertNull(handler("player %U"))
        assertNull(handler("missing"))
    }

    @Test
    fun requiresBothPlayerCategoryAndVideoSupport() {
        assertNull(handler(categories = "Network;WebBrowser;"))
        assertNull(handler(categories = "AudioVideo;Video;AudioVideoEditing;"))
        assertNull(handler(categories = "AudioVideo;Video;Converter;"))
        assertNull(handler(categories = null))
        assertNull(handler(types = arrayOf("audio/mpeg")))
        assertNull(handler(types = null))
    }

    @Test
    fun launchesSandboxEntriesThroughGioWithTheDesktopFileAsOneArgument() {
        val flatpak = executable("flatpak")
        val entry = File(directory, "My Player.desktop").apply { createNewFile() }
        assertNull(handler(flatpak.path, desktopFile = entry.path))
        val gio = executable("gio")
        val expected = VideoHandler(gio, "Videos (Flatpak)", listOf("launch", entry.path))
        assertEquals(expected, handler(flatpak.path, desktopFile = entry.path))
        assertNull(handler(flatpak.path, desktopFile = null))
        assertEquals(expected.copy(name = "Videos"), handler(executable("env").path, desktopFile = entry.path))
    }

    private fun executable(name: String) = File(directory, name).apply {
        createNewFile()
        setExecutable(true)
    }

    private fun handler(
        command: String = binary.name,
        categories: String? = "AudioVideo;Player;Video;",
        types: Array<String>? = arrayOf("audio/mpeg", "video/x-matroska"),
        desktopFile: String? = null,
    ) = linuxVideoHandler("Videos", command, categories, types, desktopFile, directory.path)
}
