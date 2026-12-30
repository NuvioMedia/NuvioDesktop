package com.nuvio.app.features.plugins

import com.nuvio.app.features.plugins.runtime.PluginRuntime
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class PluginRuntimeDesktopTest {
    @BeforeTest
    fun resumeSearch() = PluginRuntime.setSearchPaused(false)

    @Test
    fun `scrapers can wait for network responses at the same time`() = runBlocking {
        val requests = CountDownLatch(2)
        val workers = Executors.newFixedThreadPool(2)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = workers
        server.createContext("/") { exchange ->
            exchange.use {
                requests.countDown()
                val status = if (requests.await(5, TimeUnit.SECONDS)) 200 else 504
                exchange.sendResponseHeaders(status, -1)
            }
        }
        server.start()
        try {
            val streams = (1..2).map { id ->
                async {
                    PluginRuntime.executePlugin(
                        code = """
                            module.exports.getStreams = async function(tmdbId) {
                                const response = await fetch("http://127.0.0.1:${server.address.port}/" + tmdbId);
                                return response.ok ? [{ title: "Test", url: "https://example.test/" + tmdbId }] : [];
                            };
                        """.trimIndent(),
                        tmdbId = id.toString(),
                        mediaType = "movie",
                        season = null,
                        episode = null,
                        scraperId = "desktop-fetch-$id",
                    )
                }
            }.awaitAll()
            assertEquals(listOf("https://example.test/1", "https://example.test/2"), streams.map { it.single().url })
        } finally {
            server.stop(0)
            workers.shutdownNow()
        }
    }

    @Test
    fun `desktop runtime executes scraper code`() = runBlocking {
        val results = PluginRuntime.executePlugin(
            code = """
                module.exports.getStreams = async function(tmdbId, mediaType) {
                    return [{
                        title: "Desktop stream " + tmdbId + " " + mediaType,
                        url: "https://example.test/movie.mp4",
                        quality: "1080p",
                        provider: "Desktop Test"
                    }];
                };
            """.trimIndent(),
            tmdbId = "603",
            mediaType = "movie",
            season = null,
            episode = null,
            scraperId = "desktop-runtime-test",
        )

        assertEquals(1, results.size)
        assertEquals("Desktop stream 603 movie", results.single().title)
        assertEquals("https://example.test/movie.mp4", results.single().url)
        assertEquals("1080p", results.single().quality)
        assertEquals("Desktop Test", results.single().provider)
    }

    @Test
    fun `desktop runtime handles concurrent scraper executions`() = runBlocking {
        val results = coroutineScope {
            (0 until 32).map { index ->
                async(Dispatchers.Default) {
                    PluginRuntime.executePlugin(
                        code = """
                            module.exports.getStreams = async function(tmdbId, mediaType) {
                                await Promise.resolve();
                                return [{
                                    title: "Concurrent stream " + tmdbId + " " + mediaType,
                                    url: "https://example.test/" + tmdbId + ".mp4",
                                    provider: "Desktop Stress Test"
                                }];
                            };
                        """.trimIndent(),
                        tmdbId = index.toString(),
                        mediaType = "movie",
                        season = null,
                        episode = null,
                        scraperId = "desktop-runtime-stress-$index",
                    )
                }
            }.awaitAll()
        }

        assertEquals(32, results.size)
        results.forEachIndexed { index, streams ->
            assertEquals(1, streams.size)
            assertEquals("https://example.test/$index.mp4", streams.single().url)
        }
    }
}
