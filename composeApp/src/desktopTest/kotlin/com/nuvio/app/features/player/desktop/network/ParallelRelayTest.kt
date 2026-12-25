package com.nuvio.app.features.player.desktop.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParallelRelayTest {
    private val config = NetworkOptions(custom = true, parallel = true, connections = 4, chunkKiB = 256)
    private val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).retryOnConnectionFailure(false)
        .callTimeout(10, TimeUnit.SECONDS).build()

    private fun request(uri: String, range: String? = null, method: String = "GET", headers: Map<String, String> = emptyMap()): Response {
        val request = Request.Builder().url(uri).method(method, null).apply {
            range?.let { header("Range", it) }
            headers.forEach { (key, value) -> header(key, value) }
        }.build()
        return http.newCall(request).execute()
    }

    private fun LocalVideoServer.playback(
        options: NetworkOptions = config,
        owner: () -> Boolean = { true },
        fail: () -> Unit = { error("Unexpected fallback") },
    ) = NetworkPlayback(
        source(mapOf("X-Synthetic" to "fixture")), options, StreamMemory(), owner,
        { NetworkCalls(allowLoopback = true, timeoutMs = it) }, fail,
    )

    @Test
    fun rangeSyntaxIsBoundedToOneValidInterval() {
        assertEquals(0L..999L, requestedBytes(null, 1000))
        assertEquals(0L..0L, requestedBytes("bytes=0-0", 1000))
        assertEquals(800L..999L, requestedBytes("bytes=800-", 1000))
        assertEquals(999L..999L, requestedBytes("bytes=999-12345", 1000))
        assertEquals(980L..999L, requestedBytes("bytes=-20", 1000))
        assertEquals(0L..999L, requestedBytes("bytes=-5000", 1000))
        listOf("", "bytes=-0", "bytes=-", "bytes=0-1,2-3", "bytes=5-3", "bytes=1000-",
            "bytes=99999999999999999999999-", "items=0-3").forEach { assertNull(requestedBytes(it, 1000)) }
    }

    @Test
    fun noProbeWhenDisabledOrSessionChangedAndNormalFallbackForIgnoredRange() {
        LocalVideoServer { request -> request.media(status = 200) }.use { server ->
            listOf(NetworkOptions(), config.copy(custom = false), config.copy(parallel = false)).forEach { options ->
                server.playback(options).use { assertNull(it.prepare()) }
            }
            server.playback(owner = { false }).use { assertNull(it.prepare()) }
            assertTrue(server.calls.isEmpty())
            server.playback().use {
                assertNull(it.prepare())
                assertFalse(it.usingRelay)
            }
            assertEquals(listOf(FIRST_PROBE), server.calls.toList())
        }
    }

    @Test
    fun aPreviousSessionCannotReuseTheLocalCapability() {
        var current = true
        LocalVideoServer().use { server ->
            server.playback(owner = { current }).use { player ->
                val uri = assertNotNull(player.prepare())
                current = false
                request(uri).use { assertEquals(404, it.code) }
                assertEquals(listOf(FIRST_PROBE), server.calls.toList())
            }
        }
    }

    @Test
    fun concurrentTcpReadsProduceExactlyTheOriginalBytesEvenWhenOutOfOrder() {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val ports = ConcurrentHashMap.newKeySet<Int>()
        val firstWindow = CountDownLatch(4)
        LocalVideoServer { request ->
            assertEquals("fixture", request.requestHeaders.getFirst("X-Synthetic"))
            val range = request.requestHeaders.getFirst("Range")
            if (range == FIRST_PROBE) {
                request.media()
            } else {
                val n = active.incrementAndGet()
                try {
                    maximum.accumulateAndGet(n, ::maxOf)
                    ports.add(request.remoteAddress.port)
                    firstWindow.countDown()
                    assertTrue(firstWindow.await(4, TimeUnit.SECONDS))
                    if (range == "bytes=0-262143") Thread.sleep(80)
                    request.media(chunked = true)
                } finally {
                    active.decrementAndGet()
                }
            }
        }.use { server ->
            server.playback().use { player ->
                val uri = assertNotNull(player.prepare())
                assertTrue(player.usingRelay)
                request(uri).use {
                    assertEquals(200, it.code)
                    assertEquals("bytes", it.header("Accept-Ranges"))
                    assertEquals(FIXTURE_BYTES.toLong(), it.body!!.contentLength())
                    assertContentEquals(sample(0, FIXTURE_BYTES), it.body!!.bytes())
                }
                assertEquals(4, maximum.get())
                assertTrue(ports.size >= 4)
                val blocks = server.calls.filterNot { it == FIRST_PROBE }
                assertEquals(13, blocks.distinct().size)
                assertEquals(13, blocks.size)
            }
        }
    }

    @Test
    fun headSeeksSuffixAndRejectedCapabilitiesDoNotLeakOrStartUnusedTransfers() {
        LocalVideoServer().use { server ->
            val relay = server.playback()
            val uri = relay.use { player ->
                val uri = assertNotNull(player.prepare())
                assertFalse(uri.contains("fixture"))
                request(uri, method = "HEAD").use {
                    assertEquals(200, it.code)
                    assertEquals(FIXTURE_BYTES.toString(), it.header("Content-Length"))
                    assertNull(it.header("ETag"))
                }
                request(uri + "?redirect=yes").use { assertEquals(404, it.code) }
                request(uri.substringBeforeLast('/') + "/different").use { assertEquals(404, it.code) }
                request(uri, headers = mapOf("Host" to "other.example")).use { assertEquals(404, it.code) }
                request(uri, headers = mapOf("Origin" to "https://other.example")).use { assertEquals(404, it.code) }
                request(uri, "bytes=0-1,3-4").use { assertEquals(416, it.code) }
                request(uri, "bytes=$FIXTURE_BYTES-").use {
                    assertEquals(416, it.code)
                    assertEquals("bytes */$FIXTURE_BYTES", it.header("Content-Range"))
                }
                assertEquals(listOf(FIRST_PROBE), server.calls.toList())
                request(uri, "bytes=123-819222").use {
                    assertEquals(206, it.code)
                    assertEquals("bytes 123-819222/$FIXTURE_BYTES", it.header("Content-Range"))
                    assertContentEquals(sample(123, 819100), it.body!!.bytes())
                }
                request(uri, "bytes=-500").use {
                    assertContentEquals(sample(FIXTURE_BYTES - 500L, 500), it.body!!.bytes())
                }
                request(uri, "bytes=19-19").use { assertContentEquals(sample(19, 1), it.body!!.bytes()) }
                uri
            }
            assertFalse(relay.usingRelay)
            assertTrue(runCatching { request(uri).close() }.isFailure)
        }
    }

    @Test
    fun seekInterruptsStalledReadWithoutTriggeringFallback() {
        val waiting = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val fallbacks = AtomicInteger()
        LocalVideoServer { request ->
            if (request.requestHeaders.getFirst("Range") == "bytes=0-262143") {
                waiting.countDown()
                unblock.await(6, TimeUnit.SECONDS)
            }
            request.media()
        }.use { server ->
            server.playback { fallbacks.incrementAndGet() }.use { player ->
                val uri = assertNotNull(player.prepare())
                val previous = FutureTask {
                    runCatching { request(uri).use { it.body!!.bytes() } }.isFailure
                }
                thread(isDaemon = true) { previous.run() }
                try {
                    assertTrue(waiting.await(3, TimeUnit.SECONDS))
                    request(uri, "bytes=2000000-2000450").use {
                        assertContentEquals(sample(2000000, 451), it.body!!.bytes())
                    }
                    assertTrue(previous.get(2, TimeUnit.SECONDS))
                    assertEquals(0, fallbacks.get())
                } finally {
                    unblock.countDown()
                }
            }
        }
    }

    @Test
    fun failureAfterProbeAsksForDirectPlaybackExactlyOnce() {
        listOf("version", "denied", "short").forEach { failure ->
            val fallbacks = AtomicInteger()
            LocalVideoServer { request ->
                if (request.requestHeaders.getFirst("Range") == FIRST_PROBE) request.media()
                else when (failure) {
                    "version" -> request.media(etag = "\"v2\"")
                    "denied" -> request.sendResponseHeaders(429, -1)
                    else -> request.media(chunked = true, transform = { p, n -> sample(p, n - 1) })
                }
            }.use { server ->
                server.playback { fallbacks.incrementAndGet() }.use { player ->
                    val uri = assertNotNull(player.prepare())
                    assertTrue(runCatching { request(uri).use { it.body!!.bytes() } }.isFailure)
                    assertEquals(1, fallbacks.get())
                    request(uri).use { assertEquals(503, it.code) }
                    assertEquals(1, fallbacks.get())
                }
            }
        }
    }

    @Test
    fun cancellingASlowProbeNeverStartsTheRelay() {
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        LocalVideoServer { request ->
            entered.countDown()
            unblock.await(5, TimeUnit.SECONDS)
            request.media()
        }.use { server ->
            val player = server.playback()
            val launch = FutureTask { player.prepare() }
            thread(isDaemon = true) { launch.run() }
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS))
                player.close()
                assertNull(launch.get(2, TimeUnit.SECONDS))
                assertFalse(player.usingRelay)
            } finally {
                unblock.countDown()
            }
        }
    }

    @Test
    fun maximumConfigurationNeverAllocatesTheEntirePrefetchWindow() {
        for (connections in 2..16) {
            for (size in NetworkOptions.chunksKiB) {
                val options = config.copy(extended = true, connections = connections, chunkKiB = size)
                val reserved = options.pagesPerConnection().toLong() * PAGE_BYTES * connections
                assertTrue(reserved <= BUFFER_BYTES)
                assertTrue(reserved <= size * 1024L * connections)
            }
        }
        val high = config.copy(extended = true, connections = 16, chunkKiB = 128 * 1024)
        val started = CountDownLatch(16)
        LocalVideoServer { request ->
            if (request.requestHeaders.getFirst("Range") != FIRST_PROBE) {
                started.countDown()
                assertTrue(started.await(5, TimeUnit.SECONDS))
            }
            request.media(total = 3L * 1024 * 1024 * 1024)
        }.use { server ->
            server.playback(high).use { player ->
                val uri = assertNotNull(player.prepare())
                request(uri).use {
                    val bytes = it.body!!.byteStream().readNBytes(65_537)
                    assertContentEquals(sample(0, 65_537), bytes)
                }
                assertEquals(0L, started.count)
                assertEquals(17, server.calls.size)
            }
        }
    }
}
