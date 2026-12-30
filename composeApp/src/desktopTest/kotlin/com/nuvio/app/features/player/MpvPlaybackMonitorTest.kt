package com.nuvio.app.features.player

import com.sun.jna.Platform
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvPlaybackMonitorTest {
    private val request = ExternalPlayerPlaybackRequest("https://example.test/clip.mp4", "Clip")
    private val samples = mutableListOf<ExternalPlaybackSample>()
    private val events = MpvEvents(request, samples::add)

    @Test
    fun sendsPausedSeeksAndTheLastPositionWithoutInventingAPauseOnStop() {
        started()
        events.property("pause", "true")
        events.flush()
        events.property("time-pos", "8.314")
        events.flush()
        events.property("pause", "false")
        events.flush()
        events.property("time-pos", "8.5")
        assertTrue(events.accept("""{"event":"end-file","reason":"stop"}"""))
        assertEquals(listOf(1250L, 1250L, 8314L, 8314L, 8500L), samples.map { it.positionMs })
        assertEquals(listOf(true, false, false, true, true), samples.map { it.playing })
        assertFalse(samples.any { it.ended })
    }

    @Test
    fun treatsKeepOpenPauseAndEofAsOneCompletion() {
        started()
        events.property("pause", "true")
        assertTrue(events.property("eof-reached", "true"))
        assertEquals(2, samples.size)
        assertEquals(ExternalPlaybackSample(12000, 12000, playing = true, ended = true), samples.last())
    }

    @Test
    fun ignoresUnrelatedMediaAndNeverReportsAnUnloadedFile() {
        assertFalse(events.accept("unparseable"))
        events.property("duration", "12")
        events.property("time-pos", "null")
        assertTrue(events.property("path", "\"https://example.test/another.mp4\""))
        assertTrue(samples.isEmpty())
        val unloaded = MpvEvents(request, samples::add)
        unloaded.property("path", "\"${request.sourceUrl}\"")
        assertTrue(unloaded.accept("""{"event":"end-file","reason":"error"}"""))
        assertTrue(samples.isEmpty())
    }

    @Test
    fun acceptsIinaEncodedUrlsButKeepsEscapedDelimitersDistinct() {
        val clip = request.copy(sourceUrl = " https://example.test/ق.mp4?token=h%2Bz%3D ", durationMs = 12000)
        val session = MpvEvents(clip, samples::add)
        assertFalse(session.property("path", "\"https://example.test/%D9%82.mp4?token=h%2Bz%3D\""))
        session.property("time-pos", "2")
        session.flush()
        assertEquals(ExternalPlaybackSample(2000, 12000, playing = true), samples.single())
        assertTrue(session.property("path", "\"https://example.test/%D9%82.mp4?token=h+z=\""))
    }

    @Test
    fun stopsTrackingWhenTheNextPlaylistItemStarts() {
        started()
        events.property("time-pos", "1.5")
        assertTrue(events.accept("""{"event":"start-file"}"""))
        assertEquals(ExternalPlaybackSample(1500, 12000, playing = true), samples.last())
    }

    @Test
    fun usesDistinctEndpointsBeforeTheMediaArgument() {
        val paths = listOf(false, true).map { iina ->
            val builder = ProcessBuilder(listOf("player", "--", request.sourceUrl))
            MpvPlaybackMonitor(request, iina).use { monitor ->
                monitor.configure(builder)
                val option = builder.command()[1]
                val prefix = if (iina) "--mpv-" else "--"
                assertTrue(option.startsWith("${prefix}input-ipc-server="))
                assertEquals(request.sourceUrl, builder.command().last())
                option.substringAfter('=')
            }
        }
        assertEquals(2, paths.distinct().size)
        if (Platform.isWindows()) {
            assertTrue(paths.all { it.startsWith("\\\\.\\pipe\\") })
        } else {
            assertTrue(paths.none { Files.exists(Path.of(it).parent) })
        }
    }

    @Test
    fun cancellationReleasesAStalledUnixSocket() = runBlocking {
        assumeFalse(Platform.isWindows())
        val builder = ProcessBuilder("iina-cli", request.sourceUrl)
        val process = ProcessBuilder("/usr/bin/true").start()
        MpvPlaybackMonitor(request, iina = true).use { monitor ->
            monitor.configure(builder)
            val path = Path.of(builder.command()[1].substringAfter('='))
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path.parent)))
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
                server.bind(UnixDomainSocketAddress.of(path))
                server.configureBlocking(false)
                val observer = launch(Dispatchers.IO) { monitor.observe(process, samples::add) }
                withTimeout(3000) {
                    var peer = server.accept()
                    while (peer == null) {
                        delay(10)
                        peer = server.accept()
                    }
                    peer.use { observer.cancelAndJoin() }
                }
                assertFalse(Files.exists(path.parent))
            }
        }
        assertTrue(samples.isEmpty())
    }

    private fun started() {
        events.property("path", "\"${request.sourceUrl}\"")
        events.property("duration", "12")
        events.property("time-pos", "1.25")
        events.flush()
    }

    private fun MpvEvents.property(name: String, data: String): Boolean =
        accept("""{"event":"property-change","name":"$name","data":$data}""")
}
