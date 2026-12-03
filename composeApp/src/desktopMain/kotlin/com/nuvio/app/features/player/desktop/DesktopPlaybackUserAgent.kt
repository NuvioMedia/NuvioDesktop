package com.nuvio.app.features.player.desktop

import java.net.URI
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal object DesktopPlaybackUserAgent {
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"
    const val FALLBACK_USER_AGENT = "NuvioPlayer/1.0"
    private val UA_REJECTION_CODES = setOf(428, 403)
    private const val FALLBACK_UA_HOSTS_MAX = 64

    private val fallbackUaHosts: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun isBrowserUserAgent(userAgent: String?): Boolean =
        userAgent?.trim()?.startsWith("Mozilla/", ignoreCase = true) == true

    fun userAgent(headers: Map<String, String>): String? =
        headers.entries
            .firstOrNull { it.key.trim().equals("User-Agent", ignoreCase = true) && it.value.isNotBlank() }
            ?.value
            ?.trim()

    fun withDefaultUserAgent(headers: Map<String, String>): Map<String, String> {
        if (userAgent(headers) != null) return headers
        return headers + ("User-Agent" to DEFAULT_USER_AGENT)
    }

    fun withFallbackUserAgent(headers: Map<String, String>): Map<String, String> {
        val updated = LinkedHashMap<String, String>(headers.size + 1)
        headers.forEach { (key, value) ->
            if (!key.trim().equals("User-Agent", ignoreCase = true)) updated[key] = value
        }
        updated["User-Agent"] = FALLBACK_USER_AGENT
        return updated
    }

    fun usesFallbackForHost(url: String, headers: Map<String, String>): Boolean =
        isFallbackUserAgentHost(url) && isBrowserUserAgent(userAgent(headers))

    fun retryHeaders(
        httpStatus: Int?,
        sentHeaders: Map<String, String>,
        requestedHeaders: Map<String, String>,
        fallbackFromHostCache: Boolean,
        alreadyRetried: Boolean,
    ): Map<String, String>? {
        if (alreadyRetried || httpStatus !in UA_REJECTION_CODES) return null
        if (fallbackFromHostCache) return requestedHeaders
        if (!isBrowserUserAgent(userAgent(sentHeaders))) return null
        return withFallbackUserAgent(requestedHeaders)
    }

    fun isFallbackUserAgentHost(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return host in fallbackUaHosts
    }

    fun rememberFallbackUserAgentHost(url: String) {
        val host = hostOf(url) ?: return
        if (isLoopbackHost(host)) return
        if (fallbackUaHosts.size >= FALLBACK_UA_HOSTS_MAX) fallbackUaHosts.clear()
        fallbackUaHosts.add(host)
    }

    fun forgetFallbackUserAgentHost(url: String) {
        val host = hostOf(url) ?: return
        fallbackUaHosts.remove(host)
    }

    fun clearFallbackUserAgentHostsForTest() {
        fallbackUaHosts.clear()
    }

    private fun hostOf(url: String): String? =
        runCatching { URI(url.trim()).host }
            .getOrNull()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotBlank() }

    private fun isLoopbackHost(host: String): Boolean =
        host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
}
