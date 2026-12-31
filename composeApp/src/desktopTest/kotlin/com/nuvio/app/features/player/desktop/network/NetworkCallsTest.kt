package com.nuvio.app.features.player.desktop.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NetworkCallsTest {
    @Test
    fun onlyProgressiveHttpMayOptIn() {
        listOf(
            "file:///video.mkv", "C:\\movie.mp4", "https://host/master.m3u8?x=1",
            "https://host/manifest.mpd", "http://host/watch?type=hls",
            "https://host/file.%6d3u8", "magnet:?xt=a", "https://host/a#time",
            "https://user:pass@host/video", "http://host/v\nextra",
        ).forEach { assertNull(NetworkSource.parse(it)) }
        assertNull(NetworkSource.parse("https://host/movie", mapOf("X" to "unsafe\r\nextra")))
        assertTrue(supportsProgressivePath(null, emptyMap(), null, null, false))
        assertTrue(supportsProgressivePath("video/mp4", emptyMap(), null, null, false))
        listOf("DASH", "HLS", "application/vnd.apple.mpegurl", "video/MP2T", "torrent").forEach {
            assertFalse(supportsProgressivePath(it, emptyMap(), null, null, false))
        }
        assertFalse(supportsProgressivePath(null, mapOf("content-type" to "application/dash+xml"), null, null, false))
        assertFalse(supportsProgressivePath(null, emptyMap(), "clear", null, false))
        assertFalse(supportsProgressivePath(null, emptyMap(), null, "audio", false))
        assertFalse(supportsProgressivePath(null, emptyMap(), null, null, true))
    }

    @Test
    fun safeHeadersSurviveOnlyWithinOneOrigin() {
        val initial = requireNotNull(NetworkSource.parse(
            "https://media.example/video?opaque=fixture",
            mapOf(
                "Cookie" to "fixture", "Authorization" to "fixture", "X-API-Key" to "fixture",
                "Range" to "bad", "if-Range" to "bad", "Host" to "bad", "Proxy-Authorization" to "bad",
            ),
        ))
        assertEquals(3, initial.headers.size)
        assertSame(initial.headers, initial.redirect("/another").headers)
        assertTrue(initial.redirect("https://cdn.example/media").headers.isEmpty())
        assertTrue(initial.redirect("https://media.example:8443/media").headers.isEmpty())
        assertFailsWith<UnsupportedRanges> { initial.redirect("http://media.example/media") }
        assertFailsWith<UnsupportedRanges> { initial.redirect("/hls/master") }
        assertFalse(initial.toString().contains("fixture"))
        assertFalse(PlayedStream(initial, null).toString().contains("fixture"))
    }

    @Test
    fun redirectStripsCustomAndStandardCredentialsOnTheWire() {
        LocalVideoServer { request ->
            assertNull(request.requestHeaders.getFirst("Authorization"))
            assertNull(request.requestHeaders.getFirst("X-Private"))
            assertNull(request.requestHeaders.getFirst("Cookie"))
            assertEquals("identity", request.requestHeaders.getFirst("Accept-Encoding"))
            request.media()
        }.use { destination ->
            LocalVideoServer { request ->
                assertEquals("fixture", request.requestHeaders.getFirst("Authorization"))
                request.responseHeaders.add("Location", destination.url)
                request.sendResponseHeaders(302, -1)
            }.use { initial ->
                val headers = mapOf("Authorization" to "fixture", "X-Private" to "fixture", "Cookie" to "fixture")
                NetworkCalls(allowLoopback = true).use { client ->
                    val resource = client.probe(initial.source(headers))
                    client.range(resource, 500L, 749L).use { assertEquals(250, it.body!!.bytes().size) }
                }
                assertEquals(1, initial.calls.size)
                assertEquals(2, destination.calls.size)
            }
        }
    }

    @Test
    fun productionTransportDoesNotContactLocalServices() {
        LocalVideoServer().use { local ->
            NetworkCalls().use { network ->
                assertFailsWith<IOException> { network.probe(local.source()) }
            }
            assertTrue(local.calls.isEmpty())
        }
    }

    @Test
    fun aPlausibleHeaderAloneIsNotSufficient() {
        val bad = listOf<(com.sun.net.httpserver.HttpExchange) -> Unit>(
            { it.responseHeaders.add("Accept-Ranges", "bytes"); it.media(status = 200) },
            { it.media(status = 416) },
            { it.media(contentRange = "bytes 0-4095/*") },
            { it.media(contentRange = "bytes 0-4095/4095") },
            { it.media(contentRange = "bytes 1-4096/4097") },
            { it.media(etag = null) },
            { it.media(etag = "W/\"weak\"") },
            { it.media(type = "text/html") },
            { it.media(type = "application/dash+xml") },
            { it.media(transform = { _, length -> "#EXTM3U".toByteArray().copyOf(length) }) },
            { it.responseHeaders.add("Content-Encoding", "gzip"); it.media() },
            { it.media(chunked = true, transform = { _, length -> sample(0, length - 1) }) },
            { it.media(chunked = true, transform = { _, length -> sample(0, length + 1) }) },
        )
        bad.forEach { responder ->
            LocalVideoServer(responder).use { server ->
                NetworkCalls(allowLoopback = true).use { transport ->
                    assertFailsWith<IOException> { transport.probe(server.source()) }
                }
                assertEquals(listOf(FIRST_PROBE), server.calls.toList())
            }
        }
    }

    @Test
    fun correctedLastModifiedAndConditionalRangeAreChecked() {
        val date = "Mon, 14 Dec 2026 10:00:00 GMT"
        LocalVideoServer { request ->
            if (request.requestHeaders.getFirst("Range") != FIRST_PROBE) {
                assertEquals(date, request.requestHeaders.getFirst("If-Range"))
            }
            request.responseHeaders.add("Last-Modified", date)
            request.media(etag = null, chunked = true)
        }.use { server ->
            NetworkCalls(allowLoopback = true).use { transport ->
                val resource = transport.probe(server.source())
                transport.range(resource, 100, 599).use { assertEquals(500, it.body!!.bytes().size) }
            }
        }
    }

    @Test
    fun changedRepresentationsCannotBeJoined() {
        val bad = listOf<(com.sun.net.httpserver.HttpExchange) -> Unit>(
            { it.media(etag = "\"changed\"") },
            { it.media(total = FIXTURE_BYTES + 1L) },
            { it.media(status = 200) },
            { it.media(status = 429) },
            { it.media(type = "application/vnd.apple.mpegurl") },
            { it.responseHeaders.add("Location", "/different"); it.sendResponseHeaders(307, -1) },
        )
        bad.forEach { responder ->
            LocalVideoServer { request ->
                if (request.requestHeaders.getFirst("Range") == FIRST_PROBE) {
                    request.media()
                } else {
                    assertEquals(VALIDATOR, request.requestHeaders.getFirst("If-Range"))
                    responder(request)
                }
            }.use { server ->
                NetworkCalls(allowLoopback = true).use { transport ->
                    val resource = transport.probe(server.source())
                    assertFailsWith<IOException> { transport.range(resource, 4096L, 8191L).close() }
                }
                assertEquals(2, server.calls.size)
            }
        }
    }

    @Test
    fun lastPlayedOnlyRecordsLoadedVideoInCurrentSession() {
        var time = 0L
        var valid = true
        val memory = StreamMemory({ time })
        val target = requireNotNull(NetworkSource.parse("https://video.example/synthetic"))
        fun route(source: NetworkSource?) = NetworkPlayback(
            source, NetworkOptions(), memory, { valid }, { error("Disabled") }, { error("Unexpected") },
        )
        route(target).use {
            assertNull(it.prepare())
            assertNull(memory.current())
            it.onFrame(0)
            assertNull(memory.current()?.durationMs)
            it.onFrame(10_000)
            val actual = memory.current()
            assertEquals(10_000L, actual?.durationMs)
            it.onFrame(10_000)
            assertSame(actual, memory.current())
        }
        valid = false
        assertNull(memory.current())
        valid = true
        assertNull(memory.current())
        route(target).use { it.onFrame(1) }
        time += TimeUnit.MINUTES.toNanos(31)
        assertNull(memory.current())
        route(target).use { it.onFrame(1) }
        route(null).use { it.onFrame(1) }
        assertNull(memory.current())
    }
}
