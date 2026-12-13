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

class DesktopExternalPlayerTest {
    private val request = ExternalPlayerPlaybackRequest(
        sourceUrl = "https://example.invalid/video%20clip.mp4?part=4&format=hd",
        title = "Episode & credits",
        sourceHeaders = mapOf("user-agent" to "Playback test", "Referer" to "https://example.invalid/"),
        resumePositionMs = 12_500,
        season = 1,
        episode = 2,
    )

    @Test
    fun onlyExecutablePlayersAreOfferedFromKnownLocations() {
        val home = createTempDirectory().toFile()
        try {
            val environment = mapOf("ProgramFiles" to home.path, "PATH" to File(home, "Tools").path)
            assertTrue(installedPlayers(DesktopHostOs.WINDOWS, environment, home).isEmpty())
            val vlc = File(home, "VideoLAN/VLC/vlc.exe")
            val mpv = File(home, "Tools/mpv.exe")
            for (file in listOf(vlc, mpv)) {
                file.parentFile.mkdirs()
                file.createNewFile()
                file.setExecutable(true)
            }
            val players = installedPlayers(DesktopHostOs.WINDOWS, environment, home)
            assertEquals(listOf(mpv, vlc), players.map { it.executable })
            assertEquals(listOf("mpv", "VLC"), players.map { it.app.name })
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun mpvReceivesTheResumePositionAndStreamHeadersAsSeparateArguments() {
        val mpv = player("mpv")
        val command = assertNotNull(mpv.command(request))
        assertTrue("--start=12.5" in command)
        assertTrue("--force-media-title=Episode & credits - S01E02" in command)
        assertTrue("--user-agent=Playback test" in command)
        assertTrue("--referrer=https://example.invalid/" in command)
        assertEquals(listOf("--", request.sourceUrl), command.takeLast(2))
    }

    @Test
    fun iinaUsesItsCliProtocolAndEscapesSubtitlePaths() {
        val dir = createTempDirectory().toFile()
        try {
            val names = if (File.separatorChar == '/') listOf("English.srt", "Two: tracks.srt") else listOf("English.srt")
            val tracks = names.map { File(dir, it).apply { createNewFile() } }
            val command = assertNotNull(player("iina", DesktopHostOs.MACOS).command(request.copy(
                sourceHeaders = request.sourceHeaders + ("Origin" to "https://example.invalid"),
                subtitles = tracks.map { SubtitleInput(it.toURI().toASCIIString(), "English", "en") },
            )))
            assertTrue("--no-stdin" in command)
            assertTrue("--keep-running" in command)
            assertTrue("--mpv-start=12.5" in command)
            assertTrue("--mpv-resume-playback=no" in command)
            assertTrue("--mpv-force-media-title=Episode & credits - S01E02" in command)
            assertTrue("--mpv-user-agent=Playback test" in command)
            assertTrue("--mpv-referrer=https://example.invalid/" in command)
            assertTrue("--mpv-http-header-fields=Origin: https://example.invalid" in command)
            val paths = tracks.joinToString(":") { it.absolutePath.replace(":", "\\:") }
            assertTrue("--mpv-sub-files=$paths" in command)
            assertFalse("--" in command)
            assertEquals(request.sourceUrl, command.last())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun vlcUsesPerItemUserAgentAndPlatformSpecificInstanceFlags() {
        val mac = assertNotNull(player("vlc", DesktopHostOs.MACOS).command(request))
        assertTrue("--start-time=12.5" in mac)
        assertTrue("--http-referrer=https://example.invalid/" in mac)
        assertFalse("--no-one-instance" in mac)
        assertEquals(listOf("--", request.sourceUrl, ":http-user-agent=Playback test"), mac.takeLast(3))
        val windows = assertNotNull(player("vlc", DesktopHostOs.WINDOWS).command(request))
        assertTrue("--no-one-instance" in windows)
    }

    @Test
    fun localFileUrisAreDecodedAndMissingFilesAreRejected() {
        val directory = createTempDirectory().toFile()
        try {
            val file = File(directory, "Movie trailer.mp4").apply { createNewFile() }
            val subtitle = File(directory, "Movie trailer.en.srt").apply { createNewFile() }
            val localRequest = request.copy(
                sourceUrl = file.toURI().toASCIIString(),
                sourceHeaders = emptyMap(),
                subtitles = listOf(SubtitleInput(subtitle.toURI().toASCIIString(), "English", "en")),
                resumePositionMs = 0L,
            )
            for (id in listOf("mpv", "vlc", "iina")) {
                val command = assertNotNull(player(id).command(localRequest))
                assertEquals(file.absolutePath, command.last())
                val option = if (id == "iina") {
                    "--mpv-sub-files=${subtitle.absolutePath.replace(":", "\\:")}"
                } else {
                    "--sub-file=${subtitle.absolutePath}"
                }
                assertTrue(option in command)
                assertFalse(command.any { it.startsWith("--start") })
            }
            file.delete()
            assertNull(player("mpv").command(localRequest))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun onlyOfferHandoffWhenThePlayerCanSendAllRequiredHeaders() {
        val origin = mapOf("OrIgIn" to "https://example.invalid")
        for (id in listOf("mpv", "iina", "vlc")) {
            val player = player(id)
            val state = PlayerSettingsUiState(externalPlayerId = id, externalPlayerApp = player.app)
            assertTrue(state.canOpenExternally(request.sourceHeaders))
            assertEquals(id != "vlc", state.canOpenExternally(origin))
            assertFalse(state.canOpenExternally(mapOf("Authorization" to "private")))
            assertFalse(state.canOpenExternally(mapOf("user-agent" to "line\nbreak")))
        }
        assertFalse(PlayerSettingsUiState().canOpenExternally(emptyMap()))
    }

    @Test
    fun unplayableSchemesAndUnsafeHeadersDoNotLaunch() {
        for (id in listOf("mpv", "vlc", "iina")) {
            val player = player(id)
            for (source in listOf("", "--version", "javascript:void(0)", "http:///missing-host", "magnet:?xt=abc")) {
                assertNull(player.command(request.copy(sourceUrl = source)))
            }
            assertNull(player.command(request.copy(sourceHeaders = mapOf("User-Agent" to "invalid\r\nvalue"))))
            assertNull(player.command(request.copy(sourceHeaders = mapOf("Origin" to "https://example.invalid,Extra: x"))))
            assertNull(player.command(request.copy(sourceHeaders = mapOf("Authorization" to "private"))))
        }
        assertEquals(ExternalPlayerIntentResult.NotConfigured, ExternalPlayerPlatform.buildIntent(request, "missing"))
    }

    private fun player(id: String, os: DesktopHostOs = DesktopHostOs.LINUX) =
        InstalledPlayer(ExternalPlayerApp(id, id), File(id), os)
}
