package com.nuvio.app.features.player.desktop

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopPlaybackUserAgentTest {
    private val ua = DesktopPlaybackUserAgent

    @AfterTest
    fun clearHosts() {
        ua.clearFallbackUserAgentHostsForTest()
    }

    @Test
    fun addsBrowserUserAgentWhenAddonSendsNone() {
        val headers = ua.withDefaultUserAgent(mapOf("Referer" to "https://example.com/"))

        assertEquals(DesktopPlaybackUserAgent.DEFAULT_USER_AGENT, headers["User-Agent"])
        assertEquals("https://example.com/", headers["Referer"])
    }

    @Test
    fun keepsAddonUserAgentInAnyCase() {
        val headers = ua.withDefaultUserAgent(mapOf("user-agent" to "AddonAgent/1.0"))

        assertEquals(mapOf("user-agent" to "AddonAgent/1.0"), headers)
    }

    @Test
    fun retriesBrowserUserAgentOnceWithFallbackOn403And428() {
        val requested = ua.withDefaultUserAgent(mapOf("Referer" to "https://example.com/"))

        listOf(403, 428).forEach { status ->
            val retry = ua.retryHeaders(status, requested, requested, fallbackFromHostCache = false, alreadyRetried = false)
            assertEquals(DesktopPlaybackUserAgent.FALLBACK_USER_AGENT, retry?.get("User-Agent"))
            assertEquals("https://example.com/", retry?.get("Referer"))
        }
        assertNull(ua.retryHeaders(403, requested, requested, fallbackFromHostCache = false, alreadyRetried = true))
        assertNull(ua.retryHeaders(404, requested, requested, fallbackFromHostCache = false, alreadyRetried = false))
        assertNull(ua.retryHeaders(null, requested, requested, fallbackFromHostCache = false, alreadyRetried = false))
    }

    @Test
    fun doesNotRetryNonBrowserUserAgent() {
        val requested = mapOf("User-Agent" to "Lavf/60.3.100")

        assertNull(ua.retryHeaders(403, requested, requested, fallbackFromHostCache = false, alreadyRetried = false))
    }

    @Test
    fun cachedHostRejectingFallbackRetriesWithRequestedHeaders() {
        val requested = ua.withDefaultUserAgent(emptyMap())
        val sent = ua.withFallbackUserAgent(requested)

        val retry = ua.retryHeaders(428, sent, requested, fallbackFromHostCache = true, alreadyRetried = false)

        assertEquals(requested, retry)
    }

    @Test
    fun remembersAndForgetsFallbackHosts() {
        val url = "https://CDN.example.com/video/master.m3u8?token=abc"
        val requested = ua.withDefaultUserAgent(emptyMap())

        assertFalse(ua.usesFallbackForHost(url, requested))
        ua.rememberFallbackUserAgentHost(url)
        assertTrue(ua.usesFallbackForHost("https://cdn.example.com/other.mp4", requested))
        assertFalse(ua.usesFallbackForHost(url, mapOf("User-Agent" to "Lavf/60.3.100")))
        ua.forgetFallbackUserAgentHost(url)
        assertFalse(ua.usesFallbackForHost(url, requested))
    }

    @Test
    fun neverRemembersLoopbackHosts() {
        ua.rememberFallbackUserAgentHost("http://127.0.0.1:11470/stream")

        assertFalse(ua.isFallbackUserAgentHost("http://127.0.0.1:11470/stream"))
    }
}
