package com.nuvio.app.features.player.desktop

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SegmentedStreamProxyTest {

    private var mockServer: com.sun.net.httpserver.HttpServer? = null
    private var session: SegmentedStreamSession? = null
    private val client = HttpClient.newHttpClient()

    @AfterTest
    fun tearDown() {
        runCatching { session?.close() }
        runCatching { mockServer?.stop(0) }
        runCatching { client.shutdownNow() }
    }

    @Test
    fun candidateDetectionCoversRealDebridAndTorrentioResolvers() {
        assertTrue(SegmentedStreamProxy.isCandidate("https://mum1-4.download.real-debrid.com/d/ABC/file.mp4"))
        assertTrue(SegmentedStreamProxy.isCandidate("https://torrentio.strem.fun/resolve/realdebrid/KEY/HASH/null/4/file.mp4"))
        assertEquals(false, SegmentedStreamProxy.isCandidate("https://example.com/file.mp4"))
        assertEquals(false, SegmentedStreamProxy.isCandidate("http://127.0.0.1:21341/"))
        assertEquals(false, SegmentedStreamProxy.isCandidate("file:///C:/video.mkv"))
    }

    @Test
    fun originHeaderFilterDropsHopByHopAndRange() {
        val forwarded = SegmentedStreamProxy.forwardableOriginHeaders(
            mapOf(
                "User-Agent" to "nuvio",
                "Range" to "bytes=0-1",
                "Host" to "example.com",
                "Referer" to "https://example.com/",
            ),
        )
        assertEquals("nuvio", forwarded["User-Agent"])
        assertEquals("https://example.com/", forwarded["Referer"])
        assertEquals(null, forwarded["Range"])
        assertEquals(null, forwarded["Host"])
    }

    @Test
    fun sequentialRangeReadsReassembleTheOriginBytes() {
        val (server, _) = startMockOrigin(totalBytes = 24L * 1024 * 1024, maxConcurrent = AtomicInteger(0))
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        session = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, 24L * 1024 * 1024, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )

        val slice = readThrough(session!!, start = 1000, length = 200_000)
        assertEquals(200_000, slice.size)
        verifyPattern(slice, 1000)
    }

    @Test
    fun seekRequestIsServedFromAFreshWindow() {
        val (server, _) = startMockOrigin(totalBytes = 24L * 1024 * 1024, maxConcurrent = AtomicInteger(0))
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        session = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, 24L * 1024 * 1024, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )

        val first = readThrough(session!!, start = 0, length = 300_000)
        verifyPattern(first, 0)

        // A seek far outside the first segment must still reassemble correctly.
        val seekStart = 20L * 1024 * 1024 + 17
        val second = readThrough(session!!, start = seekStart, length = 150_000)
        assertEquals(150_000, second.size)
        verifyPattern(second, seekStart)
    }

    @Test
    fun eofRangeRequestClampsToTotalBytesWithoutOverrun() {
        val total = 10L * 1024 * 1024 + 1234
        val sawOutOfBounds = AtomicBoolean(false)
        val (server, _) = startMockOrigin(
            totalBytes = total,
            maxConcurrent = AtomicInteger(0),
            onRangeRequested = { _, requestedEnd ->
                if (requestedEnd != null && requestedEnd >= total) {
                    sawOutOfBounds.set(true)
                }
            },
        )
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        session = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, total, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )

        // Mimics mpv seeking near EOF to read MP4 moov / MKV Cues.
        val eofStart = total - 4096
        val tail = readThrough(session!!, start = eofStart, length = 4096)
        assertEquals(4096, tail.size)
        verifyPattern(tail, eofStart)
        assertFalse(sawOutOfBounds.get(), "proxy requested a byte range past EOF")
    }

    @Test
    fun headRequestDoesNotSpawnOriginFetches() {
        val originHits = AtomicInteger(0)
        val (server, _) = startMockOrigin(
            totalBytes = 16L * 1024 * 1024,
            maxConcurrent = AtomicInteger(0),
            onRangeRequested = { _, _ -> originHits.incrementAndGet() },
        )
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        session = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, 16L * 1024 * 1024, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )

        val request = HttpRequest.newBuilder(URI("${session!!.localUrl}file.bin"))
            .header("Range", "bytes=0-")
            .method("HEAD", HttpRequest.BodyPublishers.noBody())
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.discarding())
        assertEquals(206, response.statusCode())
        assertEquals("bytes", response.headers().firstValue("Accept-Ranges").orElse(""))
        assertEquals(0, originHits.get(), "HEAD should not trigger origin segment fetches")
    }

    @Test
    fun repeatedAbruptSeeksDoNotDeadlockFetchWorkers() {
        val total = 96L * 1024 * 1024
        val (server, _) = startMockOrigin(
            totalBytes = total,
            maxConcurrent = AtomicInteger(0),
            perResponseDelayMs = 20,
        )
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        session = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, total, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )

        // Open open-ended ranges (causing workers to prefetch ahead) and drop them early
        // more times than SEGMENT_WORKERS to verify cancellation frees all worker threads.
        repeat(8) { round ->
            val start = round * 8L * 1024 * 1024
            val req = HttpRequest.newBuilder(URI("${session!!.localUrl}file.bin"))
                .header("Range", "bytes=$start-")
                .GET()
                .build()
            val resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream())
            assertEquals(206, resp.statusCode())
            resp.body().use { input ->
                val sample = ByteArray(16 * 1024)
                var readTotal = 0
                while (readTotal < sample.size) {
                    val n = input.read(sample, readTotal, sample.size - readTotal)
                    if (n < 0) break
                    readTotal += n
                }
                assertEquals(sample.size, readTotal)
                verifyPattern(sample, start)
            }
        }

        val finalStart = 80L * 1024 * 1024 + 55
        val finalSlice = readThrough(session!!, start = finalStart, length = 128 * 1024)
        assertEquals(128 * 1024, finalSlice.size)
        verifyPattern(finalSlice, finalStart)
    }

    @Test
    fun concurrentRequestsDoNotCorruptOrStealSegments() {
        val total = 32L * 1024 * 1024
        val (server, _) = startMockOrigin(
            totalBytes = total,
            maxConcurrent = AtomicInteger(0),
            perResponseDelayMs = 30,
        )
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        session = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, total, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )

        val pool = Executors.newFixedThreadPool(2)
        try {
            val f1 = pool.submit(Callable { readThrough(session!!, start = 0, length = 10L * 1024 * 1024) })
            val f2 = pool.submit(Callable { readThrough(session!!, start = 1024, length = 10L * 1024 * 1024) })
            val d1 = f1.get(15, TimeUnit.SECONDS)
            val d2 = f2.get(15, TimeUnit.SECONDS)
            assertEquals(10 * 1024 * 1024, d1.size)
            assertEquals(10 * 1024 * 1024, d2.size)
            verifyPattern(d1, 0)
            verifyPattern(d2, 1024)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun originSegmentFailureFailsPromptlyInsteadOfStalling() {
        val total = 32L * 1024 * 1024
        val (server, _) = startMockOrigin(
            totalBytes = total,
            maxConcurrent = AtomicInteger(0),
            failAtStartOffset = 8L * 1024 * 1024,
        )
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        session = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, total, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )

        val t0 = System.nanoTime()
        val failed = runCatching {
            readThrough(session!!, start = 0, length = 16L * 1024 * 1024)
        }.isFailure
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue(failed, "expected read to fail when origin returns 500 for segment 1")
        assertTrue(elapsedMs < 10_000, "expected prompt failure, took ${elapsedMs}ms")
    }

    @Test
    fun resolveOriginRejects200WithoutBufferingEntireBody() {
        val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddressHolder("127.0.0.1", 0), 0)
        server.createContext("/huge") { exchange ->
            // Simulate an origin that ignores Range: bytes=0-0 and sends 200 OK with a 2 GiB body.
            exchange.sendResponseHeaders(200, 2L * 1024 * 1024 * 1024)
            runCatching {
                val chunk = ByteArray(64 * 1024)
                repeat(1024) { exchange.responseBody.write(chunk) }
            }
            runCatching { exchange.responseBody.close() }
        }
        server.executor = Executors.newCachedThreadPool()
        server.start()
        mockServer = server

        val resolved = SegmentedStreamProxy.resolveOrigin(
            client = client,
            sourceUrl = "http://127.0.0.1:${server.address.port}/huge",
            headers = emptyMap(),
        )
        assertNull(resolved)
    }

    @Test
    fun originIsFetchedWithParallelConnections() {
        val maxConcurrent = AtomicInteger(0)
        val (server, _) = startMockOrigin(
            totalBytes = 48L * 1024 * 1024,
            maxConcurrent = maxConcurrent,
            perResponseDelayMs = 120,
        )
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        session = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, 48L * 1024 * 1024, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )

        val data = readThrough(session!!, start = 0, length = 48L * 1024 * 1024)
        assertEquals(48L * 1024 * 1024, data.size.toLong())
        verifyPattern(data, 0)
        assertTrue(
            maxConcurrent.get() >= 2,
            "expected parallel origin fetches, saw max=${maxConcurrent.get()}",
        )
    }

    @Test
    fun closeStopsTheLoopbackServer() {
        val (server, _) = startMockOrigin(totalBytes = 8L * 1024 * 1024, maxConcurrent = AtomicInteger(0))
        mockServer = server
        val originUrl = "http://127.0.0.1:${server.address.port}/file.bin"
        val newSession = SegmentedStreamSession(
            originalUrl = originUrl,
            origin = SegmentedStreamProxy.ResolvedOrigin(originUrl, 8L * 1024 * 1024, "video/mp4"),
            originHeaders = emptyMap(),
            client = HttpClient.newHttpClient(),
        )
        newSession.close()

        val status = runCatching {
            val request = HttpRequest.newBuilder(URI("${newSession.localUrl}file.bin"))
                .header("Range", "bytes=0-99")
                .GET()
                .build()
            client.send(request, HttpResponse.BodyHandlers.ofByteArray()).statusCode()
        }.getOrDefault(-1)
        assertTrue(status == 503 || status == -1, "expected closed proxy to refuse serving, got $status")
    }

    // ------------------------------------------------------------------ helpers

    /** Deterministic origin payload: byte at offset i is (i % 251). */
    private fun byteAt(offset: Long): Int = (offset % 251L).toInt()

    private fun verifyPattern(data: ByteArray, startOffset: Long) {
        // Spot-check rather than walking every byte.
        for (probe in listOf(0L, 1L, 7L, 999L, data.size / 3L, data.size - 1L)) {
            val offset = startOffset + probe
            assertEquals(
                byteAt(offset),
                data[probe.toInt()].toInt() and 0xFF,
                "payload mismatch at offset $offset",
            )
        }
    }

    private fun readThrough(session: SegmentedStreamSession, start: Long, length: Long): ByteArray {
        val request = HttpRequest.newBuilder(URI("${session.localUrl}file.bin"))
            .header("Range", "bytes=$start-${start + length - 1}")
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
        assertEquals(206, response.statusCode())
        val contentRange = response.headers().firstValue("Content-Range").orElse("")
        assertTrue(contentRange.startsWith("bytes $start-"), "unexpected Content-Range: $contentRange")
        return response.body()
    }

    /**
     * A loopback origin with byte-range support that mimics Real-Debrid: every range request
     * counts toward [maxConcurrent] and can be slowed with [perResponseDelayMs] so the proxy's
     * parallel connections overlap in time.
     */
    private fun startMockOrigin(
        totalBytes: Long,
        maxConcurrent: AtomicInteger,
        perResponseDelayMs: Long = 0,
        failAtStartOffset: Long? = null,
        onRangeRequested: ((Long, Long?) -> Unit)? = null,
    ): Pair<com.sun.net.httpserver.HttpServer, Int> {
        val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddressHolder("127.0.0.1", 0), 0)
        val inFlight = AtomicInteger(0)
        server.createContext("/file.bin") { exchange ->
            val concurrent = inFlight.incrementAndGet()
            maxConcurrent.updateAndGet { current -> current.coerceAtLeast(concurrent) }
            try {
                val range = exchange.requestHeaders.getFirst("Range") ?: "bytes=0-"
                val match = Regex("^bytes=(\\d+)-(\\d*)$").find(range)!!
                val start = match.groupValues[1].toLong()
                val requestedEnd = match.groupValues[2].takeIf { it.isNotEmpty() }?.toLongOrNull()
                onRangeRequested?.invoke(start, requestedEnd)
                if (failAtStartOffset != null && start == failAtStartOffset) {
                    exchange.sendResponseHeaders(500, -1)
                    return@createContext
                }
                val endInclusive = (requestedEnd ?: (totalBytes - 1)).coerceAtMost(totalBytes - 1)
                val length = endInclusive - start + 1
                if (perResponseDelayMs > 0) Thread.sleep(perResponseDelayMs)
                exchange.responseHeaders.set("Content-Range", "bytes $start-$endInclusive/$totalBytes")
                exchange.responseHeaders.set("Accept-Ranges", "bytes")
                exchange.sendResponseHeaders(206, length)
                val output = exchange.responseBody
                var offset = start
                val buffer = ByteArray(64 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val take = buffer.size.toLong().coerceAtMost(remaining).toInt()
                    for (index in 0 until take) {
                        buffer[index] = byteAt(offset + index).toByte()
                    }
                    output.write(buffer, 0, take)
                    offset += take
                    remaining -= take
                }
                output.close()
            } catch (_: Exception) {
                // Client disconnected early (e.g. seek test).
            } finally {
                inFlight.decrementAndGet()
            }
        }
        server.executor = Executors.newFixedThreadPool(16)
        server.start()
        return server to server.address.port
    }
}

/** Local alias to keep the java.net import surface small in this file. */
private typealias InetSocketAddressHolder = java.net.InetSocketAddress
