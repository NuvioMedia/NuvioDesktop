package com.nuvio.app.features.player.desktop.network

import okhttp3.Call
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.UnknownHostException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class UnsupportedRanges(val httpStatus: Int? = null) : IOException("Source not suitable for byte ranges")
internal class RateLimited(val httpStatus: Int? = null) : IOException("Source refused request")

// No data classes/toString containing URL, redirect target, validator or auth material.
internal class NetworkSource private constructor(
    val url: HttpUrl,
    val headers: Map<String, String>,
) {
    companion object {
        private val forbiddenHeaders = setOf(
            "host", "connection", "content-length", "transfer-encoding", "upgrade", "te",
            "expect", "proxy-connection", "proxy-authorization", "keep-alive", "trailer",
            "range", "if-range", "if-modified-since", "if-unmodified-since", "if-match",
            "if-none-match", "accept-encoding",
        )

        fun parse(url: String, headers: Map<String, String> = emptyMap()): NetworkSource? {
            if (url.length > 32_768 || url.any { it < ' ' || it == '\\' }) return null
            val parsed = url.toHttpUrlOrNull()?.takeIf { it.isEligibleUrl() } ?: return null
            if (headers.size > 64 || headers.any { (key, value) ->
                    key.length !in 1..128 || value.length > 8192 ||
                        key.any { it !in '!'..'~' || it == ':' } ||
                        value.any { it !in ' '..'~' && it != '\t' }
                }
            ) return null
            return NetworkSource(parsed, headers.filterKeys { it.lowercase() !in forbiddenHeaders })
        }
    }

    /** Never replay arbitrary caller headers (including non-standard API keys) across origins. */
    fun redirect(location: String): NetworkSource {
        val next = url.resolve(location) ?: throw UnsupportedRanges()
        if (!next.isEligibleUrl() || (url.isHttps && !next.isHttps)) throw UnsupportedRanges()
        val same = next.host == url.host && next.port == url.port && next.scheme == url.scheme
        return NetworkSource(next, if (same) headers else emptyMap())
    }
}

private val nonProgressive = Regex(
    """(?:^|[/.?&=])(?:m3u8?|mpd|ismv?|isml|m4s|f4m|hls|dash|manifest|playlist|torrent)(?:[/#.?&=]|$)""",
    RegexOption.IGNORE_CASE,
)

private fun HttpUrl.isEligibleUrl(): Boolean =
    username.isEmpty() && password.isEmpty() && fragment == null &&
        !nonProgressive.containsMatchIn(pathSegments.joinToString("/")) &&
        !nonProgressive.containsMatchIn(query.orEmpty())

internal fun supportsProgressivePath(
    streamType: String?,
    responseHeaders: Map<String, String>,
    clearKeys: String?,
    separateAudio: String?,
    youtubeChunked: Boolean,
): Boolean {
    if (youtubeChunked || !clearKeys.isNullOrBlank() || !separateAudio.isNullOrBlank()) return false
    val type = streamType?.trim()?.lowercase().orEmpty()
    if (type.isNotBlank() && type !in setOf(
            "video", "http", "https", "progressive", "mp4", "mkv", "webm", "file", "url",
        ) && !type.startsWith("video/")
    ) return false
    if (isManifest(type)) return false
    return responseHeaders.none { (key, value) ->
        key.equals("Content-Type", ignoreCase = true) && isManifest(value)
    }
}

private fun isManifest(type: String): Boolean {
    val mime = type.substringBefore(';').trim().lowercase()
    return listOf("mpegurl", "dash", "hls", "mpd", "smoothstreaming", "mp2t", "mpegts").any { it in mime }
}

/** Reject text/HTML, disguised manifests and unknown containers even on a claimed video MIME. */
internal fun Response.isProgressiveVideo(): Boolean {
    val mime = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (isManifest(mime) || mime.startsWith("text/") || "json" in mime || "xml" in mime) return false
    val prefix = peekBody(32).bytes()
    if (prefix.size < 12) return false
    fun tag(start: Int) = String(prefix, start, 4, Charsets.ISO_8859_1)
    return tag(4) in setOf("ftyp", "moov", "mdat", "wide") ||
        tag(0) == "\u001aE\u00df\u00a3" || // EBML: Matroska + WebM
        (tag(0) == "RIFF" && tag(8) == "AVI ") || tag(0).startsWith("FLV")
}

internal class RangeResource(
    val source: NetworkSource,
    val size: Long,
    val validator: String,
    val validatorHeader: String,
    val mediaType: String,
)

private fun InetAddress.isInternetAddress(): Boolean {
    if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress ||
        isSiteLocalAddress || isMulticastAddress
    ) return false
    val parts = address.map { it.toInt() and 255 }
    return if (parts.size == 4) {
        parts[0] in 1..223 &&
            !(parts[0] == 100 && parts[1] in 64..127) &&
            !(parts[0] == 198 && parts[1] in 18..19) &&
            !(parts[0] == 192 && parts[1] == 0 && parts[2] == 0)
    } else {
        parts[0] in 0x20..0x3f && !(parts[0] == 0x20 && parts[1] == 0x02) // global unicast, not 6to4
    }
}

private const val PROBE_BYTES = 4096L
private val contentRangePattern = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

private fun Response.checkedSize(first: Long, last: Long): Long {
    if (code != 206 || headers.values("Content-Range").size != 1) throw UnsupportedRanges()
    val fields = contentRangePattern.matchEntire(header("Content-Range").orEmpty())?.groupValues
        ?: throw UnsupportedRanges()
    val total = fields[3].toLongOrNull() ?: throw UnsupportedRanges()
    if (fields[1].toLongOrNull() != first || fields[2].toLongOrNull() != last || last >= total ||
        headers.values("Content-Length").size > 1 ||
        (body?.contentLength()?.takeIf { it >= 0 }?.let { it != last - first + 1 } == true)
    ) throw UnsupportedRanges()
    return total
}

/**
 * Each group owns all its calls until body close, not just until headers arrive.
 * Synchronous HTTP/1.1 makes the selected count real concurrent TCP transfers.
 * An unhandled proxy configuration, local address, denial, bad redirect or
 * non-identity encoding declines the optimization instead of weakening policy.
 */
internal class NetworkCalls(
    private val allowLoopback: Boolean = false,
    private val timeoutMs: Int = 8_000,
    private val latencyNanoTime: () -> Long = System::nanoTime,
) : Closeable {
    internal class HeaderTiming(private val connection: Connection?, val elapsedNs: Long?) {
        fun reused(previous: HeaderTiming): Boolean = connection != null && connection === previous.connection
    }

    private class HeaderProbe(private val clock: (() -> Long)?) {
        private var connection: Connection? = null
        private var writtenAt: Long? = null
        private var elapsedNs: Long? = null

        fun acquired(value: Connection) {
            connection = value
            writtenAt = null
            elapsedNs = null
        }

        fun requestWritten() {
            writtenAt = clock?.invoke()
            elapsedNs = null
        }

        fun responseReceived() {
            val time = clock ?: return
            val start = writtenAt ?: return
            elapsedNs = (time() - start).takeIf { it > 0 }
        }

        fun timing() = HeaderTiming(connection, elapsedNs)
    }
    private val closed = AtomicBoolean()
    private val calls = ConcurrentHashMap.newKeySet<Call>()

    private fun permitted(address: InetAddress): Boolean =
        if (allowLoopback) address.isLoopbackAddress else address.isInternetAddress()

    private fun checkLiteral(host: String) {
        // OkHttp skips Dns.lookup for IP literals; apply exactly the same policy
        // before opening a socket, including after each redirect.
        if (':' in host || host.all { it in '0'..'9' || it == '.' }) {
            if (!permitted(InetAddress.getByName(host))) throw UnsupportedRanges()
        }
    }

    private val client = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .connectionPool(ConnectionPool(16, 20, TimeUnit.SECONDS))
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = Dns.SYSTEM.lookup(hostname)
                if (addresses.isEmpty() || !addresses.all(::permitted)) {
                    throw UnknownHostException("Not a public playback source")
                }
                return addresses
            }
        })
        .eventListener(object : EventListener() {
            override fun connectionAcquired(call: Call, connection: Connection) {
                call.request().tag(HeaderProbe::class.java)?.acquired(connection)
            }

            override fun requestHeadersEnd(call: Call, request: Request) {
                call.request().tag(HeaderProbe::class.java)?.requestWritten()
            }

            override fun responseHeadersEnd(call: Call, response: Response) {
                call.request().tag(HeaderProbe::class.java)?.responseReceived()
            }

            override fun callEnd(call: Call) { calls.remove(call) }
            override fun callFailed(call: Call, ioe: IOException) { calls.remove(call) }
        })
        .build()

    fun open(source: NetworkSource): Response {
        val response = fetch(source).second
        if (response.code != 200) {
            response.close()
            throw UnsupportedRanges()
        }
        return response
    }

    /** An empty HTTP GET on this pool. Only the diagnostic tags calls for timing. */
    fun timeEmptyGet(source: NetworkSource, timed: Boolean = true): HeaderTiming {
        val timing = HeaderProbe(if (timed) latencyNanoTime else null)
        fetch(source, headerProbe = timing).second.use { response ->
            val body = response.body ?: throw IOException()
            if (body.byteStream().read() != -1) throw IOException()
        }
        return timing.timing()
    }

    fun probe(source: NetworkSource): RangeResource {
        val (resolved, response) = fetch(source, "bytes=0-" + (PROBE_BYTES - 1), probe = true)
        return response.use {
            val size = it.checkedSize(0, PROBE_BYTES - 1)
            if (!it.isProgressiveVideo() || it.body?.source()?.readByteArray(PROBE_BYTES)?.size != PROBE_BYTES.toInt() ||
                it.body?.source()?.exhausted() != true
            ) throw UnsupportedRanges()
            val strong = it.header("ETag")?.takeIf { value ->
                value.length in 2..512 && value.first() == '"' && value.last() == '"' &&
                    value.drop(1).dropLast(1).none { c -> c == '"' || c <= ' ' || c >= '\u007f' }
            }
            val modified = it.header("Last-Modified")?.takeIf { value ->
                runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME) }.isSuccess
            }
            // Never silently assemble chunks from two representations after a redirect/change.
            val validator = strong ?: modified ?: throw UnsupportedRanges()
            val key = if (strong != null) "ETag" else "Last-Modified"
            if (it.headers.values(key).size != 1) throw UnsupportedRanges()
            val type = it.header("Content-Type").orEmpty().substringBefore(';').lowercase().trim()
            RangeResource(resolved, size, validator, key, type.takeIf { mime ->
                mime in setOf("video/mp4", "video/webm", "video/x-matroska", "video/x-msvideo", "video/quicktime")
            } ?: "application/octet-stream")
        }
    }

    fun range(resource: RangeResource, start: Long, endInclusive: Long): Response {
        if (start !in 0..endInclusive || endInclusive >= resource.size) throw UnsupportedRanges()
        val response = fetch(resource.source, "bytes=$start-$endInclusive", resource.validator).second
        try {
            if (response.checkedSize(start, endInclusive) != resource.size ||
                response.headers.values(resource.validatorHeader) != listOf(resource.validator) ||
                isManifest(response.header("Content-Type").orEmpty())
            ) throw UnsupportedRanges()
            return response
        } catch (e: Exception) {
            response.close()
            throw e
        }
    }

    private fun fetch(
        initial: NetworkSource,
        range: String? = null,
        validator: String? = null,
        probe: Boolean = false,
        headerProbe: HeaderProbe? = null,
    ): Pair<NetworkSource, Response> {
        var source = initial
        val probeDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        repeat(5) {
            if (closed.get()) throw IOException("Cancelled")
            checkLiteral(source.url.host)
            // Do not silently bypass a user's configured proxy.
            if (!allowLoopback && ProxySelector.getDefault()?.select(source.url.toUri())
                    ?.any { it.type() != Proxy.Type.DIRECT } == true
            ) throw UnsupportedRanges()
            val request = Request.Builder().url(source.url).apply {
                source.headers.forEach { (key, value) -> header(key, value) }
                header("Accept-Encoding", "identity")
                if (headerProbe != null) tag(HeaderProbe::class.java, headerProbe)
                if (range != null) header("Range", range)
                if (validator != null) header("If-Range", validator)
            }.build()
            val call = client.newCall(request)
            if (probe) {
                val remaining = probeDeadline - System.nanoTime()
                if (remaining <= 0L) throw IOException("Probe timed out")
                call.timeout().timeout(remaining, TimeUnit.NANOSECONDS)
            }
            calls.add(call)
            if (closed.get()) {
                calls.remove(call)
                call.cancel()
                throw IOException("Cancelled")
            }
            val response = call.execute()
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                response.use {
                    // After pinning the representation do not follow a second target.
                    if (validator != null) throw UnsupportedRanges()
                    source = source.redirect(it.header("Location") ?: throw UnsupportedRanges())
                }
            } else {
                val expectedStatus = if (range == null) 200 else 206
                if (response.code != expectedStatus ||
                    response.headers.values("Content-Encoding").any { !it.equals("identity", true) }
                ) {
                    // Do not drain a full response when the server ignores Range.
                    call.cancel()
                    response.close()
                    if (response.code in setOf(401, 403, 407, 423, 428, 429, 503)) throw RateLimited(response.code)
                    throw UnsupportedRanges(response.code.takeIf { it != expectedStatus })
                }
                return source to response
            }
        }
        throw UnsupportedRanges()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        calls.forEach { it.cancel() }
        client.connectionPool.evictAll()
    }
}
