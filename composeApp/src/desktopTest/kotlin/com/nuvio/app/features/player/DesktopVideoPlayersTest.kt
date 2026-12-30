package com.nuvio.app.features.player

import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopVideoPlayersTest {
    private val request = ExternalPlayerPlaybackRequest(
        sourceUrl = "https://example.invalid/video%20clip?quality=hd&name=two",
        title = "A series",
        resumePositionMs = 42_500L,
    )

    @Test
    fun registeredPlayersAreDeduplicatedAndMissingAppsAreSkipped() = withFolder { folder ->
        val mpv = folder.binary("mpv.exe")
        val viewer = folder.binary("Video player.exe")
        val handlers = listOf(VideoHandler(mpv, "mpv player"), VideoHandler(viewer, "Viewer", listOf("/play")))
        fun discover() = installedPlayers(DesktopHostOs.WINDOWS, mapOf("PATH" to folder.path), folder, handlers + handlers)
        val players = discover()
        assertEquals(listOf("mpv", "Viewer"), players.map { it.app.name })
        assertTrue("--start=42.5" in assertNotNull(players.first().command(request)))
        val generic = players.last()
        assertFalse(generic.app.supportsPlaybackOptions)
        assertEquals(listOf(viewer.path, "/play", request.sourceUrl), generic.command(request))
        assertNull(generic.command(request.copy(sourceHeaders = mapOf("Authorization" to "private"))))
        assertNull(generic.command(request.copy(sourceUrl = "javascript:alert(1)")))
        assertEquals(generic.app.id, discover().last().app.id)
        viewer.delete()
        assertEquals(listOf("mpv"), discover().map { it.app.name })
    }

    @Test
    fun sandboxLaunchersKeepDistinctIdentitiesAndAcceptLocalMedia() = withFolder { folder ->
        val gio = folder.binary("gio")
        val file = File(folder, "A movie & extras.mp4").apply { createNewFile() }
        val players = listOf("A", "B").map {
            val entry = File(folder, "$it player.desktop").apply { createNewFile() }
            val args = listOf("launch", entry.path)
            val handler = VideoHandler(gio, it, args)
            val player = assertNotNull(handler.toPlayer(DesktopHostOs.LINUX))
            val local = request.copy(sourceUrl = file.toURI().toASCIIString())
            assertEquals(listOf(gio.path) + args + file.path, player.command(local))
            entry.delete()
            assertNull(handler.toPlayer(DesktopHostOs.LINUX))
            player
        }
        assertEquals(2, players.distinctBy { it.app.id }.size)
    }

    @Test
    fun macBundlesUseTheirCliOrOpenTheSpecificApplication() = withFolder { folder ->
        val bundle = File(folder, "My Player.app")
        val handler = VideoHandler(bundle, "My Player")
        bundle.mkdirs()
        assertNull(handler.toPlayer(DesktopHostOs.MACOS))
        val binaries = File(bundle, "Contents/MacOS").apply { mkdirs() }
        File(bundle, "Contents/Info.plist").createNewFile()
        binaries.binary("Viewer")
        val viewer = assertNotNull(handler.toPlayer(DesktopHostOs.MACOS))
        assertEquals(listOf("/usr/bin/open", "-W", "-a", bundle.path, request.sourceUrl), viewer.command(request))
        val cli = binaries.binary("iina-cli")
        val iina = assertNotNull(handler.toPlayer(DesktopHostOs.MACOS))
        assertEquals("iina", iina.app.id)
        assertEquals(cli, iina.executable)
        assertTrue("--mpv-start=42.5" in assertNotNull(iina.command(request)))
    }

    private fun File.binary(name: String) = resolve(name).apply {
        createNewFile()
        setExecutable(true)
    }

    private fun withFolder(test: (File) -> Unit) {
        val folder = createTempDirectory("Player apps ").toFile()
        try {
            test(folder)
        } finally {
            folder.deleteRecursively()
        }
    }
}
