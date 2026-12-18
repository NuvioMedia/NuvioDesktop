package com.nuvio.app.features.streams

import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.usenet.StreamReleaseQuality
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MinimumMovieQualityFilterTest {
    @Test
    fun `quality parser accepts WEBRip and higher labels`() {
        assertEquals(
            StreamReleaseQuality.WEBRIP,
            stream(name = "Movie.2024.1080p.WEBRip.x265").minimumMovieQuality(),
        )
        assertEquals(
            StreamReleaseQuality.WEB_DL,
            stream(name = "Movie.2024.2160p.WEB-DL.DDP5.1").minimumMovieQuality(),
        )
        assertEquals(
            StreamReleaseQuality.BLURAY,
            stream(description = "Movie.2024.1080p.BluRay.x264").minimumMovieQuality(),
        )
        assertEquals(
            StreamReleaseQuality.REMUX,
            stream(name = "Movie.2024.2160p.REMUX").minimumMovieQuality(),
        )
    }

    @Test
    fun `quality parser reads filenames and debrid resolved metadata`() {
        assertEquals(
            StreamReleaseQuality.BLURAY,
            stream(
                behaviorHints = StreamBehaviorHints(filename = "Movie.2024.1080p.BluRay.x264.mkv"),
            ).minimumMovieQuality(),
        )
        assertEquals(
            StreamReleaseQuality.WEBRIP,
            stream(
                clientResolve = StreamClientResolve(title = "Movie.2024.1080p.WEBRip.x265"),
            ).minimumMovieQuality(),
        )
        assertEquals(
            StreamReleaseQuality.WEB_DL,
            stream(
                clientResolve = StreamClientResolve(
                    stream = StreamClientResolveStream(
                        raw = StreamClientResolveRaw(
                            parsed = StreamClientResolveParsed(quality = "WEB-DL"),
                        ),
                    ),
                ),
            ).minimumMovieQuality(),
        )
    }

    @Test
    fun `quality parser rejects CAM and unknown labels`() {
        assertEquals(
            StreamReleaseQuality.CAM,
            stream(name = "Movie.2024.HDCAM.1080p").minimumMovieQuality(),
        )
        assertEquals(
            StreamReleaseQuality.CAM,
            stream(name = "Movie.2024.1080p.WEB-DL", description = "CAM audio").minimumMovieQuality(),
        )
        assertEquals(
            StreamReleaseQuality.UNKNOWN,
            stream(name = "Movie.2024.1080p").minimumMovieQuality(),
        )
        assertFalse(stream(name = "Movie.2024.1080p").hasMinimumMovieQuality())
    }

    @Test
    fun `direct URL is verified only with a 2xx probe`() = runTest {
        val movie = stream(
            name = "Movie.2024.1080p.WEB-DL",
            url = "https://cdn.example.com/movie.mkv",
            behaviorHints = StreamBehaviorHints(
                proxyHeaders = StreamProxyHeaders(request = mapOf("Authorization" to "Bearer token")),
            ),
        )
        var probedHeaders: Map<String, String> = emptyMap()

        assertTrue(
            movie.isVerifiedReproducibleSource(
                probe = { _, headers ->
                    probedHeaders = headers
                    206
                },
            ),
        )
        assertEquals(mapOf("Authorization" to "Bearer token"), probedHeaders)
        assertFalse(
            movie.isVerifiedReproducibleSource(probe = { _, _ -> 404 }),
        )
        assertFalse(
            movie.isVerifiedReproducibleSource(probe = { _, _ -> null }),
        )
    }

    @Test
    fun `CAM and unknown streams are rejected before probing`() = runTest {
        var probes = 0
        val cam = stream(name = "Movie.2024.HDCAM.1080p", url = "https://cdn.example.com/movie.mkv")
        val unknown = stream(name = "Movie.2024.1080p", url = "https://cdn.example.com/movie.mkv")

        assertFalse(cam.isVerifiedReproducibleSource(probe = { _, _ -> probes++; 200 }))
        assertFalse(unknown.isVerifiedReproducibleSource(probe = { _, _ -> probes++; 200 }))
        assertEquals(0, probes)
    }

    @Test
    fun `Usenet torrent and direct debrid sources use their availability checks`() = runTest {
        val usenet = stream(
            name = "Movie.2024.1080p.WEBRip",
            nzbUrl = "https://indexer.example.com/release.nzb",
        )
        assertTrue(usenet.isVerifiedReproducibleSource(usenetAvailable = { true }))
        assertFalse(usenet.isVerifiedReproducibleSource(usenetAvailable = { false }))

        val torrent = stream(
            name = "Movie.2024.1080p.WEBRip",
            infoHash = "0123456789abcdef0123456789abcdef01234567",
        )
        assertTrue(
            torrent.isVerifiedReproducibleSource(
                cachedTorrentAvailable = { true },
                p2pTorrentAvailable = { false },
            ),
        )
        assertTrue(
            torrent.isVerifiedReproducibleSource(
                cachedTorrentAvailable = { false },
                p2pTorrentAvailable = { true },
            ),
        )
        assertFalse(
            torrent.isVerifiedReproducibleSource(
                cachedTorrentAvailable = { false },
                p2pTorrentAvailable = { false },
            ),
        )

        val directDebrid = stream(
            name = "Movie.2024.1080p.WEB-DL",
            clientResolve = StreamClientResolve(
                type = "debrid",
                service = "realdebrid",
                isCached = true,
            ),
        )
        assertTrue(directDebrid.isVerifiedReproducibleSource(directDebridAvailable = { true }))
        assertFalse(directDebrid.isVerifiedReproducibleSource(directDebridAvailable = { false }))
    }

    @Test
    fun `external links are not media sources on their own`() = runTest {
        val external = stream(
            name = "Movie.2024.1080p.WEB-DL",
            externalUrl = "https://example.com/watch/movie",
        )

        assertFalse(external.isVerifiedReproducibleSource())
    }

    @Test
    fun `P2P torrents need an info hash and reported seeders`() = runTest {
        val torrentio = stream(
            name = "Torrentio\n4k HDR",
            title = "Movie 2024 2160p BluRay\n👤 155 💾 6.91 GB ⚙️ YTS",
            infoHash = "c3da9a3dc2ce14d0d4fc0e87d1b2023502f8dcd6",
            behaviorHints = StreamBehaviorHints(filename = "Movie.2024.2160p.BluRay.x265.mkv"),
        )
        assertEquals(155, torrentio.reportedP2pSeeders())
        assertTrue(torrentio.hasReportedP2pAvailability())
        assertTrue(torrentio.hasPlayableP2pTorrent(p2pSupported = true))
        assertFalse(torrentio.hasPlayableP2pTorrent(p2pSupported = false))
        assertEquals(StreamReleaseQuality.BLURAY, torrentio.minimumMovieQuality())

        val dead = stream(
            title = "Movie 2024 1080p WEBRip\n👤 0 💾 1.2 GB",
            infoHash = "0123456789abcdef0123456789abcdef01234567",
        )
        assertEquals(0, dead.reportedP2pSeeders())
        assertFalse(dead.hasReportedP2pAvailability())

        val unknownSeeders = stream(
            title = "Movie 2024 1080p WEBRip",
            infoHash = "0123456789abcdef0123456789abcdef01234567",
        )
        assertNull(unknownSeeders.reportedP2pSeeders())
        assertFalse(unknownSeeders.hasReportedP2pAvailability())

        val noInfoHash = stream(title = "Movie 2024 1080p WEBRip\n👤 25")
        assertFalse(noInfoHash.hasReportedP2pAvailability())

        assertEquals(42, stream(title = "Movie 2024 1080p WEBRip", description = "Seeders: 42").reportedP2pSeeders())
        assertEquals(7, stream(title = "Movie 2024 1080p WEBRip", description = "7 seeders").reportedP2pSeeders())
        assertEquals(12, stream(title = "Movie 2024 1080p WEBRip", description = "👤\uFE0F 12").reportedP2pSeeders())

        val cam = stream(
            title = "Movie 2024 HDCAM 1080p\n👤 155",
            infoHash = "0123456789abcdef0123456789abcdef01234567",
        )
        assertTrue(cam.hasReportedP2pAvailability())
        assertFalse(cam.isVerifiedReproducibleSource(p2pTorrentAvailable = { cam.hasPlayableP2pTorrent(true) }))
    }

    @Test
    fun `Torrentio shaped WEBRip torrent counts as reproducible through P2P`() = runTest {
        val torrentio = stream(
            name = "Torrentio\n4k HDR",
            title = "The Shawshank Redemption 1994 2160p BluRay\n👤 155 💾 6.91 GB ⚙️ YTS",
            infoHash = "c3da9a3dc2ce14d0d4fc0e87d1b2023502f8dcd6",
            behaviorHints = StreamBehaviorHints(
                filename = "The.Shawshank.Redemption.1994.2160p.4K.BluRay.x265.10bit.HDR.AAC5.1-[YTS.MX].mkv",
            ),
        )
        assertTrue(torrentio.hasMinimumMovieQuality())
        assertTrue(
            torrentio.isVerifiedReproducibleSource(
                cachedTorrentAvailable = { false },
                p2pTorrentAvailable = { torrentio.hasPlayableP2pTorrent(p2pSupported = true) },
            ),
        )
        assertFalse(
            torrentio.isVerifiedReproducibleSource(
                cachedTorrentAvailable = { false },
                p2pTorrentAvailable = { torrentio.hasPlayableP2pTorrent(p2pSupported = false) },
            ),
        )

        val dead = stream(
            title = "The Shawshank Redemption 1994 1080p WEBRip\n👤 0 💾 2.1 GB",
            infoHash = "0123456789abcdef0123456789abcdef01234567",
        )
        assertFalse(
            dead.isVerifiedReproducibleSource(
                cachedTorrentAvailable = { false },
                p2pTorrentAvailable = { dead.hasPlayableP2pTorrent(p2pSupported = true) },
            ),
        )
    }

    @Test
    fun `filter keeps non-movies and excludes unavailable or failing movies`() = runTest {
        val items = listOf(
            movie("available"),
            movie("unavailable"),
            MetaPreview(id = "series", type = "series", name = "Series"),
            movie("fails"),
        )
        var seriesChecks = 0

        val filtered = filterMoviesWithVerifiedSources(items) { item ->
            when (item.id) {
                "available" -> true
                "unavailable" -> false
                "series" -> {
                    seriesChecks++
                    true
                }
                else -> error("check failed")
            }
        }

        assertEquals(listOf("available", "series"), filtered.map(MetaPreview::id))
        assertEquals(0, seriesChecks)
    }

    @Test
    fun `cache reuses results until the TTL expires`() = runTest {
        var now = 0L
        var loads = 0
        val cache = AvailabilityCheckCache(
            ttlMs = 1_000L,
            maxEntries = 10,
            maxConcurrentChecks = 2,
            nowMs = { now },
            scope = this,
        )

        assertTrue(cache.getOrLoad("movie") { loads++; true })
        assertTrue(cache.getOrLoad("movie") { loads++; false })
        assertEquals(1, loads)

        now = 1_000L
        assertFalse(cache.getOrLoad("movie") { loads++; false })
        assertEquals(2, loads)
    }

    @Test
    fun `cache de-duplicates checks in flight`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var loads = 0
        val cache = AvailabilityCheckCache(
            ttlMs = 1_000L,
            maxEntries = 10,
            maxConcurrentChecks = 2,
            nowMs = { 0L },
            scope = this,
        )

        val first = async {
            cache.getOrLoad("movie") {
                loads++
                gate.await()
                true
            }
        }
        runCurrent()
        val second = async {
            cache.getOrLoad("movie") {
                loads++
                false
            }
        }
        runCurrent()

        assertEquals(1, loads)
        gate.complete(Unit)
        assertTrue(first.await())
        assertTrue(second.await())
    }

    @Test
    fun `clearing the cache does not strand in-flight callers and does not cache their result`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var loads = 0
        val cache = AvailabilityCheckCache(
            ttlMs = 1_000L,
            maxEntries = 10,
            maxConcurrentChecks = 2,
            nowMs = { 0L },
            scope = this,
        )

        val pending = async {
            cache.getOrLoad("movie") {
                loads++
                gate.await()
                true
            }
        }
        runCurrent()

        cache.clear()
        gate.complete(Unit)

        assertTrue(pending.await())
        assertEquals(1, loads)

        assertTrue(cache.getOrLoad("movie") { loads++; true })
        assertEquals(2, loads)
    }

    @Test
    fun `cache evicts the least recently used entry`() = runTest {
        val loads = mutableMapOf<String, Int>()
        val cache = AvailabilityCheckCache(
            ttlMs = 1_000L,
            maxEntries = 2,
            maxConcurrentChecks = 2,
            nowMs = { 0L },
            scope = this,
        )
        suspend fun load(key: String): Boolean = cache.getOrLoad(key) {
            loads[key] = (loads[key] ?: 0) + 1
            true
        }

        load("a")
        load("b")
        load("a")
        load("c")
        load("a")
        load("b")

        assertEquals(1, loads["a"])
        assertEquals(2, loads["b"])
        assertEquals(1, loads["c"])
    }

    private fun stream(
        name: String? = null,
        title: String? = null,
        description: String? = null,
        url: String? = null,
        infoHash: String? = null,
        externalUrl: String? = null,
        nzbUrl: String? = null,
        clientResolve: StreamClientResolve? = null,
        behaviorHints: StreamBehaviorHints = StreamBehaviorHints(),
    ): StreamItem = StreamItem(
        name = name,
        title = title,
        description = description,
        url = url,
        infoHash = infoHash,
        externalUrl = externalUrl,
        nzbUrl = nzbUrl,
        clientResolve = clientResolve,
        behaviorHints = behaviorHints,
        addonName = "Test addon",
        addonId = "addon:test",
    )

    private fun movie(id: String): MetaPreview = MetaPreview(
        id = id,
        type = "movie",
        name = id,
    )
}
