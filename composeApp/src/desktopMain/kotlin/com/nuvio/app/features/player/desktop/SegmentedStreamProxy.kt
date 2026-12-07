package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Real-Debrid download endpoints throttle individual connections inconsistently: measured on a
 * cached 2.74 GB file, single connections sampled anywhere between 70 KB/s and 9 MB/s on the same
 * host within minutes, while 4-16 parallel range requests aggregate to 15-22 MB/s. A player that
 * reads through one connection therefore gambles on the per-connection lottery every time it
 * (re)connects, and loses often enough to rebuffer below the stream bitrate.
 *
 * [SegmentedStreamProxy] fronts such hosts with a loopback HTTP server that re-fetches the
 * origin over a sliding window of parallel range connections, serving the player sequentially
 * from completed segments — the same trick segmented download managers use.
 *
 * The proxy activates only for sources whose final URL is served by Real-Debrid (direct
 * `*.real-debrid.com` download links, or resolver endpoints such as Torrentio's
 * `/resolve/realdebrid/...` that redirect there). Everything else plays unchanged.
 */
internal object SegmentedStreamProxy {
    private val log = Logger.withTag("SegmentedStreamProxy")

    private const val REAL_DEBRID_SUFFIX = ".real-debrid.com"
    private const val REAL_DEBRID_HOST = "real-debrid.com"
    private const val TORRENTIO_HOST = "torrentio.strem.fun"
    private const val TORRENTIO_REAL_DEBRID_PATH = "/resolve/realdebrid/"

    /**
     * Cheap synchronous host check deciding whether [start] should probe the source at all.
     * Must stay free of I/O so it can be called from the composition thread.
     */
    fun isCandidate(sourceUrl: String): Boolean {
        val host = runCatching { URI(sourceUrl).host?.lowercase() }.getOrNull() ?: return false
        if (host == REAL_DEBRID_HOST || host.endsWith(REAL_DEBRID_SUFFIX)) return true
        if (host != TORRENTIO_HOST) return false
        val path = runCatching { URI(sourceUrl).path.orEmpty() }.getOrDefault("")
        return path.startsWith(TORRENTIO_REAL_DEBRID_PATH)
    }

    /**
     * Probes [sourceUrl] (following redirects) and, when the final host is Real-Debrid and the
     * origin supports byte ranges, starts a loopback proxy for it. Returns `null` when the
     * source should play directly. Blocks on network I/O; call from Dispatchers.IO.
     */
    fun start(sourceUrl: String, headers: Map<String, String>): SegmentedStreamSession? {
        if (!isCandidate(sourceUrl)) return null
        val client = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()
        val resolved = resolveOrigin(client, sourceUrl, headers)
        if (resolved == null) {
            runCatching { client.shutdownNow() }
            return null
        }
        return try {
            SegmentedStreamSession(sourceUrl, resolved, headers, client)
        } catch (error: Exception) {
            log.w(error) { "failed to start segmented proxy for ${sourceUrl.toLogKey()}" }
            runCatching { client.shutdownNow() }
            null
        }
    }

    /**
     * Resolves the redirect chain once and verifies the origin is Real-Debrid with byte-range
     * support. Uses [HttpResponse.BodyHandlers.ofInputStream] and immediately closes the body so
     * an origin that ignores `Range` and replies with a multi-gigabyte `200 OK` cannot OOM the JVM.
     */
    internal fun resolveOrigin(
        client: HttpClient,
        sourceUrl: String,
        headers: Map<String, String>,
    ): ResolvedOrigin? {
        return runCatching {
            val request = HttpRequest.newBuilder(URI(sourceUrl))
                .timeout(java.time.Duration.ofSeconds(20))
                .header("Range", "bytes=0-0")
                .GET()
                .apply { forwardableOriginHeaders(headers).forEach { (key, value) -> header(key, value) } }
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
            response.body().use {
                if (response.statusCode() != 206) return@use null
                val total = parseTotalFromContentRange(
                    response.headers().firstValue("Content-Range").orElse(""),
                ) ?: return@use null
                val finalUrl = response.uri().toString()
                val host = URI(finalUrl).host?.lowercase() ?: return@use null
                if (host != REAL_DEBRID_HOST && !host.endsWith(REAL_DEBRID_SUFFIX)) return@use null
                ResolvedOrigin(
                    url = finalUrl,
                    totalBytes = total,
                    contentType = response.headers().firstValue("Content-Type").orElse("video/mp4"),
                )
            }
        }.onFailure { error ->
            log.w(error) { "origin probe failed for ${sourceUrl.toLogKey()}" }
        }.getOrNull()
    }

    private fun parseTotalFromContentRange(contentRange: String): Long? {
        // "bytes 0-0/2736721454" — the total after the slash; '*' means unknown.
        val totalPart = contentRange.substringAfterLast('/', missingDelimiterValue = "")
        return totalPart.takeIf { it.isNotEmpty() && it != "*" }?.toLongOrNull()
    }

    /** Drops hop-by-hop and range headers that must not be replayed on a fresh origin request. */
    fun forwardableOriginHeaders(headers: Map<String, String>): Map<String, String> {
        val dropped = setOf(
            "range", "host", "connection", "content-length", "accept-encoding",
            "transfer-encoding", "keep-alive", "proxy-authorization", "proxy-connection", "te",
        )
        return headers.filterKeys { key -> key.lowercase() !in dropped }
    }

    internal data class ResolvedOrigin(
        val url: String,
        val totalBytes: Long,
        val contentType: String,
    )
}

/**
 * One proxy session: a loopback `HttpServer` in front of a single resolved origin URL. Each GET
 * range request is served by its own [SegmentWindow] of parallel origin connections and cancelled
 * immediately when the client disconnects or completes, so seeks and concurrent probes (e.g.
 * audio-sync spot readers) never collide or starve each other.
 */
internal class SegmentedStreamSession(
    /** The original URL as the app received it; used to re-resolve when the direct link expires. */
    private val originalUrl: String,
    origin: SegmentedStreamProxy.ResolvedOrigin,
    private val originHeaders: Map<String, String>,
    private val client: HttpClient,
) : AutoCloseable {
    private val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val exchangeExecutor: ExecutorService = ThreadPoolExecutor(
        0,
        MAX_EXCHANGE_THREADS,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
    ) { runnable ->
        Thread(runnable, "nuvio-segmented-proxy-exchange").apply { isDaemon = true }
    }
    private val fetchExecutor: ExecutorService = ThreadPoolExecutor(
        0,
        MAX_FETCH_THREADS,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        { runnable ->
            Thread(runnable, "nuvio-segmented-proxy-fetch").apply { isDaemon = true }
        },
        ThreadPoolExecutor.AbortPolicy(),
    )

    @Volatile
    private var closed = false

    @Volatile
    private var currentOrigin: SegmentedStreamProxy.ResolvedOrigin = origin

    private val activeWindows: MutableSet<SegmentWindow> =
        Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    val localUrl: String = "http://127.0.0.1:${server.address.port}/"

    init {
        server.executor = exchangeExecutor
        server.createContext("/") { exchange ->
            runCatching { handle(exchange) }
                .onFailure { error -> if (!closed) log.w(error) { "proxy exchange failed" } }
                .also { runCatching { exchange.close() } }
        }
        server.start()
        log.d { "started port=${server.address.port} origin=${origin.url.toLogKey()}" }
    }

    private fun handle(exchange: com.sun.net.httpserver.HttpExchange) {
        if (closed) {
            runCatching { exchange.sendResponseHeaders(503, -1) }
            return
        }
        val originNow = currentOrigin
        val total = originNow.totalBytes
        if (total <= 0L) {
            runCatching { exchange.sendResponseHeaders(502, -1) }
            return
        }

        val range = parseRange(exchange.requestHeaders.getFirst("Range"))
        val start = range?.first ?: 0L
        if (start < 0L || start >= total) {
            exchange.responseHeaders.set("Content-Range", "bytes */$total")
            exchange.sendResponseHeaders(416, -1)
            return
        }
        val endInclusive = (range?.second ?: (total - 1)).coerceIn(start, total - 1)
        val length = endInclusive - start + 1

        exchange.responseHeaders.set("Accept-Ranges", "bytes")
        exchange.responseHeaders.set("Content-Type", originNow.contentType)
        exchange.responseHeaders.set("Content-Range", "bytes $start-$endInclusive/$total")
        exchange.responseHeaders.set("Connection", "close")
        if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
            exchange.sendResponseHeaders(206, -1)
            return
        }

        val window = SegmentWindow(start, endInclusive)
        activeWindows.add(window)
        try {
            // A fixed content length truncates on failure, which ffmpeg treats as a reconnectable
            // error (reconnect_streamed=1) rather than a silent end of stream.
            exchange.sendResponseHeaders(206, length)
            window.writeTo(length, exchange.responseBody)
            exchange.responseBody.flush()
            exchange.responseBody.close()
        } catch (error: IOException) {
            // The player dropped the connection (e.g. seek) or an origin segment failed.
            // Intentionally skip responseBody.close() here: FixedLengthOutputStream marks itself
            // closed before throwing "insufficient bytes written", which causes ExchangeImpl.close()
            // to skip closing the underlying socket. Leaving it unclosed makes exchange.close()
            // tear down the TCP connection immediately so the player sees truncation and reconnects.
            log.d { "exchange ended at start=$start: ${error.message}" }
        } finally {
            activeWindows.remove(window)
            window.cancel()
        }
    }

    private fun parseRange(header: String?): Pair<Long, Long?>? {
        if (header == null) return null
        val match = Regex("^bytes=(\\d+)-(\\d*)$").find(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].takeIf { it.isNotEmpty() }?.toLongOrNull()
        return start to end
    }

    /** The unrestricted link died mid-session; re-resolve the original URL for a fresh one. */
    @Synchronized
    private fun refreshOriginLink(failedUrl: String): Boolean {
        if (currentOrigin.url != failedUrl) return true
        val refreshed = runCatching {
            SegmentedStreamProxy.resolveOrigin(client, originalUrl, originHeaders)
        }.getOrNull() ?: return false
        currentOrigin = refreshed
        log.d { "refreshed expired origin link" }
        return true
    }

    override fun close() {
        if (closed) return
        closed = true
        activeWindows.toList().forEach { it.cancel() }
        activeWindows.clear()
        runCatching { server.stop(0) }
        exchangeExecutor.shutdownNow()
        fetchExecutor.shutdownNow()
        // Non-blocking shutdown so DisposableEffect.onDispose never stalls the UI thread.
        runCatching { client.shutdownNow() }
        log.d { "closed port=${server.address.port}" }
    }

    private sealed interface SegmentResult {
        data class Data(val index: Long, val bytes: ByteArray) : SegmentResult
        data class Failure(val index: Long, val error: Throwable) : SegmentResult
    }

    /**
     * A bounded parallel segment window serving `[startByte, endInclusive]`. The first segment
     * ends at the next [SEGMENT_BYTES] grid boundary (or [endInclusive], whichever comes first),
     * and subsequent segments align on [SEGMENT_BYTES] boundaries up to [endInclusive].
     *
     * Workers park via timed offers when [completed] is full so a paused player stops pulling
     * origin data after at most `SEGMENT_WORKERS + COMPLETED_QUEUE_CAPACITY` segments, while
     * [cancel] wakes and interrupts all workers immediately without deadlocking the shared pool.
     */
    private inner class SegmentWindow(
        private val startByte: Long,
        private val endInclusive: Long,
    ) {
        private val firstIndex = startByte / SEGMENT_BYTES
        private val lastIndex = endInclusive / SEGMENT_BYTES
        private val nextIndex = AtomicLong(firstIndex)
        private val completed = ArrayBlockingQueue<SegmentResult>(COMPLETED_QUEUE_CAPACITY)
        private val cancelled = AtomicBoolean(false)
        private val fatalError = AtomicReference<Throwable?>(null)
        private val workerFutures = Collections.synchronizedList(mutableListOf<Future<*>>())

        init {
            val totalSegments = (lastIndex - firstIndex + 1).coerceAtLeast(1L)
            val workers = totalSegments.coerceAtMost(SEGMENT_WORKERS.toLong()).toInt()
            repeat(workers) {
                runCatching { fetchExecutor.submit { fetchLoop() } }
                    .onSuccess { future -> workerFutures.add(future) }
                    .onFailure { error ->
                        if (workerFutures.isEmpty()) {
                            failWindow(firstIndex, error)
                        }
                    }
            }
        }

        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            completed.clear()
            synchronized(workerFutures) {
                workerFutures.forEach { it.cancel(true) }
            }
        }

        private fun failWindow(index: Long, error: Throwable) {
            fatalError.compareAndSet(null, error)
            cancel()
            completed.clear()
            completed.offer(SegmentResult.Failure(index, error))
        }

        private fun fetchLoop() {
            while (!cancelled.get() && !closed && !Thread.currentThread().isInterrupted) {
                val index = nextIndex.getAndIncrement()
                if (index > lastIndex) return
                val offset = if (index == firstIndex) startByte else index * SEGMENT_BYTES
                val segEnd = ((index + 1) * SEGMENT_BYTES - 1).coerceAtMost(endInclusive)
                val length = segEnd - offset + 1
                if (length <= 0L) return

                val bytes = try {
                    fetchSegmentWithRefresh(offset, length)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                } catch (error: Exception) {
                    if (!cancelled.get() && !closed) {
                        log.w(error) { "segment fetch failed offset=$offset len=$length" }
                        failWindow(index, error)
                    }
                    return
                }

                if (!enqueueResult(SegmentResult.Data(index, bytes))) return
            }
        }

        private fun enqueueResult(result: SegmentResult): Boolean {
            while (!cancelled.get() && !closed && !Thread.currentThread().isInterrupted) {
                try {
                    if (completed.offer(result, ENQUEUE_POLL_MS, TimeUnit.MILLISECONDS)) {
                        return true
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            return false
        }

        private fun fetchSegmentWithRefresh(offset: Long, length: Long): ByteArray {
            var lastError: IOException? = null
            for (attempt in 0..MAX_SEGMENT_RETRIES) {
                if (cancelled.get() || closed || Thread.currentThread().isInterrupted) {
                    throw InterruptedException("window cancelled before retry")
                }
                val urlUsed = currentOrigin.url
                try {
                    return fetchSegment(urlUsed, offset, length)
                } catch (error: LinkExpiredException) {
                    if (!refreshOriginLink(urlUsed)) throw error
                    return fetchSegment(currentOrigin.url, offset, length)
                } catch (error: IOException) {
                    lastError = error
                    if (attempt < MAX_SEGMENT_RETRIES && !cancelled.get() && !closed) {
                        log.d { "retrying segment offset=$offset attempt=${attempt + 1}: ${error.message}" }
                    }
                }
            }
            throw lastError ?: IOException("segment fetch failed offset=$offset")
        }

        private fun fetchSegment(originUrl: String, offset: Long, length: Long): ByteArray {
            val request = HttpRequest.newBuilder(URI(originUrl))
                .timeout(java.time.Duration.ofSeconds(ORIGIN_REQUEST_TIMEOUT_SECONDS))
                .header("Range", "bytes=$offset-${offset + length - 1}")
                .GET()
                .apply {
                    SegmentedStreamProxy.forwardableOriginHeaders(originHeaders)
                        .forEach { (key, value) -> header(key, value) }
                }
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
            return response.body().use { input ->
                when (val status = response.statusCode()) {
                    206 -> readExactOrBounded(input, length.toInt())
                    in 401..410 -> throw LinkExpiredException("origin http $status")
                    else -> throw IOException("origin http $status for range $offset-${offset + length - 1}")
                }
            }
        }

        private fun readExactOrBounded(input: InputStream, expected: Int): ByteArray {
            val buffer = ByteArray(expected)
            var offset = 0
            while (offset < expected) {
                if (cancelled.get() || closed) {
                    throw InterruptedException("window cancelled during segment read")
                }
                val read = input.read(buffer, offset, expected - offset)
                if (read < 0) {
                    throw IOException("origin truncated segment after $offset/$expected bytes")
                }
                offset += read
            }
            return buffer
        }

        fun writeTo(length: Long, output: OutputStream) {
            val pending = HashMap<Long, ByteArray>()
            var nextIndexToServe = firstIndex
            var remaining = length
            while (remaining > 0L) {
                fatalError.get()?.let { throw IOException("origin segment fetch failed", it) }
                if (cancelled.get() || closed) throw IOException("window cancelled")

                val result = try {
                    completed.poll(POLL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("interrupted while serving")
                } ?: throw IOException("origin window stalled")

                when (result) {
                    is SegmentResult.Failure -> throw IOException("origin segment fetch failed", result.error)
                    is SegmentResult.Data -> {
                        if (result.index != nextIndexToServe) {
                            pending[result.index] = result.bytes
                            continue
                        }
                        nextIndexToServe++
                        var chunk: ByteArray? = result.bytes
                        while (chunk != null && remaining > 0L) {
                            val take = chunk.size.toLong().coerceAtMost(remaining).toInt()
                            output.write(chunk, 0, take)
                            remaining -= take
                            chunk = if (remaining > 0L) {
                                pending.remove(nextIndexToServe)?.also { nextIndexToServe++ }
                            } else {
                                null
                            }
                        }
                    }
                }
            }
        }
    }

    private class LinkExpiredException(message: String) : IOException(message)

    companion object {
        private const val SEGMENT_BYTES = 8L * 1024 * 1024
        private const val SEGMENT_WORKERS = 6
        private const val COMPLETED_QUEUE_CAPACITY = 4
        private const val MAX_EXCHANGE_THREADS = 8
        private const val MAX_FETCH_THREADS = 24
        private const val ENQUEUE_POLL_MS = 200L
        private const val ORIGIN_REQUEST_TIMEOUT_SECONDS = 30L
        private const val POLL_TIMEOUT_SECONDS = 30L
        private const val MAX_SEGMENT_RETRIES = 2
        private val log = Logger.withTag("SegmentedStreamProxy")
    }
}

private fun String.toLogKey(): String =
    runCatching { "${URI(this).scheme}://${URI(this).host}" }.getOrDefault("unknown")
