package com.nuvio.app.features.addons

import com.sun.net.httpserver.HttpServer
import okhttp3.Request
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DesktopHttpClientCacheTest {

    @Test
    fun desktopHttpClientConfiguresDiskCache() {
        assertNotNull(desktopHttpClient.cache, "desktopHttpClient should configure an OkHttp disk cache")
    }

    @Test
    fun repeatCacheableGetServesFromDiskCacheAndForceRefreshBypassesIt() {
        val cacheDir = Files.createTempDirectory("nuvio-desktop-http-cache-test")
        val requests = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/catalog.json") { exchange ->
            val count = requests.incrementAndGet()
            val body = """{"count":$count}""".encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.responseHeaders.add("Cache-Control", "public, max-age=300")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val client = buildDesktopHttpClient(cacheDir = cacheDir)
        try {
            val url = "http://127.0.0.1:${server.address.port}/catalog.json"
            val first = client.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() }
            val second = client.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() }

            assertEquals("""{"count":1}""", first)
            assertEquals("""{"count":1}""", second)
            assertEquals(1, requests.get(), "Second cacheable GET should hit disk cache")

            // Match fetchAddonResponseText(forceRefresh = true) which sets Cache-Control: no-cache.
            val refreshed = client.newCall(
                Request.Builder().url(url).header("Cache-Control", "no-cache").build(),
            ).execute().use { it.body?.string() }

            assertEquals("""{"count":2}""", refreshed)
            assertEquals(2, requests.get(), "forceRefresh should bypass disk cache")
        } finally {
            server.stop(0)
            client.cache?.close()
            cacheDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun errorResponsesAreNotCached() {
        val cacheDir = Files.createTempDirectory("nuvio-desktop-http-error-cache-test")
        val requests = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/flaky.json") { exchange ->
            val attempt = requests.incrementAndGet()
            val status = if (attempt == 1) 500 else 200
            val body = if (status == 200) """{"ok":true}""".encodeToByteArray() else "error".encodeToByteArray()
            exchange.responseHeaders.add("Cache-Control", "public, max-age=300")
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val client = buildDesktopHttpClient(cacheDir = cacheDir)
        try {
            val url = "http://127.0.0.1:${server.address.port}/flaky.json"
            val firstCode = client.newCall(Request.Builder().url(url).build()).execute().use { it.code }
            val secondCode = client.newCall(Request.Builder().url(url).build()).execute().use { it.code }

            assertEquals(500, firstCode)
            assertEquals(200, secondCode)
            assertEquals(2, requests.get())
        } finally {
            server.stop(0)
            client.cache?.close()
            cacheDir.toFile().deleteRecursively()
        }
    }
}
