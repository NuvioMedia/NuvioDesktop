package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.desktop.network.NetworkCalls
import com.nuvio.app.features.player.desktop.network.NetworkOptions
import com.nuvio.app.features.player.desktop.network.NetworkPlayback
import com.nuvio.app.features.player.desktop.network.StreamMemory
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativePlayerNetworkTest {
    @Test
    fun usesRelayContainingOnlyMediaAndDisposesItOnRelease() = withPlayer { origin, player ->
        player.attach(origin.url)
        val attempt = player.nextCreate()
        assertTrue(attempt.url.startsWith("http://127.0.0.1:"))
        assertFalse(attempt.url.contains("fixture-secret"))
        assertTrue(attempt.headers.isEmpty())
        val (status, data) = attempt.url.readPrefix()
        assertEquals(206, status)
        assertContentEquals(origin.video.copyOf(32), data)
        assertTrue(origin.requests.all { it.authorized })
        player.release()
        assertEquals(listOf(attempt.handle), player.disposed.toList())
        assertTrue(runCatching { attempt.url.readPrefix() }.exceptionOrNull() is IOException)
    }

    @Test
    fun upstreamFailureReopensDirectOnceWithOriginalUrlHeadersAndResume() = withPlayer { origin, player ->
        player.attach(origin.url, play = false, position = 24_500L, fraction = 0.6f)
        val relayAttempt = player.nextCreate()
        assertFalse(relayAttempt.url == origin.url)
        origin.failRanges.set(true)
        runCatching { relayAttempt.url.readPrefix() }
        val directAttempt = player.nextCreate()
        assertEquals(origin.url, directAttempt.url)
        assertEquals(false, directAttempt.play)
        assertEquals(24_500L, directAttempt.position)
        assertEquals(0f, directAttempt.fraction)
        assertTrue("X-Nuvio-Fixture: fixture-secret" in directAttempt.headers)
        assertTrue(directAttempt.headers.any { it.startsWith("User-Agent: ", ignoreCase = true) })
        assertEquals(listOf(relayAttempt.handle), player.disposed.toList())

        // The relay failure and a later libmpv END_FILE event can both arrive.
        repeat(2) { relayAttempt.sink.onPlayerEvent("mpvEndFileError", -13.0) }
        SwingUtilities.invokeAndWait {}
        assertNull(player.creates.poll())
        assertNull(player.errors.poll())
        assertEquals(2, player.attempts.get())
    }

    @Test
    fun nativeRelayErrorUsesCurrentPlaybackPositionAndPauseState() = withPlayer { origin, player ->
        player.attach(origin.url, play = true, fraction = 0.3f)
        val relayAttempt = player.nextCreate()
        player.awaitConfigured(relayAttempt)
        player.retrySnapshot.set(75_250L to false)
        relayAttempt.sink.onPlayerLog("ffmpeg", 30, "unused sensitive fixture text")
        relayAttempt.sink.onPlayerEvent("mpvEndFileError", -17.0)
        val directAttempt = player.nextCreate()
        assertEquals(origin.url, directAttempt.url)
        assertEquals(false, directAttempt.play)
        assertEquals(75_250L, directAttempt.position)
        assertEquals(0f, directAttempt.fraction)
        assertEquals(listOf(relayAttempt.handle), player.disposed.toList())
        assertNull(player.errors.poll())
    }

    @Test
    fun ignoredProbeRangeKeepsDirectHeadersAndPercentageResume() = withPlayer { origin, player ->
        origin.ignoreProbe.set(true)
        player.attach(origin.url, fraction = 0.45f)
        val direct = player.nextCreate()
        assertEquals(origin.url, direct.url)
        assertTrue("X-Nuvio-Fixture: fixture-secret" in direct.headers)
        assertEquals(0L, direct.position)
        assertEquals(0.45f, direct.fraction)
        assertEquals(1, origin.requests.size)
        assertEquals(1, player.attempts.get())
    }

    @Test
    fun releaseWhileProbeIsStalledCancelsBeforeNativeCreation() = withPlayer { origin, player ->
        origin.pauseProbe.set(true)
        player.attach(origin.url)
        assertTrue(origin.probeStarted.await(2, TimeUnit.SECONDS))
        // The origin will not finish the probe until AFTER release acknowledges cancellation.
        // Probing itself has a three-second timeout, so release must finish in less than that.
        player.release()
        assertNull(player.creates.poll())
        assertNull(player.errors.poll())
        assertTrue(player.disposed.isEmpty())
    }

    @Test
    fun staleNativeEventsFromReplacedSourceDoNotAffectReplacement() = withPlayer { origin, player ->
        player.attach(origin.url)
        val old = player.nextCreate()
        player.attach(origin.url + "&replacement=true", eligible = false)
        val replacement = player.nextCreate()
        assertEquals(origin.url + "&replacement=true", replacement.url)
        repeat(2) { old.sink.onPlayerEvent("mpvEndFileError", -13.0) }
        SwingUtilities.invokeAndWait {}
        assertNull(player.creates.poll())
        assertNull(player.errors.poll())
        assertEquals(2, player.attempts.get())
    }

    private fun withPlayer(block: (Origin, FakePlayer) -> Unit) {
        Origin().use { origin ->
            FakePlayer().use { player -> block(origin, player) }
        }
    }

    private class FakePlayer : Closeable {
        data class Created(
            val handle: Long,
            val url: String,
            val headers: List<String>,
            val play: Boolean,
            val position: Long,
            val fraction: Float,
            val sink: NativePlayerEventSink,
        )

        val creates = LinkedBlockingQueue<Created>()
        val errors = LinkedBlockingQueue<String>()
        val disposed = LinkedBlockingQueue<Long>()
        val attempts = AtomicInteger()
        val retrySnapshot = AtomicReference<Pair<Long, Boolean>?>(null)
        private val configured = LinkedBlockingQueue<Long>()
        private val memory = StreamMemory()
        private var released = false
        private val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = { _, url, headers, _, play, position, fraction, _, _, _, _, sink ->
                val handle = attempts.incrementAndGet().toLong()
                creates += Created(handle, url, headers.toList(), play, position, fraction, sink)
                handle
            },
            nativeDispose = { disposed += it },
            isHostDisplayable = { true },
            resolveHostView = { 1L },
            nativeControlsPageUrl = { "about:blank" },
            configureNative = { configured += it },
            nativeRetrySnapshot = { retrySnapshot.get() },
            networkPlayback = { source, bypass, failed ->
                NetworkPlayback(
                    source = source,
                    options = NetworkOptions(custom = true, parallel = !bypass, chunkKiB = 256),
                    memory = memory,
                    owner = { true },
                    newCalls = { NetworkCalls(allowLoopback = true, timeoutMs = it) },
                    onFailed = failed,
                )
            },
        )

        fun attach(url: String, play: Boolean = true, position: Long = 0L, fraction: Float? = null, eligible: Boolean = true) {
            controller.attach(
                sourceUrl = url,
                sourceHeaders = mapOf("X-Nuvio-Fixture" to "fixture-secret"),
                playWhenReady = play,
                initialPositionMs = position,
                initialProgressFraction = fraction,
                decoderPriority = 0,
                nvidiaRtxSuperResolutionEnabled = false,
                networkEligible = eligible,
                onError = { errors += it ?: "null" },
            )
        }

        fun nextCreate(): Created = assertNotNull(creates.poll(5, TimeUnit.SECONDS))
        fun awaitConfigured(create: Created) =
            assertEquals(create.handle, configured.poll(2, TimeUnit.SECONDS))

        fun release() {
            if (released) return
            controller.onRelease { released = true }
        }

        override fun close() {
            try {
                release()
            } finally {
                memory.clear()
            }
        }
    }

    private class Origin : Closeable {
        data class Request(val authorized: Boolean, val range: String?)
        val video = ByteArray(1024 * 1024).apply {
            this[3] = 24
            "ftypisom".encodeToByteArray().copyInto(this, 4)
        }
        val failRanges = AtomicBoolean()
        val pauseProbe = AtomicBoolean()
        val ignoreProbe = AtomicBoolean()
        val probeStarted = CountDownLatch(1)
        val requests = LinkedBlockingQueue<Request>()
        private val resume = CountDownLatch(1)
        private val workers = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = workers
            createContext("/fixture.mp4") { exchange ->
                try {
                    reply(exchange)
                } catch (_: IOException) {
                    // Closing a stalled probe or relay socket is expected here.
                } finally {
                    exchange.close()
                }
            }
            start()
        }
        val url = "http://127.0.0.1:${server.address.port}/fixture.mp4?ticket=fixture-secret"

        private fun reply(ex: HttpExchange) {
            val range = ex.requestHeaders.getFirst("Range")
            requests += Request(ex.requestHeaders.getFirst("X-Nuvio-Fixture") == "fixture-secret", range)
            if (ex.requestHeaders.getFirst("If-Range") == null) {
                probeStarted.countDown()
                if (pauseProbe.get()) resume.await(10, TimeUnit.SECONDS)
                if (ignoreProbe.get()) {
                    ex.sendResponseHeaders(200, -1)
                    return
                }
            } else if (failRanges.get()) {
                ex.sendResponseHeaders(429, -1)
                return
            }
            val span = range!!.removePrefix("bytes=").split("-")
            val start = span[0].toInt()
            val end = span[1].toInt()
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.responseHeaders.add("ETag", "\"fixture-content\"")
            ex.responseHeaders.add("Content-Range", "bytes $start-$end/${video.size}")
            ex.sendResponseHeaders(206, (end - start + 1).toLong())
            ex.responseBody.write(video, start, end - start + 1)
        }

        override fun close() {
            resume.countDown()
            server.stop(0)
            workers.shutdownNow()
        }
    }

    private companion object {
        fun NativePlayerController.onRelease(finished: () -> Unit) {
            val done = CountDownLatch(1)
            val success = AtomicBoolean(false)
            releaseBeforeNavigation(
                onReleased = { success.set(true); done.countDown() },
                onReleaseFailed = { done.countDown() },
            )
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertTrue(success.get())
            finished()
        }

        fun String.readPrefix(): Pair<Int, ByteArray> {
            val call = URI(this).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
            call.connectTimeout = 1_000
            call.readTimeout = 2_000
            call.setRequestProperty("Range", "bytes=0-31")
            return try {
                call.responseCode to call.inputStream.use { it.readNBytes(32) }
            } finally {
                call.disconnect()
            }
        }
    }
}
