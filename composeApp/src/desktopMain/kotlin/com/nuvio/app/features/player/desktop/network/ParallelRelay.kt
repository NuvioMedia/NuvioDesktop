package com.nuvio.app.features.player.desktop.network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal const val PAGE_BYTES = 64 * 1024
internal const val BUFFER_BYTES = 64 * 1024 * 1024

internal fun NetworkOptions.pagesPerConnection(): Int =
    minOf(chunkKiB * 1024 / PAGE_BYTES, BUFFER_BYTES / PAGE_BYTES / connections).coerceAtLeast(1)

private val singleRange = Regex("""bytes=(\d*)-(\d*)""", RegexOption.IGNORE_CASE)

internal fun requestedBytes(header: String?, size: Long): LongRange? {
    if (size <= 0L) return null
    if (header == null) return 0L until size
    val match = singleRange.matchEntire(header.trim())?.groupValues ?: return null
    if (match[1].isEmpty()) {
        val length = match[2].toLongOrNull()?.takeIf { it > 0L } ?: return null
        return (size - length).coerceAtLeast(0L) until size
    }
    val start = match[1].toLongOrNull()?.takeIf { it < size } ?: return null
    val end = if (match[2].isEmpty()) size - 1 else match[2].toLongOrNull() ?: return null
    if (end < start) return null
    return start..minOf(end, size - 1)
}

private fun workers(count: Int, name: String) = ThreadPoolExecutor(
    count, count, 10L, TimeUnit.SECONDS, ArrayBlockingQueue(32),
    { runnable -> Thread(runnable, name).apply { isDaemon = true } },
).apply { allowCoreThreadTimeOut(true) }

/**
 * One ephemeral URL for one verified representation. This is not a general proxy:
 * callers cannot supply upstream URLs, cookies, redirect targets or headers.
 * A fresh GET supersedes the old read (libmpv seek); HEAD is metadata only.
 */
internal class ParallelRelay(
    private val resource: RangeResource,
    options: NetworkOptions,
    private val newCalls: () -> NetworkCalls,
    private val owner: () -> Boolean,
    private val onFailure: () -> Unit,
) : Closeable {
    private val config = options.normalized()
    private val reads = workers(config.connections, "nuvio-network-range")
    private val handlers = workers(4, "nuvio-network-loopback")
    private val path = "/" + Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteArray(24).also { SecureRandom().nextBytes(it) },
    )
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 8)
    private val authority = "127.0.0.1:" + server.address.port
    val uri: String get() = "http://$authority$path"

    private val lock = Any()
    private var active: Transfer? = null
    private var closed = false
    private var failed = false

    init {
        try {
            server.executor = handlers
            server.createContext("/", ::serve)
            server.start()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun serve(exchange: HttpExchange) {
        try {
            exchange.use { request ->
                val headers = request.requestHeaders
                val output = request.responseHeaders
                output.set("Cache-Control", "private, no-store")
                output.set("Connection", "close")
                if (!owner() || !request.remoteAddress.address.isLoopbackAddress ||
                    headers["Host"] != listOf(authority) || headers.containsKey("Origin") ||
                    request.requestURI.toASCIIString() != path ||
                    request.requestMethod !in listOf("GET", "HEAD")
                ) {
                    request.sendResponseHeaders(404, -1)
                    return
                }
                val requested = headers["Range"]
                val span = requestedBytes(requested?.singleOrNull(), resource.size)
                if (span == null || (requested != null && requested.size != 1)) {
                    output.set("Content-Range", "bytes */" + resource.size)
                    request.sendResponseHeaders(416, -1)
                    return
                }
                val length = span.last - span.first + 1
                val status = if (requested == null) 200 else 206
                output.set("Content-Type", resource.mediaType)
                output.set("Accept-Ranges", "bytes")
                output.set("Content-Length", length.toString())
                if (requested != null) {
                    output.set("Content-Range", "bytes " + span.first + "-" + span.last + "/" + resource.size)
                }
                if (request.requestMethod == "HEAD") {
                    request.sendResponseHeaders(status, -1)
                    return
                }
                val transfer = Transfer(resource, config, reads, newCalls(), owner)
                val previous = synchronized(lock) {
                    if (closed || failed) {
                        transfer.close()
                        request.sendResponseHeaders(503, -1)
                        return
                    }
                    active.also { active = transfer }
                }
                try {
                    previous?.close()
                    request.sendResponseHeaders(status, length)
                    transfer.copyTo(span, request.responseBody)
                } catch (_: UpstreamFailed) {
                    val notify = synchronized(lock) {
                        (active === transfer && !closed && !failed).also { if (it) failed = true }
                    }
                    if (notify) onFailure()
                } finally {
                    synchronized(lock) { if (active === transfer) active = null }
                    transfer.close()
                }
            }
        } catch (_: IOException) {
            // libmpv closed its local socket, e.g. after reading metadata or seeking.
            // This is NOT a source failure and must not restart playback.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun close() {
        val transfer = synchronized(lock) {
            if (closed) return
            closed = true
            active.also { active = null }
        }
        transfer?.close()
        reads.shutdownNow()
        server.stop(0)
        handlers.shutdownNow()
    }
}

private class UpstreamFailed : IOException("Playback transfer unavailable")

/**
 * A sliding window of non-overlapping chunks. Readers run concurrently; the
 * local consumer sees only contiguous bytes in the original order. Each worker
 * can hold at most one page beyond its queue. No disk cache or whole-file read.
 */
private class Transfer(
    private val resource: RangeResource,
    private val config: NetworkOptions,
    private val reads: ThreadPoolExecutor,
    private val calls: NetworkCalls,
    private val owner: () -> Boolean,
) : Closeable {
    private val running = AtomicBoolean(true)
    private val work = ConcurrentHashMap.newKeySet<Chunk>()
    private val chunkBytes = config.chunkKiB * 1024L
    private val broken = ByteArray(0)

    private inner class Chunk(val first: Long, val last: Long) {
        val pages = ArrayBlockingQueue<ByteArray>(config.pagesPerConnection())
        val task = FutureTask<Unit> {
            try {
                if (!owner()) throw UnsupportedRanges()
                calls.range(resource, first, last).use { response ->
                    val input = response.body?.byteStream() ?: throw UnsupportedRanges()
                    var remaining = last - first + 1
                    while (running.get() && remaining > 0) {
                        val page = ByteArray(minOf(remaining, PAGE_BYTES.toLong()).toInt())
                        if (input.readNBytes(page, 0, page.size) != page.size) throw UnsupportedRanges()
                        remaining -= page.size
                        if (remaining == 0L && input.read() != -1) throw UnsupportedRanges()
                        pages.put(page)
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                if (running.get()) pages.put(broken)
            }
        }

        fun cancel() {
            task.cancel(true)
            pages.clear()
            pages.offer(broken)
        }
    }

    fun copyTo(span: LongRange, output: OutputStream) {
        var next = span.first
        val window = ArrayDeque<Chunk>()
        while (running.get()) {
            while (window.size < config.connections && next <= span.last) {
                if (!running.get()) return
                // Avoid overflow at the end of a large object.
                val last = next + minOf(span.last - next, chunkBytes - 1)
                val chunk = Chunk(next, last)
                work.add(chunk)
                if (!running.get()) {
                    chunk.cancel()
                    return
                }
                try {
                    reads.execute(chunk.task)
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    if (running.get()) throw UpstreamFailed()
                    return
                }
                window.addLast(chunk)
                next = last + 1
            }
            val chunk = window.removeFirstOrNull() ?: return
            var remaining = chunk.last - chunk.first + 1
            while (remaining > 0 && running.get()) {
                val page = chunk.pages.poll(12, TimeUnit.SECONDS)
                if (!running.get() || !owner()) return
                if (page == null || page === broken) throw UpstreamFailed()
                output.write(page)
                remaining -= page.size
            }
            work.remove(chunk)
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        work.forEach { it.cancel() }
        calls.close()
        reads.purge()
    }
}
