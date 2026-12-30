package com.nuvio.app.features.discordrpc

import co.touchlab.kermit.Logger
import com.nuvio.app.core.ui.AppPresenceState
import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.features.settings.DiscordRichPresenceRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.Locale

internal class DiscordDisconnected : Exception()

// Publishes each distinct presence update. Throws DiscordDisconnected when the connection drops.
internal suspend fun DiscordIpcClient.publishPresence(
    snapshots: Flow<PresenceSnapshot?>,
    onPublished: (DiscordActivity) -> Unit,
) {
    var last: DiscordActivity? = null
    snapshots.collect { snapshot ->
        val activity = snapshot?.toDiscordActivity() ?: IdleActivity
        if (activity == last) return@collect
        val result = publishActivity(activity)
        if (result == SetActivityResult.Disconnected) throw DiscordDisconnected()
        // Remember it even when refused, so the same payload is not re-sent on every update.
        last = activity
        onPublished(activity)
    }
}

private const val ReconnectDelayMs = 15_000L

// Discord activity type: 0 = Playing, 2 = Listening, 3 = Watching, 5 = Competing.
// Nuvio is a media app, so every presence it publishes is a Watching one -- including the menus,
// where Discord renders "Watching Nuvio" instead of the default "Playing Nuvio" (a game).
private const val WatchingActivityType = 3

internal object DiscordPresenceManager {
    private val log = Logger.withTag("DiscordPresenceManager")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = DiscordIpcClient(DiscordConfig.CLIENT_ID)
    private var syncJob: Job? = null
    private var lastActivity: DiscordActivity? = null

    fun start() {
        if (DiscordConfig.CLIENT_ID.isBlank()) return
        DiscordRichPresenceRepository.ensureLoaded()
        scope.launch {
            DiscordRichPresenceRepository.enabled.collectLatest { enabled ->
                if (enabled) startSync() else stopSync()
            }
        }
    }

    fun shutdown() {
        runBlocking { stopSync() }
    }

    private suspend fun startSync() {
        syncJob?.cancel()
        syncJob = scope.launch {
            while (isActive) {
                val connected = client.connect()
                if (connected) {
                    lastActivity = null
                    try {
                        client.publishPresence(AppPresenceState.current) { lastActivity = it }
                    } catch (e: DiscordDisconnected) {
                        log.d { "Discord IPC disconnected, retrying" }
                    }
                }
                delay(ReconnectDelayMs)
            }
        }
    }

    private suspend fun stopSync() {
        syncJob?.cancel()
        syncJob = null
        if (lastActivity != null) client.setActivity(null)
        delay(300L)
        lastActivity = null
        client.disconnect()
    }
}

// Shown when nothing has been published yet, so the profile still reads "Watching Nuvio".
private val IdleActivity = DiscordActivity(
    type = WatchingActivityType,
    details = "Browsing Nuvio",
)

private fun String.toDiscordEpisodeLabel(): String {
    val match = Regex("""S(\d+)E(\d+)(?:\s*-\s*(.*))?""").matchEntire(trim())
        ?: return this
    val season = match.groupValues[1]
    val episode = match.groupValues[2]
    val title = match.groupValues.getOrNull(3).orEmpty().trim()
    return if (title.isBlank()) "S$season, E$episode" else "S$season, E$episode: $title"
}


// Discord refuses the whole activity (evt=ERROR) when a text field is outside 2..128 characters
// or an image key/URL is longer than 300 characters (SET_ACTIVITY schema of discord/embedded-app-sdk).
private const val MaxActivityTextLength = 128
private const val MaxActivityImageLength = 300
private const val PausedSuffix = " • Paused"

internal fun String?.toDiscordActivityText(maxLength: Int = MaxActivityTextLength): String? {
    val text = this?.trim().orEmpty()
    if (text.isEmpty()) return null
    val clamped = if (text.length > maxLength) {
        // Cut on a code point boundary: a split surrogate pair would be sent as "?".
        val cut = text.take(maxLength - 1).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
        cut.trimEnd() + "…"
    } else {
        text
    }
    return clamped.padEnd(2)
}

private val PreferredImageQueryKeys = setOf(
    "url", "u", "src", "image", "img", "poster", "target", "uri", "file", "link",
)
private val IgnoredImageQueryKeys = setOf(
    "referer", "referrer", "origin", "redirect", "callback", "return", "return_url", "next",
)

internal fun String?.toDiscordActivityImage(): String? {
    var candidate = this?.trim()?.takeIf { it.isValidHttpUrl() } ?: return null
    repeat(2) {
        val host = candidate.extractHost() ?: return null
        if (!isNonPublicHost(host)) {
            return candidate.takeIf { it.length <= MaxActivityImageLength }
        }
        candidate = candidate.unwrapEmbeddedHttpUrl()?.takeIf { it.isValidHttpUrl() } ?: return null
    }
    val finalHost = candidate.extractHost() ?: return null
    return candidate.takeIf { !isNonPublicHost(finalHost) && it.length <= MaxActivityImageLength }
}

private fun String.isHttpUrl(): Boolean =
    startsWith("https://", ignoreCase = true) || startsWith("http://", ignoreCase = true)

private fun String.isValidHttpUrl(): Boolean =
    isHttpUrl() && none { ch -> ch <= ' ' || ch == '\u007F' }

private fun String.extractHost(): String? {
    val schemeEnd = indexOf("://")
    if (schemeEnd < 0) return null
    val authorityStart = schemeEnd + 3
    val authorityEnd = indexOfAny(charArrayOf('/', '?', '#'), startIndex = authorityStart).let {
        if (it < 0) length else it
    }
    val rawAuthority = substring(authorityStart, authorityEnd)
    if (rawAuthority.isEmpty() || rawAuthority.contains('\\') || rawAuthority.any { it <= ' ' || it == '\u007F' }) {
        return null
    }
    val parsed = runCatching { URI(this).host }.getOrNull()?.takeIf { it.isNotBlank() }
    if (parsed != null) return parsed.trim('[', ']').trimEnd('.').lowercase(Locale.ROOT)
    val hostPort = rawAuthority.substringAfterLast('@')
    if (hostPort.isEmpty()) return null
    return if (hostPort.startsWith("[")) {
        val closeIdx = hostPort.indexOf(']')
        if (closeIdx <= 1) null else hostPort.substring(1, closeIdx).lowercase(Locale.ROOT)
    } else {
        hostPort.substringBefore(':').trimEnd('.').takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
    }
}

private fun String.unwrapEmbeddedHttpUrl(): String? {
    val withoutFragment = substringBefore('#')
    val schemeEnd = withoutFragment.indexOf("://")
    if (schemeEnd < 0) return null
    val pathStart = withoutFragment.indexOfAny(charArrayOf('/', '?'), startIndex = schemeEnd + 3)
    if (pathStart < 0) return null
    val rest = withoutFragment.substring(pathStart)

    val queryIndex = rest.indexOf('?')
    val rawPath = if (queryIndex >= 0) rest.substring(0, queryIndex) else rest

    // 1. Literal embedded URL in path (e.g. /poster-cache/poster/https://cdn.example/img.jpg?w=500).
    val literalInPath = listOf("https://", "http://")
        .map { rawPath.indexOf(it, ignoreCase = true) }
        .filter { it >= 0 }
        .minOrNull()
    if (literalInPath != null) {
        return rest.substring(literalInPath).trim().takeIf { it.isValidHttpUrl() }
    }

    // 2. Percent-encoded embedded URL in path (stop at next literal '/' when inner slashes are '%2F'-encoded).
    val encodedMatch = listOf("https%3a%2f%2f", "http%3a%2f%2f")
        .mapNotNull { prefix ->
            val idx = rawPath.indexOf(prefix, ignoreCase = true)
            if (idx >= 0) idx to prefix.length else null
        }
        .minByOrNull { it.first }
    if (encodedMatch != null) {
        val (encodedIndex, schemeLen) = encodedMatch
        val nextSlash = rawPath.indexOf('/', startIndex = encodedIndex + schemeLen)
        val hasEncodedInnerSlash = rawPath.indexOf("%2f", startIndex = encodedIndex + schemeLen, ignoreCase = true)
            .let { it >= 0 && (nextSlash < 0 || it < nextSlash) }
        val encodedSegment = if (hasEncodedInnerSlash && nextSlash >= 0) {
            rawPath.substring(encodedIndex, nextSlash)
        } else {
            rawPath.substring(encodedIndex)
        }
        val decoded = percentDecodeUtf8(encodedSegment)?.trim()
        if (decoded != null && decoded.isValidHttpUrl()) return decoded
    }

    // 3. Query-parameter embedded URL, preferring image/target keys and skipping non-image keys.
    if (queryIndex >= 0) {
        val pairs = rest.substring(queryIndex + 1).split('&').mapNotNull { pair ->
            val eqIdx = pair.indexOf('=')
            if (eqIdx < 0) return@mapNotNull null
            val key = pair.substring(0, eqIdx).trim().lowercase(Locale.ROOT)
            val rawValue = pair.substring(eqIdx + 1).trim()
            if (rawValue.isEmpty()) null else key to rawValue
        }
        fun decodeQueryUrl(rawValue: String): String? {
            if (rawValue.isValidHttpUrl()) return rawValue
            return percentDecodeUtf8(rawValue)?.trim()?.takeIf { it.isValidHttpUrl() }
        }
        for ((key, rawValue) in pairs) {
            if (key in PreferredImageQueryKeys) {
                decodeQueryUrl(rawValue)?.let { return it }
            }
        }
        for ((key, rawValue) in pairs) {
            if (key !in PreferredImageQueryKeys && key !in IgnoredImageQueryKeys) {
                decodeQueryUrl(rawValue)?.let { return it }
            }
        }
    }

    return null
}

private fun percentDecodeUtf8(input: String): String? {
    val out = ByteArrayOutputStream(input.length)
    var i = 0
    while (i < input.length) {
        val ch = input[i]
        if (ch == '%') {
            if (i + 2 >= input.length) return null
            val hi = input[i + 1].digitToIntOrNull(16) ?: return null
            val lo = input[i + 2].digitToIntOrNull(16) ?: return null
            out.write((hi shl 4) or lo)
            i += 3
        } else if (ch.isHighSurrogate() && i + 1 < input.length && input[i + 1].isLowSurrogate()) {
            out.write(input.substring(i, i + 2).toByteArray(Charsets.UTF_8))
            i += 2
        } else {
            out.write(ch.toString().toByteArray(Charsets.UTF_8))
            i += 1
        }
    }
    return out.toString(Charsets.UTF_8)
}

private fun isNonPublicHost(host: String): Boolean {
    if (host.isEmpty() ||
        host == "localhost" ||
        host.endsWith(".localhost") ||
        host.endsWith(".local") ||
        host.endsWith(".localdomain") ||
        host.endsWith(".lan") ||
        host.endsWith(".home") ||
        host.endsWith(".home.arpa") ||
        host.endsWith(".internal") ||
        host.endsWith(".ts.net")
    ) {
        return true
    }

    if (host.contains(':')) {
        val bytes = parseIpv6Bytes(host.substringBefore('%')) ?: return true
        return isNonPublicIpv6Bytes(bytes)
    }

    if (!host.contains('.')) return true

    val parts = host.split('.')
    parseIpv4Bytes(host, allowOctal = true)?.let { if (isNonPublicIpv4Bytes(it)) return true }
    parseIpv4Bytes(host, allowOctal = false)?.let { if (isNonPublicIpv4Bytes(it)) return true }
    if (parts.all { it.isNotEmpty() && it.all(Char::isDigit) } && parseIpv4Bytes(host, allowOctal = false) == null) {
        return true
    }

    return false
}

private fun parseIpv4Part(part: String, allowOctal: Boolean): Long? {
    if (part.isEmpty()) return null
    return when {
        part.startsWith("0x", ignoreCase = true) -> {
            if (part.length <= 2) null else part.substring(2).toLongOrNull(16)
        }
        allowOctal && part.length > 1 && part[0] == '0' -> part.substring(1).toLongOrNull(8)
        else -> part.toLongOrNull(10)
    }?.takeIf { it >= 0L }
}

private fun parseIpv4Bytes(host: String, allowOctal: Boolean = true): ByteArray? {
    val parts = host.split('.')
    if (parts.size !in 1..4) return null
    val values = parts.map { parseIpv4Part(it, allowOctal) ?: return null }
    val addr: Long = when (values.size) {
        1 -> {
            if (values[0] > 0xFFFF_FFFFL) return null
            values[0]
        }
        2 -> {
            if (values[0] > 0xFFL || values[1] > 0xFF_FFFFL) return null
            (values[0] shl 24) or values[1]
        }
        3 -> {
            if (values[0] > 0xFFL || values[1] > 0xFFL || values[2] > 0xFFFFL) return null
            (values[0] shl 24) or (values[1] shl 16) or values[2]
        }
        else -> {
            if (values.any { it > 0xFFL }) return null
            (values[0] shl 24) or (values[1] shl 16) or (values[2] shl 8) or values[3]
        }
    }
    return byteArrayOf(
        ((addr ushr 24) and 0xFFL).toByte(),
        ((addr ushr 16) and 0xFFL).toByte(),
        ((addr ushr 8) and 0xFFL).toByte(),
        (addr and 0xFFL).toByte(),
    )
}

private fun isNonPublicIpv4Bytes(bytes: ByteArray): Boolean {
    val a = bytes[0].toInt() and 0xFF
    val b = bytes[1].toInt() and 0xFF
    val c = bytes[2].toInt() and 0xFF
    return a == 0 ||
        a == 10 ||
        a == 127 ||
        (a == 100 && b in 64..127) ||
        (a == 169 && b == 254) ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 0 && c == 0) ||
        (a == 192 && b == 0 && c == 2) ||
        (a == 192 && b == 168) ||
        (a == 198 && b in 18..19) ||
        (a == 198 && b == 51 && c == 100) ||
        (a == 203 && b == 0 && c == 113) ||
        a >= 224
}

private fun parseIpv6Bytes(rawHost: String): ByteArray? {
    if (rawHost.isEmpty()) return null
    val doubleColonIdx = rawHost.indexOf("::")
    if (doubleColonIdx >= 0 && rawHost.indexOf("::", doubleColonIdx + 2) >= 0) return null

    fun parseHextetGroups(segment: String, allowIpv4: Boolean): List<Int>? {
        if (segment.isEmpty()) return emptyList()
        val tokens = segment.split(':')
        val groups = ArrayList<Int>(tokens.size + 1)
        for (idx in tokens.indices) {
            val token = tokens[idx]
            if (token.isEmpty()) return null
            if (token.contains('.')) {
                if (!allowIpv4 || idx != tokens.lastIndex) return null
                val v4 = parseIpv4Bytes(token) ?: return null
                groups.add(((v4[0].toInt() and 0xFF) shl 8) or (v4[1].toInt() and 0xFF))
                groups.add(((v4[2].toInt() and 0xFF) shl 8) or (v4[3].toInt() and 0xFF))
            } else {
                if (token.length > 4) return null
                val value = token.toIntOrNull(16) ?: return null
                if (value !in 0..0xFFFF) return null
                groups.add(value)
            }
        }
        return groups
    }

    val allGroups: List<Int> = if (doubleColonIdx >= 0) {
        val left = parseHextetGroups(rawHost.substring(0, doubleColonIdx), allowIpv4 = false) ?: return null
        val right = parseHextetGroups(rawHost.substring(doubleColonIdx + 2), allowIpv4 = true) ?: return null
        val missing = 8 - (left.size + right.size)
        if (missing < 1) return null
        left + List(missing) { 0 } + right
    } else {
        val groups = parseHextetGroups(rawHost, allowIpv4 = true) ?: return null
        if (groups.size != 8) return null
        groups
    }

    val bytes = ByteArray(16)
    for (i in 0 until 8) {
        bytes[i * 2] = ((allGroups[i] ushr 8) and 0xFF).toByte()
        bytes[i * 2 + 1] = (allGroups[i] and 0xFF).toByte()
    }
    return bytes
}

private fun isNonPublicIpv6Bytes(bytes: ByteArray): Boolean {
    val allZeroFirst12 = (0 until 12).all { bytes[it] == 0.toByte() }
    val allZeroFirst10 = (0 until 10).all { bytes[it] == 0.toByte() }
    // ::/128 (unspecified) and ::1/128 (loopback)
    if (allZeroFirst12 && bytes[12] == 0.toByte() && bytes[13] == 0.toByte() && bytes[14] == 0.toByte() &&
        (bytes[15] == 0.toByte() || bytes[15] == 1.toByte())
    ) {
        return true
    }
    // ::ffff:0:0/96 (IPv4-mapped) or ::0:0/96 (deprecated IPv4-compatible)
    val isV4Mapped = allZeroFirst10 && bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
    if (isV4Mapped || allZeroFirst12) {
        return isNonPublicIpv4Bytes(bytes.copyOfRange(12, 16))
    }
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    val b2 = bytes[2].toInt() and 0xFF
    val b3 = bytes[3].toInt() and 0xFF
    // fc00::/7 (ULA), fe80::/10 (link-local), fec0::/10 (site-local), ff00::/8 (multicast)
    if ((b0 and 0xFE) == 0xFC) return true
    if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
    if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return true
    if (b0 == 0xFF) return true
    // 2001:db8::/32 (documentation)
    if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return true
    // 100::/64 (discard-only)
    if (b0 == 0x01 && b1 == 0x00 && (2 until 8).all { bytes[it] == 0.toByte() }) return true
    return false
}

// Fallback for an activity Discord refused: drops the fields clients disagree on (custom name, artwork).
private fun DiscordActivity.withoutOptionalFields(): DiscordActivity = copy(name = null, assets = null)

// Keeps the presence in step with the app: when Discord refuses the activity, retry once with only the plain text fields.
internal suspend fun DiscordIpcClient.publishActivity(activity: DiscordActivity): SetActivityResult {
    val result = setActivity(activity)
    if (result != SetActivityResult.Rejected) return result
    return setActivity(activity.withoutOptionalFields())
}

internal fun PresenceSnapshot.toDiscordActivity(): DiscordActivity = when (this) {
    is PresenceSnapshot.Tab -> DiscordActivity(type = WatchingActivityType, details = "Browsing ${tab.name}")
    is PresenceSnapshot.Details -> DiscordActivity(type = WatchingActivityType, details = "Viewing $title".toDiscordActivityText())
    is PresenceSnapshot.Player -> {
        val episode = episodeLabel?.toDiscordEpisodeLabel()
        val displayTitle = title.toDiscordActivityText()
        // Discord expects Unix timestamps in seconds, not milliseconds.
        val startSecs = (System.currentTimeMillis() - positionMs) / 1_000L
        DiscordActivity(
            type = WatchingActivityType,
            name = displayTitle, // Show the media title under the pseudo when the client honors it.
            details = displayTitle, // Always keep the title here as a fallback for clients that ignore `name`.
            state = if (isPlaying) {
                episode.toDiscordActivityText()
            } else {
                // Shorten the episode first so a long label cannot cut the suffix and look like playback.
                episode.toDiscordActivityText(MaxActivityTextLength - PausedSuffix.length)
                    ?.let { "${it.trimEnd()}$PausedSuffix" } ?: "Paused"
            },
            timestamps = if (isPlaying) {
                // start + end -> Discord renders a live progress bar with time remaining.
                DiscordActivityTimestamps(
                    start = startSecs,
                    end = if (durationMs > 0L) startSecs + durationMs / 1_000L else null,
                )
            } else {
                null
            },
            assets = posterUrl.toDiscordActivityImage()?.let { DiscordActivityAssets(largeImage = it, largeText = displayTitle) },
        )
    }
}
