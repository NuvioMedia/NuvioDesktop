package com.nuvio.app.features.player.desktop.network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Synthetic media; no external DNS, real account, saved player URLs or provider needed. */
internal class LocalVideoServer(
    private val respond: (HttpExchange) -> Unit = { it.media() },
) : Closeable {
    private val executor = Executors.newCachedThreadPool { task ->
        Thread(task, "nuvio-test-source").apply { isDaemon = true }
    }
    val calls = ConcurrentLinkedQueue<String>()
    private val errors = ConcurrentLinkedQueue<Throwable>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 16).apply {
        this.executor = this@LocalVideoServer.executor
        createContext("/") { exchange ->
            try {
                calls.add(exchange.requestHeaders.getFirst("Range") ?: "direct")
                exchange.use { respond(it) }
            } catch (_: IOException) {
                // Transport may be closed early by design (seek, cancellation, maximum bytes).
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: Throwable) {
                errors.add(error)
            }
        }
        start()
    }
    val url get() = "http://127.0.0.1:" + server.address.port + "/video"
    fun source(headers: Map<String, String> = emptyMap()) = requireNotNull(NetworkSource.parse(url, headers))

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
        executor.awaitTermination(2, TimeUnit.SECONDS)
        errors.peek()?.let { throw AssertionError("Local video fixture failed", it) }
    }
}

internal const val FIXTURE_BYTES = 3 * 1024 * 1024 + 103
internal const val FIRST_PROBE = "bytes=0-4095"
internal const val VALIDATOR = "\"sample-1\""
private val magic = byteArrayOf(0, 0, 0, 20, 102, 116, 121, 112, 105, 115, 111, 109)

internal fun sample(first: Long, length: Int): ByteArray = ByteArray(length) { index ->
    val pos = first + index
    if (pos < magic.size) magic[pos.toInt()] else ((pos * 23 + pos / 509) % 251).toByte()
}

internal fun HttpExchange.media(
    total: Long = FIXTURE_BYTES.toLong(),
    status: Int = 206,
    type: String = "video/mp4",
    etag: String? = VALIDATOR,
    contentRange: String? = null,
    chunked: Boolean = false,
    transform: (Long, Int) -> ByteArray = ::sample,
) {
    val span = requireNotNull(requestedBytes(requestHeaders.getFirst("Range"), total))
    val count = span.last - span.first + 1
    responseHeaders.add("Content-Type", type)
    etag?.let { responseHeaders.add("ETag", it) }
    if (status == 206) {
        responseHeaders.add("Content-Range", contentRange ?: ("bytes " + span.first + "-" + span.last + "/" + total))
    }
    sendResponseHeaders(status, if (chunked) 0 else count)
    var pos = span.first
    while (pos <= span.last) {
        val n = minOf(span.last - pos + 1, 64L * 1024).toInt()
        responseBody.write(transform(pos, n))
        pos += n
    }
}
