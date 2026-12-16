package com.nuvio.app.features.player

import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VlcPlaybackMonitorTest {
    private val source = "https://example.invalid/Video%20%C3%A9.mp4?token=AB%2FC+plus%3D"
    private val input = "https://example.invalid/Video é.mp4?token=AB/C+plus="
    private val request = ExternalPlayerPlaybackRequest(source, "Video")
    private val samples = mutableListOf<ExternalPlaybackSample>()
    private val events = VlcEvents(request, samples::add)

    @Test
    fun usesPrivateConsoleOrAuthenticatedLoopbackAndKeepsMediaArguments() {
        val builder = ProcessBuilder(listOf("vlc", "--play-and-exit", "--", source))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
        VlcPlaybackMonitor(request).use { it.configure(builder) }
        assertEquals(listOf("--play-and-exit", "--", source), builder.command().takeLast(3))
        assertEquals("--extraintf=luacli", builder.command()[1])
        assertEquals(ProcessBuilder.Redirect.PIPE, builder.redirectError())
        val config = builder.command()[2]
        if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
            assertTrue(config.startsWith("--lua-config=cli={host='telnet://127.0.0.1:"))
            assertTrue(config.substringAfter("password='", "").substringBefore("'").length >= 32)
        } else {
            assertEquals("--lua-config=cli={host='*console'}", config)
            assertEquals(ProcessBuilder.Redirect.PIPE, builder.redirectOutput())
        }
    }

    @Test
    fun reportsRealPlaybackPauseAndBackwardSeekOnlyForTheRequestedItem() {
        events.status(0)
        events.status(18)
        events.status(19, state = "paused")
        events.status(7)
        events.status(22, uri = "https://example.invalid/another.mp4")
        events.status(23)
        events.finish()
        assertTrue(events.detached)
        assertEquals(listOf(18_000L, 19_000L, 7_000L), samples.map { it.positionMs })
        assertEquals(listOf(true, false, true), samples.map { it.playing })
        assertTrue(samples.none { it.ended })
    }

    @Test
    fun stopsTrackingWithoutAnExtraPauseWhenThePlayerStops() {
        events.status(18)
        events.status(0, state = "stopped")
        events.status(9)
        assertTrue(events.detached)
        assertEquals(ExternalPlaybackSample(18_000, 25_000, true), samples.single())
    }

    @Test
    fun recognizesLocalFileWithSpacesAndLiteralPlus() {
        val file = File("Video + episode.mp4").absoluteFile
        val local = VlcEvents(request.copy(sourceUrl = file.toURI().toASCIIString()), samples::add)
        local.status(4, uri = file.toPath().toUri().toString().replace("%20", " "))
        assertEquals(ExternalPlaybackSample(4_000, 25_000, true), samples.single())
    }

    @Test
    fun onlyConfirmsTheEndForActivePlaybackInTheFinalSecond() {
        events.status(12)
        events.log("[00001] main playlist: end of playlist, exiting")
        events.finish()
        assertEquals(1, samples.size)
        events.status(24)
        events.finish()
        assertEquals(ExternalPlaybackSample(25_000, 25_000, true, ended = true), samples.last())
    }

    @Test
    fun closingNearTheEndDoesNotMarkTheVideoFinished() {
        events.status(24)
        events.finish()
        events.log("[00001] [cli] lua interface: Requested shutdown.")
        events.log("[00001] main playlist: end of playlist, exiting")
        events.finish()
        assertTrue(samples.none { it.ended })
    }

    private fun VlcEvents.status(seconds: Int, state: String = "playing", uri: String = input) {
        accept("> ( new input: $uri )")
        accept("( audio volume: 256 )")
        accept("( state $state )")
        accept(seconds.toString())
        accept("25")
    }
}
