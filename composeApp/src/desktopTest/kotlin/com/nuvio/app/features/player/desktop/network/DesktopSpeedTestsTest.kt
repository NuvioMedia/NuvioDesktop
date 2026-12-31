package com.nuvio.app.features.player.desktop.network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DesktopSpeedTestsTest {
    @Test
    fun generalTestUsesOnlyAnonymousLatencyAndBoundedDownload() = runBlocking {
        Origin().use { origin ->
            val caller = Thread.currentThread()
            val reports = mutableListOf<SpeedReport>()
            origin.runner().general {
                assertSame(caller, Thread.currentThread())
                reports += it
            }
            assertEquals(listOf(SpeedStage.LATENCY, SpeedStage.DOWNLOAD, SpeedStage.DONE), reports.map { it.stage })
            assertTrue(reports.last().latencyMs!! > 0)
            assertTrue(reports.last().downloadMbps!! > 0)
            assertNull(reports.last().generalFailure)
            assertEquals(6, origin.seen.count { it.publicBytes == 0L })
            assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 0L, 100_000L, 1_000_000L, 10_000_000L), origin.seen.map { it.publicBytes })
            assertEquals(11_100_000L, origin.seen.sumOf { it.publicBytes!! })
            assertTrue(origin.seen.none { it.hasStreamHeader || it.range != null })
        }
    }

    @Test
    fun generalLatencyUsesMedianAfterUntimedWarmupOnTheSameConnection() = runBlocking {
        val time = AtomicLong(0)
        val reads = AtomicInteger(0)
        val probes = AtomicInteger(0)
        // Virtual delays advance inside each HTTP request; no timer/sleep tolerance needed.
        val durations = listOf(900L, 12L, 10L, 250L, 9L, 11L)
        Origin { exchange, _ ->
            if (exchange.requestURI.query == "bytes=0") {
                time.addAndGet(TimeUnit.MILLISECONDS.toNanos(durations[probes.getAndIncrement()]))
            }
            false
        }.use { origin ->
            val reports = mutableListOf<SpeedReport>()
            origin.runner(latencyNanoTime = { reads.incrementAndGet(); time.get() }).general { reports += it }
            assertEquals(SpeedStage.DONE, reports.last().stage)
            assertEquals(11.0, reports.last().latencyMs)
            assertEquals(10, reads.get()) // One start and end for each of five timed samples.
            val requests = origin.seen.filter { it.publicBytes == 0L }
            assertEquals(durations.size, requests.size)
            assertEquals(1, requests.map { it.port }.distinct().size)
        }
    }

    @Test
    fun generalLatencyDoesNotSubstituteColdConnectionsIfTheServerClosesThem() = runBlocking {
        Origin { exchange, _ ->
            if (exchange.requestURI.query == "bytes=0") exchange.responseHeaders.add("Connection", "close")
            false
        }.use { origin ->
            val reports = mutableListOf<SpeedReport>()
            origin.runner().general { reports += it }
            assertEquals(SpeedStage.DONE, reports.last().stage)
            assertNull(reports.last().latencyMs)
            assertTrue(reports.last().downloadMbps!! > 0)
            val requests = origin.seen.filter { it.publicBytes == 0L }
            assertEquals(6, requests.map { it.port }.distinct().size)
        }
    }

    @Test
    fun generalLatencyDenialAfterWarmupStopsBeforeDownloadOrRetry() = runBlocking {
        val probes = AtomicInteger(0)
        Origin { exchange, _ ->
            if (exchange.requestURI.query == "bytes=0" && probes.incrementAndGet() == 3) {
                exchange.sendResponseHeaders(429, -1)
                true
            } else false
        }.use { origin ->
            val reports = mutableListOf<SpeedReport>()
            origin.runner().general { reports += it }
            assertEquals(SpeedStage.FAILED, reports.last().stage)
            assertNull(reports.last().latencyMs)
            assertNull(reports.last().downloadMbps)
            assertEquals(GeneralSpeedFailure(GeneralSpeedFailureKind.HTTP_STATUS, 429), reports.last().generalFailure)
            assertEquals(listOf(0L, 0L, 0L), origin.seen.map { it.publicBytes })
        }
    }

    @Test
    fun publicEndpointDenialStopsBeforeDownloadingOrRetrying() = runBlocking {
        Origin { exchange, _ ->
            exchange.sendResponseHeaders(403, -1)
            true
        }.use { origin ->
            val reports = mutableListOf<SpeedReport>()
            origin.runner().general { reports += it }
            assertEquals(listOf(SpeedStage.LATENCY, SpeedStage.FAILED), reports.map { it.stage })
            assertNull(reports.last().downloadMbps)
            assertEquals(GeneralSpeedFailure(GeneralSpeedFailureKind.HTTP_STATUS, 403), reports.last().generalFailure)
            assertEquals(0L, origin.seen.single().publicBytes)
        }
    }

    @Test
    fun downloadDenialRetainsLatencyAndNeverEscalatesAfterRefusal() = runBlocking {
        Origin { exchange, _ ->
            if (exchange.requestURI.query != "bytes=100000") false else {
                exchange.sendResponseHeaders(429, -1)
                true
            }
        }.use { origin ->
            val reports = mutableListOf<SpeedReport>()
            origin.runner().general { reports += it }
            assertEquals(listOf(SpeedStage.LATENCY, SpeedStage.DOWNLOAD, SpeedStage.FAILED), reports.map { it.stage })
            assertTrue(reports.last().latencyMs!! > 0)
            assertNull(reports.last().downloadMbps)
            assertEquals(GeneralSpeedFailure(GeneralSpeedFailureKind.HTTP_STATUS, 429), reports.last().generalFailure)
            assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 0L, 100_000L), origin.seen.map { it.publicBytes })
        }
    }

    @Test
    fun denialOfALargerProfileKeepsOnlyTheCompletedMeasurement() = runBlocking {
        Origin { exchange, _ ->
            if (exchange.requestURI.query != "bytes=10000000") false else {
                exchange.sendResponseHeaders(403, -1)
                true
            }
        }.use { origin ->
            val reports = mutableListOf<SpeedReport>()
            origin.runner().general { reports += it }
            assertEquals(SpeedStage.DONE, reports.last().stage)
            assertTrue(reports.last().downloadMbps!! > 0)
            assertEquals(GeneralSpeedFailure(GeneralSpeedFailureKind.HTTP_STATUS, 403), reports.last().generalFailure)
            assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 0L, 100_000L, 1_000_000L, 10_000_000L), origin.seen.map { it.publicBytes })
        }
    }

    @Test
    fun largerProfileTimeoutAlsoPreservesCompleteEstimate() = runBlocking {
        val release = CountDownLatch(1)
        Origin(timeoutMs = 500) { exchange, _ ->
            if (exchange.requestURI.query != "bytes=10000000") false else {
                exchange.sendResponseHeaders(200, 10_000_000)
                exchange.responseBody.flush()
                try { release.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
                true
            }
        }.use { origin ->
            try {
                val reports = mutableListOf<SpeedReport>()
                origin.runner().general { reports += it }
                assertEquals(SpeedStage.DONE, reports.last().stage)
                assertTrue(reports.last().downloadMbps!! > 0)
                assertEquals(GeneralSpeedFailure(GeneralSpeedFailureKind.TIMEOUT), reports.last().generalFailure)
                assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 0L, 100_000L, 1_000_000L, 10_000_000L), origin.seen.map { it.publicBytes })
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun truncatedFirstMeasurementDoesNotReportOrEscalate() = runBlocking {
        Origin { exchange, _ ->
            if (exchange.requestURI.query != "bytes=1000000") false else {
                exchange.sendResponseHeaders(200, 1_000_000L)
                exchange.responseBody.write(block)
                true
            }
        }.use { origin ->
            val reports = mutableListOf<SpeedReport>()
            origin.runner().general { reports += it }
            assertEquals(SpeedStage.FAILED, reports.last().stage)
            assertTrue(reports.last().latencyMs!! > 0)
            assertNull(reports.last().downloadMbps)
            assertEquals(GeneralSpeedFailure(GeneralSpeedFailureKind.INVALID_RESPONSE), reports.last().generalFailure)
            assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 0L, 100_000L, 1_000_000L), origin.seen.map { it.publicBytes })
        }
    }

    @Test
    fun baselineAndAllFourModesReallyOpenDistinctConcurrentFullSizeRanges() = runBlocking {
        val gates = listOf(4, 8, 16).associateWith { CountDownLatch(it) }
        val timedOut = AtomicBoolean()
        Origin { _, count ->
            gates[count]?.let { gate ->
                gate.countDown()
                if (!gate.await(4, TimeUnit.SECONDS)) timedOut.set(true)
            }
            false
        }.use { origin ->
            val reports = origin.testStream()
            val result = reports.last()
            assertEquals(SpeedStage.DONE, result.stage)
            assertFalse(timedOut.get())
            assertEquals(listOf(1, 4, 8, 16), reports.mapNotNull { it.testingConnections })
            assertEquals(listOf(1, 1, 4, 8, 16), result.samples.map { it.connections })
            assertEquals(listOf(null, 16384, 16384, 16384, 16384), result.samples.map { it.chunkKiB })
            assertTrue(result.samples.all { it.mbps?.let { rate -> rate > 0 && rate.isFinite() } == true })
            assertEquals(FILE_BYTES * 8.0 / 120_000_000, result.averageBitrateMbps!!, 0.000001)
            assertTrue(origin.seen.all { it.hasStreamHeader && it.publicBytes == null })
            assertNull(origin.seen.first().range)
            assertEquals(2, origin.seen.count { it.mode == 0 }) // Plain GET and one small probe.
            for (count in listOf(1, 4, 8, 16)) {
                val batch = origin.seen.filter { it.mode == count }
                assertEquals(count, batch.map { it.port }.distinct().size)
                val expected = List(count) { i -> i * CHUNK until (i + 1) * CHUNK }
                assertEquals(expected, batch.map { it.range!! }.sortedBy { it.first })
            }
            assertFalse(reports.toString().contains("fixture-secret"))
        }
    }

    @Test
    fun shortFileSkipsModesItCannotFillRatherThanInventingNumbers() = runBlocking {
        Origin(size = CHUNK).use { origin ->
            val reports = origin.testStream()
            assertEquals(SpeedStage.DONE, reports.last().stage)
            assertEquals(listOf(1), reports.mapNotNull { it.testingConnections })
            assertEquals(listOf(true, true, false, false, false), reports.last().samples.map { it.mbps != null })
        }
    }

    @Test
    fun singleConnectionRequestsSuccessiveFullChunksEvenWithoutContentLength() = runBlocking {
        Origin(size = 2 * CHUNK, limit = 4 * CHUNK, chunkedRanges = true).use { origin ->
            val result = origin.testStream().last()
            assertEquals(SpeedStage.DONE, result.stage)
            assertEquals(
                listOf(0L until CHUNK, CHUNK until (2 * CHUNK)),
                origin.seen.filter { it.mode == 1 }.map { it.range },
            )
            assertTrue(result.samples[1].mbps!! > 0)
        }
    }

    @Test
    fun tinyVideoRejectedBeforeRangeRequests() = runBlocking {
        Origin(size = 1024).use { origin ->
            val result = origin.testStream().last()
            assertEquals(SpeedStage.UNSUPPORTED, result.stage)
            assertTrue(result.samples.isEmpty())
            assertEquals(1, origin.seen.size)
        }
    }

    @Test
    fun ignoredRangesKeepTheNormalReadingButDoNotStartParallelPasses() = runBlocking {
        Origin { exchange, _ ->
            if (exchange.requestHeaders.getFirst("Range") == null) false else {
                exchange.sendResponseHeaders(200, -1)
                true
            }
        }.use { origin ->
            val result = origin.testStream().last()
            assertEquals(SpeedStage.UNSUPPORTED, result.stage)
            assertTrue(result.samples.single().mbps!! > 0)
            assertEquals(2, origin.seen.size)
        }
    }

    @Test
    fun rateLimitEndsTheTestWithoutRetryingOrEscalating() = runBlocking {
        Origin { exchange, mode ->
            if (mode == 0) false else {
                exchange.responseHeaders.add("Retry-After", "90")
                exchange.sendResponseHeaders(429, -1)
                true
            }
        }.use { origin ->
            val result = origin.testStream().last()
            assertEquals(SpeedStage.FAILED, result.stage)
            assertEquals(listOf(0, 0, 1), origin.seen.map { it.mode })
            assertTrue(result.samples.single().mbps!! > 0)
            assertNull(result.testingConnections)
        }
    }

    @Test
    fun changedStreamIsNotProbedAndNoOldResultsRemain() = runBlocking {
        Origin().use { origin ->
            var current: PlayedStream? = origin.stream
            val reports = mutableListOf<SpeedReport>()
            val runner = origin.runner { current }
            runner.lastStream { report ->
                reports += report
                if (report.samples.isNotEmpty()) current = null
            }
            assertEquals(SpeedReport(SpeedStage.NO_STREAM), reports.last())
            runner.lastStream { reports += it }
            assertEquals(SpeedReport(SpeedStage.NO_STREAM), reports.last())
            assertEquals(1, origin.seen.size)
        }
    }

    @Test
    fun cancellationClosesAStalledResponseWithoutWaitingForTheTimeLimit() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        Origin { exchange, _ ->
            exchange.responseHeaders.add("Content-Type", "video/mp4")
            exchange.sendResponseHeaders(200, FILE_BYTES)
            exchange.responseBody.write(block)
            exchange.responseBody.flush()
            started.complete(Unit)
            release.await(10, TimeUnit.SECONDS)
            true
        }.use { origin ->
            val reports = mutableListOf<SpeedReport>()
            val test = launch { origin.runner().lastStream { reports += it } }
            try {
                withTimeout(3_000) {
                    started.await()
                    test.cancelAndJoin()
                }
                assertTrue(test.isCancelled)
                assertEquals(listOf(SpeedStage.BASELINE), reports.map { it.stage })
                assertEquals(1, origin.seen.size)
            } finally {
                release.countDown()
            }
        }
    }

    private data class Seen(
        val mode: Int,
        val port: Int,
        val range: LongRange?,
        val publicBytes: Long?,
        val hasStreamHeader: Boolean,
    )

    /** A virtual file: write only the lane's read budget, never allocate the advertised file. */
    private class Origin(
        private val size: Long = FILE_BYTES,
        private val limit: Long = BUDGET,
        private val chunkedRanges: Boolean = false,
        private val timeoutMs: Int = 8_000,
        private val respond: (HttpExchange, Int) -> Boolean = { _, _ -> false },
    ) : Closeable {
        val seen = ConcurrentLinkedQueue<Seen>()
        val mode = AtomicInteger(0)
        private val workers = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = workers
            createContext("/") { exchange ->
                try {
                    serve(exchange)
                } catch (_: IOException) {
                    // A capped or cancelled read deliberately closes a partial response.
                } finally {
                    exchange.close()
                }
            }
            start()
        }
        private val base = "http://127.0.0.1:${server.address.port}"
        val stream = PlayedStream(
            NetworkSource.parse("$base/movie.mp4?ticket=fixture-secret", mapOf("X-Playback-Key" to "fixture-secret"))!!,
            120_000L,
        )

        fun runner(
            latencyNanoTime: () -> Long = System::nanoTime,
            current: () -> PlayedStream? = { stream },
        ) = DesktopSpeedTests.Runner(
            newCalls = { NetworkCalls(allowLoopback = true, timeoutMs = timeoutMs, latencyNanoTime = latencyNanoTime) },
            downloadEndpoint = "$base/__down",
            current = current,
            byteLimit = limit,
            generalMinSampleNs = Long.MAX_VALUE,
        )

        suspend fun testStream(): List<SpeedReport> {
            val reports = mutableListOf<SpeedReport>()
            val caller = Thread.currentThread()
            runner().lastStream {
                assertSame(caller, Thread.currentThread())
                mode.set(it.testingConnections ?: 0)
                reports += it
            }
            return reports
        }

        private fun serve(exchange: HttpExchange) {
            val count = mode.get()
            val publicBytes = if (exchange.requestURI.path == "/__down") {
                exchange.requestURI.query.removePrefix("bytes=").toLong()
            } else null
            val range = exchange.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.let {
                it.substringBefore("-").toLong()..it.substringAfter("-").toLong()
            }
            seen += Seen(
                count, exchange.remoteAddress.port, range, publicBytes,
                exchange.requestHeaders.getFirst("X-Playback-Key") == "fixture-secret",
            )
            if (respond(exchange, count)) return
            val length = publicBytes ?: range?.let { it.last - it.first + 1 } ?: size
            exchange.responseHeaders.apply {
                add("Content-Type", if (publicBytes == null) "video/mp4" else "application/octet-stream")
                add("Accept-Ranges", "bytes")
                add("ETag", "\"test-file\"")
                if (range != null) add("Content-Range", "bytes ${range.first}-${range.last}/${this@Origin.size}")
            }
            val advertised = when {
                length == 0L -> -1L
                chunkedRanges && range != null -> 0L
                else -> length
            }
            exchange.sendResponseHeaders(if (range == null) 200 else 206, advertised)
            var remaining = minOf(length, limit / maxOf(1, count))
            while (remaining > 0) {
                val written = minOf(block.size.toLong(), remaining).toInt()
                exchange.responseBody.write(block, 0, written)
                remaining -= written
            }
            exchange.responseBody.flush()
        }

        override fun close() {
            server.stop(0)
            workers.shutdownNow()
        }
    }

    private companion object {
        const val CHUNK = 16L * 1024 * 1024
        const val BUDGET = CHUNK
        const val FILE_BYTES = 16 * CHUNK
        val block = ByteArray(64 * 1024).apply {
            this[3] = 24
            "ftypisom".encodeToByteArray().copyInto(this, 4)
        }
    }
}
