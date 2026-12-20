package com.nuvio.app.features.home.components

import com.nuvio.app.core.storage.DesktopStorage
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CollectionCardGifFetchTest {
    @Test
    fun temporaryHttpFailureDoesNotPreventTheNextLoad() = runBlocking {
        withGifFixture(firstStatus = 503) { url, requests, cacheFile ->
            assertNull(loadDesktopGifCodec(url))
            assertFalse(Files.exists(cacheFile), "An HTTP error body was saved as animation data")

            assertEquals(2, assertNotNull(loadDesktopGifCodec(url)).frameDelaysMs.size)
            assertEquals(2, requests.get())
            assertContentEquals(gif, Files.readAllBytes(cacheFile))
        }
    }

    @Test
    fun previouslyCachedErrorBodyIsReplacedWithValidAnimation() = runBlocking {
        withGifFixture { url, requests, cacheFile ->
            Files.createDirectories(cacheFile.parent)
            Files.writeString(cacheFile, "Service unavailable")
            assertEquals(2, assertNotNull(loadDesktopGifCodec(url)).frameDelaysMs.size)
            assertEquals(1, requests.get())
            assertContentEquals(gif, Files.readAllBytes(cacheFile))
        }
    }

    @Test
    fun cancellingAnAwaiterLeavesTheFetchShared() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        withGifFixture(beforeResponse = {
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
        }) { url, requests, _ ->
            coroutineScope {
                try {
                    val first = async(start = CoroutineStart.UNDISPATCHED) { loadDesktopGifCodec(url) }
                    assertTrue(started.await(10, TimeUnit.SECONDS), "The first request did not reach the server")
                    first.cancelAndJoin()
                    val second = async(start = CoroutineStart.UNDISPATCHED) { loadDesktopGifCodec(url) }

                    release.countDown()
                    assertNotNull(second.await())
                    assertEquals(1, requests.get())
                } finally {
                    release.countDown()
                }
            }
        }
    }

    @Test
    fun staticSingleFrameImageIsNotSavedToGifDiskCacheOrRefetchedPastCodecLimit() = runBlocking {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/static/") { exchange ->
            requests.incrementAndGet()
            exchange.sendResponseHeaders(200, staticPng.size.toLong())
            exchange.responseBody.use { it.write(staticPng) }
        }
        server.start()
        val baseUrl = "http://127.0.0.1:${server.address.port}/static"
        val urls = (0 until 20).map { "$baseUrl/$it.png" }
        try {
            urls.forEach { url ->
                assertNull(loadDesktopGifCodec(url))
                val key = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                val cacheFile = DesktopStorage.cacheDir.resolve("gif-cache").resolve("$key.gif")
                assertFalse(Files.exists(cacheFile), "Static single-frame image should not consume gif-cache disk slots")
            }
            assertEquals(20, requests.get())

            // Revisiting the earliest URL after loading >15 static cards must not re-fetch it.
            assertNull(loadDesktopGifCodec(urls.first()))
            assertEquals(20, requests.get(), "Earlier static URL was evicted after 15 cards and re-fetched")
        } finally {
            server.stop(0)
        }
    }

    private suspend fun withGifFixture(
        firstStatus: Int = 200,
        beforeResponse: () -> Unit = {},
        check: suspend (String, AtomicInteger, Path) -> Unit,
    ) {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/collection.gif") { exchange ->
            val status = if (requests.getAndIncrement() == 0) firstStatus else 200
            beforeResponse()
            val body = if (status == 200) gif else "Service unavailable".encodeToByteArray()
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/collection.gif"
        val key = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val cacheFile = DesktopStorage.cacheDir.resolve("gif-cache").resolve("$key.gif")
        try {
            check(url, requests, cacheFile)
        } finally {
            server.stop(0)
            Files.deleteIfExists(cacheFile)
        }
    }

    private val gif = Base64.getDecoder().decode(
        "R0lGODlhAgACAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAFAAAACwAAAAAAgACAAAIBgABCAQQEAAh+QQBFAABACwAAAAAAgACAIEAgAAAAAAAAAAAAAAIBgABCAQQEAA7",
    )

    // Minimal valid 1x1 single-frame PNG.
    private val staticPng = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2dIAAAAASUVORK5CYII=",
    )
}
