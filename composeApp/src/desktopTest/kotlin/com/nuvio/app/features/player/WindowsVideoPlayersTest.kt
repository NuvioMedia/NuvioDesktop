package com.nuvio.app.features.player

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WindowsVideoPlayersTest {
    @Test
    fun keepsPlayerOptionsBeforeTheMediaArgument() = withPlayer("Video Player.exe") { player ->
        val handler = windowsVideoHandler("\"$player\" /prefetch:6 /Play \"%L\"", "Media Player")
        assertEquals(VideoHandler(player, "Media Player", listOf("/prefetch:6", "/Play")), handler)
        assertEquals(VideoHandler(player, "Video Player"), windowsVideoHandler("\"$player\" %1", "@app.dll,-1"))
    }

    @Test
    fun rejectsMissingExecutablesAndIndirectCommands() = withPlayer("mpc-hc64.exe") { player ->
        assertNull(windowsVideoHandler("mpc-hc64.exe %1", null))
        assertNull(windowsVideoHandler("\"$player\" \"%1\" /queue", null))
        assertNull(windowsVideoHandler("\"$player\" \"%1\" & echo hello", null))
        assertNull(windowsVideoHandler("\"$player\" --open=%1", null))
        assertNull(windowsVideoHandler("\"$player\"", null))
        assertNull(windowsVideoHandler("\"$player.missing.exe\" \"%1\"", null))
    }

    @Test
    fun skipsBrowsersEditorsAndShellLaunchers() {
        for (name in listOf("msedge.exe", "chrome.exe", "Video Editor.exe", "rundll32.exe", "cmd.exe")) {
            withPlayer(name) { assertNull(windowsVideoHandler("\"$it\" \"%1\"", null)) }
        }
    }

    private fun withPlayer(name: String, test: (File) -> Unit) {
        val folder = createTempDirectory("Program Files ").toFile()
        try {
            val file = File(folder, name)
            file.createNewFile()
            file.setExecutable(true)
            test(file)
        } finally {
            folder.deleteRecursively()
        }
    }
}
