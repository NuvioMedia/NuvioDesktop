package com.nuvio.app.features.player.desktop.network

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response

/** Explicit, read-only diagnostics. Only numeric results cross back to the settings UI. */
internal object DesktopSpeedTests {
    private const val MAX_BYTES = 64L * 1024 * 1024
    private const val WARMUP_BYTES = 8L * 1024 * 1024
    private const val WARMUP_NS = 750_000_000L
    private const val PASS_MS = 8_000L
    private const val GENERAL_LATENCY_ATTEMPTS = 5
    private const val GENERAL_MIN_LATENCY_SAMPLES = 3
    private const val GENERAL_WARMUP_BYTES = 100_000L
    private val generalSamples = listOf(1_000_000L, 10_000_000L)
    private const val GENERAL_MIN_SAMPLE_NS = 250_000_000L
    private val chunkBytes = SpeedReport.chunkKiB * 1024L

    private val live = Runner(
        newCalls = { NetworkCalls() },
        downloadEndpoint = "https://speed.cloudflare.com/__down",
        current = LastPlayedStream::current,
    )

    fun canTestStream(): Boolean = LastPlayedStream.current() != null
    suspend fun general(update: (SpeedReport) -> Unit) = live.general(update)
    suspend fun lastStream(update: (SpeedReport) -> Unit) = live.lastStream(update)

    internal class Runner(
        private val newCalls: () -> NetworkCalls,
        private val downloadEndpoint: String,
        private val current: () -> PlayedStream?,
        private val byteLimit: Long = MAX_BYTES,
        private val generalMinSampleNs: Long = GENERAL_MIN_SAMPLE_NS,
    ) {
        init {
            require(byteLimit in chunkBytes..MAX_BYTES)
        }

        suspend fun general(update: (SpeedReport) -> Unit) {
            // Never reuse a playback source, cookie, URL parameter or header for the public test.
            fun target(bytes: Long) = NetworkSource.parse("$downloadEndpoint?bytes=$bytes") ?: throw IOException()
            var report = SpeedReport(SpeedStage.LATENCY)
            update(report)
            try {
                val ping = target(0)
                // Warm the connection without taking a timing measurement. A cold reconnect
                // is not a valid sample, but its connection can warm the next request.
                val samples = bounded {
                    var previous = timeEmptyGet(ping, timed = false)
                    buildList {
                        repeat(GENERAL_LATENCY_ATTEMPTS) {
                            val current = timeEmptyGet(ping)
                            if (current.reused(previous)) current.elapsedNs?.let { add(it) }
                            previous = current
                        }
                    }.sorted()
                }
                val latency = if (samples.size < GENERAL_MIN_LATENCY_SAMPLES) null
                else (samples[(samples.size - 1) / 2].toDouble() + samples[samples.size / 2]) / 2_000_000.0
                report = SpeedReport(SpeedStage.DOWNLOAD, latencyMs = latency)
                update(report)
                // Use Cloudflare's documented sizes and ramp up on one warm connection.
                // Keep a completed lower-size measurement if the larger request cannot finish.
                val best = AtomicReference<Double?>()
                val degraded = AtomicReference<GeneralSpeedFailure?>()
                val finished = withTimeoutOrNull(PASS_MS) {
                    request {
                        val buffer = ByteArray(64 * 1024)
                        fun transfer(bytes: Long): Long = open(target(bytes)).use { response ->
                            val body = response.body ?: throw IOException()
                            val length = body.contentLength()
                            if (length >= 0L && length != bytes) throw IOException()
                            val input = body.byteStream()
                            val start = System.nanoTime()
                            var remaining = bytes
                            while (remaining > 0) {
                                val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                                if (n <= 0) throw IOException()
                                remaining -= n
                            }
                            val elapsed = System.nanoTime() - start
                            if (length < 0 && input.read() != -1) throw IOException()
                            elapsed
                        }
                        transfer(GENERAL_WARMUP_BYTES)
                        for (bytes in generalSamples) {
                            try {
                                val elapsedNs = transfer(bytes)
                                if (elapsedNs > 0) best.set(bytes * 8_000.0 / elapsedNs)
                                if (elapsedNs >= generalMinSampleNs) break
                            } catch (failure: IOException) {
                                if (best.get() == null) throw failure
                                degraded.set(generalFailure(failure))
                                break
                            }
                        }
                    }
                    true
                }
                val failure = if (finished == null) GeneralSpeedFailure(GeneralSpeedFailureKind.TIMEOUT)
                    else degraded.get()
                val speed = best.get()
                report = report.copy(stage = if (speed == null) SpeedStage.FAILED else SpeedStage.DONE, downloadMbps = speed)
                report.generalFailure = failure ?: if (speed == null) generalFailure(IOException()) else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                report = report.copy(stage = SpeedStage.FAILED)
                report.generalFailure = generalFailure(failure)
            }
            currentCoroutineContext().ensureActive()
            update(report)
        }

        suspend fun lastStream(update: (SpeedReport) -> Unit) {
            val stream = current() ?: return update(SpeedReport(SpeedStage.NO_STREAM))
            fun checkSource() {
                if (current() !== stream) throw ChangedStream()
            }
            fun bitrate(size: Long): Double? = stream.durationMs
                ?.takeIf { it > 0L && size > 0L }?.let { size * 0.008 / it }

            var report = SpeedReport(SpeedStage.BASELINE)
            update(report)
            try {
                // A plain GET is deliberately distinct from even the single-connection Range test.
                // A provider without range support can still return a valid baseline.
                var size = -1L
                val baseline = measure(1, ::checkSource) { _, read ->
                    open(stream.source).use { response ->
                        size = response.body?.contentLength() ?: throw IOException()
                        if (!response.isProgressiveVideo() || size in 0 until chunkBytes) throw Unmeasurable()
                        read(response, if (size < 0L) byteLimit else minOf(size, byteLimit))
                    }
                }
                checkSource()
                report = report.copy(
                    samples = listOf(SpeedSample(1, null, baseline)),
                    averageBitrateMbps = bitrate(size),
                )
                update(report)
                val resource = bounded {
                    checkSource()
                    probe(stream.source)
                }
                if (size > 0 && resource.size != size) throw Unmeasurable()
                report = report.copy(averageBitrateMbps = bitrate(resource.size))
                for (count in SpeedReport.parallelConnections) {
                    checkSource()
                    // Never relabel shorter/overlapping ranges as a full set of connections.
                    val mbps = if (resource.size < count * chunkBytes) {
                        null
                    } else {
                        report = report.copy(stage = SpeedStage.PARALLEL, testingConnections = count)
                        update(report)
                        measure(count, ::checkSource) { index, read ->
                            // Partition the *read* budget, not the requested block size. At 16
                            // connections, all 16 distinct 16 MiB requests can consume up to 4 MiB each.
                            var remaining = minOf(byteLimit, resource.size / chunkBytes * chunkBytes) / count
                            var offset = index * chunkBytes
                            while (remaining > 0) {
                                checkSource()
                                val take = minOf(remaining, chunkBytes)
                                range(resource, offset, offset + chunkBytes - 1).use { read(it, take) }
                                remaining -= take
                                offset += count * chunkBytes
                            }
                        }
                    }
                    report = report.copy(
                        samples = report.samples + SpeedSample(count, SpeedReport.chunkKiB, mbps),
                        testingConnections = null,
                    )
                }
                report = report.copy(stage = SpeedStage.DONE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Never retry/escalate concurrency after a denial, rate limit or bad range response.
                val stage = when (failure) {
                    is UnsupportedRanges, is Unmeasurable -> SpeedStage.UNSUPPORTED
                    else -> SpeedStage.FAILED
                }
                report = report.copy(stage = stage, testingConnections = null)
            }
            currentCoroutineContext().ensureActive()
            update(if (current() === stream) report else SpeedReport(SpeedStage.NO_STREAM))
        }

        private fun generalFailure(failure: Exception): GeneralSpeedFailure {
            val status = when (failure) {
                is RateLimited -> failure.httpStatus
                is UnsupportedRanges -> failure.httpStatus
                else -> null
            }
            return when {
                status != null -> GeneralSpeedFailure(GeneralSpeedFailureKind.HTTP_STATUS, status)
                failure is SocketTimeoutException -> GeneralSpeedFailure(GeneralSpeedFailureKind.TIMEOUT)
                else -> GeneralSpeedFailure(GeneralSpeedFailureKind.INVALID_RESPONSE)
            }
        }

        private suspend fun <T : Any> bounded(block: NetworkCalls.() -> T): T =
            withTimeoutOrNull(PASS_MS) { request(block) } ?: throw SocketTimeoutException()

        private suspend fun <T> request(block: NetworkCalls.() -> T): T = withContext(Dispatchers.IO) {
            newCalls().use { calls ->
                // Thread interruption alone does not unblock an OkHttp body read or connect.
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation { calls.close() }
                    if (continuation.isActive) continuation.resumeWith(runCatching { calls.block() })
                }
            }
        }

        private suspend fun measure(
            connections: Int,
            checkSource: () -> Unit = {},
            transfer: NetworkCalls.(index: Int, read: (Response, Long) -> Unit) -> Unit,
        ): Double {
            val meter = Meter(connections)
            val completed = withTimeoutOrNull(PASS_MS) {
                repeat(connections) { index ->
                    launch {
                        request {
                            checkSource()
                            val buffer = ByteArray(64 * 1024)
                            transfer(index) { response, bytes ->
                                val body = response.body ?: throw IOException()
                                val input = body.byteStream()
                                var remaining = bytes
                                while (remaining > 0) {
                                    checkSource()
                                    val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                                    if (n <= 0) throw IOException()
                                    remaining -= n
                                    meter.add(index, n)
                                }
                                // Cancel before Response.close() drains a capped body. A validated
                                // 206 may use chunked encoding: a full block still permits the next
                                // request on this lane even when Content-Length is unknown.
                                val partial = if (response.code == 206) bytes < chunkBytes
                                else body.contentLength() != bytes
                                if (partial) close()
                            }
                        }
                    }
                }
            }
            return meter.mbps(timedOut = completed == null)
        }
    }

    /** One wall-clock window for all lanes, excluding warmup from the rate but not the data cap. */
    private class Meter(connections: Int) {
        private val received = LongArray(connections)
        private var total = 0L
        private var firstNs = 0L
        private var lastNs = 0L
        private var warmed = 0L
        private var startNs = 0L

        @Synchronized
        fun add(index: Int, n: Int) {
            lastNs = System.nanoTime()
            if (total == 0L) firstNs = lastNs
            total += n
            received[index] += n.toLong()
            if (warmed == 0L && (total >= WARMUP_BYTES || lastNs - firstNs >= WARMUP_NS)) {
                warmed = total
                startNs = lastNs
            }
        }

        fun mbps(timedOut: Boolean): Double {
            val elapsedNs = (if (timedOut) System.nanoTime() else lastNs) - startNs
            if (received.any { it == 0L } || warmed == 0L || total - warmed < 64 * 1024 || elapsedNs <= 0) {
                throw IOException()
            }
            return (total - warmed) * 8_000.0 / elapsedNs
        }
    }

    private class Unmeasurable : IOException()
    private class ChangedStream : IOException()
}
