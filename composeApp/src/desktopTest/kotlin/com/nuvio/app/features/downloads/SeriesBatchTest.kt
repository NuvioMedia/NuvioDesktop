package com.nuvio.app.features.downloads

import com.nuvio.app.features.debrid.DebridStreamResolution.*
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.*
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

class SeriesBatchTest {
    private val hash = "a".repeat(40)
    private val stream = StreamItem(name = "Show 1080p", infoHash = hash, addonId = "a", addonName = "A")

    @Test fun orderedReleasedEpisodesOnly() {
        val first = MetaVideo("1", "One", season = 1, episode = 1)
        val second = first.copy(id = "2", episode = 2)
        val show = MetaDetails("show", "series", "Show", videos = listOf(
            second, first, first.copy(id = "duplicate"), first.copy(id = "3", episode = 3, available = false),
            first.copy(id = "4", episode = 4, released = "2999-12-31"), first.copy(id = "5", episode = null),
        ))
        assertEquals(listOf(first, second), show.batchEpisodes("2026-12-19"))
    }

    @Test fun seasonOrAllRegularSeasons() {
        val episodes = (0..2).map { MetaVideo("id$it", "Title", season = it, episode = 1) }
        assertEquals(episodes.drop(1), episodes.forBatchSeason(null))
        assertEquals(listOf(episodes[2]), episodes.forBatchSeason(2))
        assertEquals(listOf(episodes[0]), episodes.forBatchSeason(0))
    }

    @Test fun exactProviderAndResolution() {
        val options = listOf(stream.copy(addonId = "b"), stream.copy(name = "720p"), stream)
        assertEquals(stream, options.batchMatches("a", P1080, emptySet()).firstOrNull())
        assertNull(options.batchMatches("a", P2160, emptySet()).firstOrNull())
        assertEquals("4K", listOf(stream.copy(name = "4K")).batchMatches("a", P2160, emptySet()).firstOrNull()?.name)
    }

    @Test fun skipsAmbiguousAndRepeatedPackFiles() {
        val used = setOf(hash to 1)
        val next = stream.copy(fileIdx = 2)
        assertEquals(next, listOf(stream, stream.copy(fileIdx = 1), next).batchMatches("a", P1080, used).firstOrNull())
        assertNull(listOf(next).batchMatches("a", P1080, setOf(hash to null)).firstOrNull())
    }

    @Test fun ignoresInvalidAndDirectResults() {
        val options = listOf(stream.copy(infoHash = "bad"), stream.copy(infoHash = null, url = "https://example.org/file.mp4"))
        assertNull(options.batchMatches("a", P1080, emptySet()).firstOrNull())
    }
    @Test fun choosesMostDistinctUsableFilesAtRequestedQuality() {
        val a = listOf(stream, stream, stream.copy(name = "4K", fileIdx = 1))
        val b = List(2) { stream.copy(addonId = "b", fileIdx = it) }
        val results = listOf(
            ProviderResult("a", "First", a.batchMatches("a", P1080, emptySet())),
            ProviderResult("b", "Second", b.batchMatches("b", P1080, emptySet())),
        )
        assertEquals(1, results.first().streams.size)
        assertEquals("b", results.bestMatch()?.id)
    }

    @Test fun tiesFollowProviderOrderAndFailuresAreIsolated() {
        val first = ProviderResult("a", "First", listOf(stream))
        val second = first.copy(id = "b")
        val failed = first.copy(id = "c", failed = true)
        assertEquals(first, listOf(failed, first, second).bestMatch())
        assertEquals(second, listOf(second, first).bestMatch())
        assertNull(listOf(failed, first.copy(streams = emptyList())).bestMatch())
    }

    private fun item(episode: Int, status: DownloadStatus) = DownloadItem(
        id = "file$episode", contentType = "series", parentMetaId = "show", parentMetaType = "series",
        videoId = "show:1:$episode", title = "Test", seasonNumber = 1, episodeNumber = episode,
        streamTitle = "1080p", providerName = "A", sourceUrl = "test", fileName = "test.mp4",
        status = status, totalBytes = 100, downloadedBytes = 50, createdAtEpochMs = 1, updatedAtEpochMs = 1,
        torrentSource = DownloadTorrentSource(hash, episode),
    )

    @Test fun switchingProtectsFinishedAndStaleTransfers() {
        val active = item(1, DownloadStatus.Downloading)
        assertTrue(canSwitch(active, active.id))
        assertTrue(canSwitch(active.copy(status = DownloadStatus.Failed), active.id))
        assertFalse(canSwitch(active.copy(status = DownloadStatus.Completed), active.id))
        assertFalse(canSwitch(active.copy(torrentSource = null), active.id))
        assertFalse(canSwitch(active, "replaced"))
        assertFalse(canSwitch(null, active.id))
    }

    @Test fun progressIncludesPartialFilesAndIgnoresOtherShows() {
        val episodes = (1..3).map { MetaVideo("show:1:$it", "Test", season = 1, episode = it) }
        val plan = BatchProgress(MetaDetails("show", "series", "Test"), episodes, P1080, null)
        val items = listOf(item(1, DownloadStatus.Completed), item(2, DownloadStatus.Downloading),
            item(3, DownloadStatus.Completed).copy(parentMetaId = "other"))
        assertEquals(0.5f, plan.fraction(items))
        assertEquals(0f, plan.fraction(emptyList()))
        assertEquals(1f / 3f, plan.fraction(listOf(item(1, DownloadStatus.Completed),
            item(2, DownloadStatus.Downloading).copy(totalBytes = null))))
    }

    @Test fun replacingTransferIdKeepsEpisodeIdentity() {
        val replaced = item(1, DownloadStatus.Downloading).copy(id = "replacement")
        val video = MetaVideo("show:1:1", "Test", season = 1, episode = 1)
        assertEquals(replaced, listOf(replaced).itemFor("show", video))
        assertNull(listOf(replaced).itemFor("other", video))
        assertTrue(listOf(stream.copy(fileIdx = 1)).batchMatches("a", P1080, listOf(replaced).usedFiles("show")).isEmpty())
    }
    private fun provider(id: String) = InstalledStreamAddonTarget(
        addonId = id,
        addonName = id,
        manifest = AddonManifest(
            id = id, name = id, description = "", version = "1",
            resources = emptyList(), types = listOf("series"),
            transportUrl = "https://$id.invalid/manifest.json",
        ),
    )

    @Test fun realParserFiltersDuplicateAndWrongQualityResultsAcrossProviders() = runBlocking {
        val providers = listOf(provider("offline"), provider("one"), provider("two"))
        val results = searchProviders("series", "show:1:1", providers, P1080, emptySet(), refresh = true) { url, refresh ->
            assertTrue(refresh)
            when {
                "offline.invalid" in url -> error("offline")
                "one.invalid" in url -> """{"streams":[{"name":"1080p","infoHash":"$hash"},{"name":"1080p","infoHash":"$hash"},{"name":"720p","infoHash":"${"b".repeat(40)}"}]}"""
                else -> """{"streams":[{"name":"1080p","infoHash":"$hash","fileIdx":0},{"name":"1080p","infoHash":"$hash","fileIdx":1}]}"""
            }
        }
        assertTrue(results.first().failed)
        assertEquals(listOf(0, 1, 2), results.map { it.streams.size })
        assertEquals("two", results.bestMatch()?.id)
    }

    @Test fun stoppingSearchCancelsBlockedProviders() = runBlocking {
        val result = withTimeoutOrNull(100L) {
            searchProviders("series", "show:1:1", listOf(provider("slow")), P720, emptySet()) { _, _ ->
                delay(10_000L)
                """{"streams":[]}"""
            }
        }
        assertNull(result)
    }

    @Test fun persistsCursorTransfersAndAdditionalSelections() {
        val episodes = (1..3).map { MetaVideo("id$it", "Title", season = 2, episode = it) }
        val plan = BatchProgress(MetaDetails("show", "series", "Test"), episodes, P720, "a",
            cursor = 1, transferId = "active", missing = setOf("id1"))
        val next = plan.copy(episodes = episodes.take(1), cursor = 0, providerId = null, transferId = null)
        val restored = decodeQueue(encodeQueue(listOf(plan, next)))
        assertEquals(2, restored.size)
        assertEquals(episodes[1], restored.first().current)
        assertEquals(P720, restored.first().quality)
        assertEquals("a", restored.first().providerId)
        assertEquals("active", restored.first().transferId)
        assertEquals(plan.missing, restored.first().missing)
        assertNull(restored.last().providerId)
        assertFalse(restored.first().contains("show", episodes[0]))
        assertTrue(restored.first().contains("show", episodes[2]))
        assertFalse(restored.first().contains("other", episodes[2]))
    }

    @Test fun completedAndCorruptQueuesDoNotReplay() {
        val finished = BatchProgress(MetaDetails("show", "series", "Test"), emptyList(), P720, null)
        assertNull(encodeQueue(listOf(finished)))
        assertTrue(decodeQueue("invalid").isEmpty())
        assertTrue(decodeQueue(null).isEmpty())
    }

    @Test fun prioritizesHealthySourcesAndExcludesFailedFiles() {
        val healthy = stream.copy(description = "👤 42 1.5 GiB", fileIdx = 1)
        val slow = stream.copy(description = "Seeders: 2", fileIdx = 2)
        val dead = stream.copy(description = "Seeds: 0", fileIdx = 3)
        val ranked = listOf(dead, slow, healthy).batchMatches("a", P1080, emptySet())
        assertEquals(listOf(healthy, slow, dead), ranked)
        assertEquals(slow, ranked.batchMatches("a", P1080, setOf(hash to 1)).first())
        assertEquals(42, healthy.seeders())
        assertTrue(healthy.estimatedSize()!! > 1_000_000_000L)
    }

    @Test fun pausedQueuedAndPlayingAreProtectedFromAutomaticReplacement() {
        val active = item(1, DownloadStatus.Downloading)
        assertTrue(active.shouldWait(setOf(active.id), null))
        assertTrue(active.shouldWait(emptySet(), hash))
        assertTrue(active.copy(status = DownloadStatus.Paused).shouldWait(emptySet(), null))
        assertFalse(active.shouldWait(emptySet(), "b".repeat(40)))
        assertFalse(active.copy(status = DownloadStatus.Failed).shouldWait(emptySet(), hash))
    }

    @Test fun bandwidthAndStorageCalculationsUseBytes() {
        assertEquals(0L, transferNanos(65536, 0))
        assertEquals(125_000_000L, transferNanos(65536, 512))
        assertEquals(1_000_000_000L, transferNanos(1048576, 1024))
        assertEquals(1_687_500_000L, approximateBytes(null, 1080))
        assertTrue(approximateBytes(120, 2160) > Int.MAX_VALUE)
    }

    private val selection = (1..5).map { MetaVideo("e$it", "Title", season = 1, episode = it) }

    @Test fun reorderAndRemoveKeepTheActiveTransferAcrossRestart() {
        val plan = BatchProgress(MetaDetails("show", "series", "Show"), selection, P1080, "provider",
            cursor = 1, transferId = "active")
        val edited = plan.editPending(selection.last(), promote = true, active = true)
            .editPending(selection[2], promote = false, active = true)
        val restored = decodeQueue(encodeQueue(listOf(edited))).single()
        assertEquals(listOf(1, 2, 5, 4), restored.episodes.map { it.episode })
        assertEquals("active", restored.transferId)
        assertEquals(2, restored.current?.episode)
        assertEquals("provider", restored.providerId)
    }

    @Test fun cannotDropActiveOrCompletedEpisodeViaQueuedRow() {
        val plan = BatchProgress(MetaDetails("show", "series", "Show"), selection, P720, null, cursor = 2)
        assertSame(plan, plan.editPending(selection[0], promote = false, active = true))
        assertSame(plan, plan.editPending(selection[2], promote = false, active = true))
        assertSame(plan, plan.editPending(selection[0], promote = true, active = true))
    }

    @Test fun promotingWithinAWaitingSeriesPreservesTheActiveMovieAndQueueOrder() {
        val film = MetaDetails("film", "movie", "Movie")
        val active = BatchProgress(film, film.downloadTargets("2026-12-19"), null, null, transferId = "playing")
        val waiting = BatchProgress(MetaDetails("show", "series", "Show"), selection, P720, null)
        val moved = waiting.editPending(selection.last(), promote = true, active = false)
        val restored = decodeQueue(encodeQueue(listOf(active, moved)))
        assertEquals("playing", restored.first().transferId)
        assertEquals(listOf(5, 1, 2, 3, 4), restored.last().episodes.map { it.episode })
        assertSame(moved, moved.editPending(selection.last(), promote = true, active = false))
    }

    @Test fun deletingLastWaitingEpisodeDropsTheBatch() {
        val plan = BatchProgress(MetaDetails("show", "series", "Show"), selection.take(1), P720, null)
        val empty = plan.editPending(selection.first(), promote = false, active = false)
        assertFalse(empty.running)
        assertNull(encodeQueue(listOf(empty)))
    }

    @Test fun diskGuardCountsOnlyRemainingBytesAndReservesStateSpace() {
        val mib = 1024L * 1024
        assertTrue(insufficientSpace(63 * mib, null, 0L))
        assertTrue(insufficientSpace(100 * mib, 200 * mib, 100 * mib))
        assertFalse(insufficientSpace(164 * mib, 200 * mib, 100 * mib))
        assertTrue(insufficientSpace(512 * mib, Long.MAX_VALUE, 0))
    }

    @Test fun badEntryDoesNotInvalidateOtherSavedShows() {
        val plan = BatchProgress(MetaDetails("show", "series", "Show"), selection, P720, null)
        val payload = requireNotNull(encodeQueue(listOf(plan)))
        val restored = decodeQueue("[{},${payload.drop(1)}")
        assertEquals(selection, restored.single().episodes)
    }

    private fun results(id: String, vararg streams: StreamItem) =
        ProviderResult(id, id, streams.map { it.copy(addonId = id) })

    @Test fun highestAvailableIsPerEpisodeAndBeatsRawStreamCount() {
        val fourK = stream.copy(name = "2160p", fileIdx = 2)
        val many = results("many", stream.copy(fileIdx = 0), stream.copy(fileIdx = 1))
        val high = results("high", fourK)
        assertEquals(P2160, listOf(many, high).pickSource(null, null)?.resolution)
        assertEquals(P1080, listOf(many, high).pickSource(null, "many")?.resolution)
        assertEquals(P2160, listOf(many, high).pickSource(null, "many", listOf(P1080), "many")?.resolution)
        assertEquals(P1080, listOf(many).pickSource(null, null)?.resolution)
        assertEquals(P720, listOf(results("only", stream.copy(name = "720p"))).pickSource(null, null)?.resolution)
    }

    @Test fun manualCeilingAllowsLowerButNeverLargerOrUnlabelled() {
        val options = results("a", stream.copy(name = "4K"), stream.copy(name = "720p"), stream.copy(name = "Show"))
        assertEquals(P720, listOf(options).pickSource(P1080, null)?.resolution)
        assertNull(listOf(options).pickSource(P480, null))
        assertEquals(UNKNOWN, listOf(results("a", stream.copy(name = "Show"))).pickSource(null, null)?.resolution)
    }

    @Test fun sameResolutionTriesAnotherProviderThenStepsDown() {
        val first = results("a", stream.copy(fileIdx = 1), stream.copy(fileIdx = 2))
        val second = results("b", stream.copy(fileIdx = 3), stream.copy(fileIdx = 4, name = "720p"))
        val options = listOf(first, second)
        assertEquals("a", options.pickSource(null, null)?.stream?.addonId)
        assertEquals("b", options.pickSource(null, "b")?.stream?.addonId)
        assertEquals("b", options.pickSource(null, "a", listOf(P1080), "a")?.stream?.addonId)
        assertEquals(P720, options.pickSource(null, "a", listOf(P1080, P1080), "b")?.resolution)
        assertEquals(P1080, listOf(first).pickSource(null, null, listOf(P1080, P1080))?.resolution)
    }

    @Test fun prefersWorkingSourcesAndAvoidsPlaybackConflicts() {
        val lower = results("b", stream.copy(infoHash = "b".repeat(40), name = "720p"))
        val dead = results("a", stream.copy(name = "4K", description = "Seeders: 0"))
        val busy = results("a", stream)
        assertEquals(P720, listOf(dead, lower).pickSource(null, null)?.resolution)
        assertEquals(P720, listOf(busy, lower).pickSource(null, null, playing = hash)?.resolution)
        assertEquals(P1080, listOf(busy).pickSource(null, null, playing = hash)?.resolution)
        assertEquals(P2160, listOf(dead).pickSource(null, null)?.resolution)
    }

    @Test fun refreshFiltersFailedPackFileEvenUnderDifferentProviderNames() = runBlocking {
        val providers = listOf(provider("one"), provider("two"))
        val tried = mutableSetOf<TorrentFile>()
        repeat(2) { index ->
            val candidates = searchProviders("series", "show:1:1", providers, null, tried, refresh = true) { _, fresh ->
                assertTrue(fresh)
                """{"streams":[{"name":"4K","infoHash":"$hash","fileIdx":0},{"name":"720p","infoHash":"$hash","fileIdx":1}]}"""
            }
            val next = assertNotNull(candidates.pickSource(null, null))
            assertEquals(index, next.stream.p2pFileIdx)
            assertTrue(tried.add(assertNotNull(next.stream.torrentFile())))
        }
    }

    @Test fun autoSelectionAndActiveResolutionSurviveRestartIndependently() {
        val ep = MetaVideo("show:1:1", "One", season = 1, episode = 1)
        val plan = BatchProgress(MetaDetails("show", "series", "Test"), listOf(ep), null, null,
            transferId = "transfer", activeResolution = P720)
        val restored = decodeQueue(encodeQueue(listOf(plan))).single()
        assertNull(restored.quality)
        assertEquals(P720, restored.activeResolution)
        assertEquals("transfer", restored.transferId)
    }

    @Test fun moviesUseOneUnnumberedTargetAndKeepTheirPlaybackKeyAfterRestart() {
        val movie = MetaDetails("film", "movie", "A Film", runtime = "108 min")
        val targets = movie.downloadTargets("2026-12-19")
        val target = targets.single()
        assertEquals("film", target.id)
        assertEquals(108, target.runtime)
        assertNull(target.season)
        assertNull(target.episode)
        val plan = BatchProgress(movie, targets, null, null, transferId = "transfer")
        val restored = decodeQueue(encodeQueue(listOf(plan))).single()
        val file = item(1, DownloadStatus.Downloading).copy(parentMetaId = movie.id,
            parentMetaType = "movie", seasonNumber = null, episodeNumber = null)
        assertEquals("film|movie", file.logicalContentKey)
        assertTrue(restored.owns(file))
        assertEquals(file, listOf(file).itemFor(movie.id, target))
        assertTrue(restored.contains(movie.id, target))
        assertEquals("transfer", restored.transferId)
        assertFalse(restored.meta.hasEpisodes)
    }

    @Test fun singleVideoCatalogUsesItsDefaultStreamIdAndInlineTorrents() {
        val video = MetaVideo("playable", "Clip", streams = listOf(stream, stream, stream.copy(infoHash = "invalid")))
        val clip = MetaDetails("catalog", "clip", "Clip", defaultVideoId = video.id, videos = listOf(video))
        val target = clip.downloadTargets("2026-12-19").single()
        assertEquals(video.id, target.id)
        val encoded = requireNotNull(encodeQueue(listOf(BatchProgress(clip, listOf(target), null, null))))
        assertFalse(encoded.contains(hash))
        assertEquals(setOf(video.id), decodeQueue(encoded).single().embeddedIds)
        assertEquals(1, target.inlineTorrents(emptySet()).single().streams.size)
        assertTrue(target.inlineTorrents(setOf(hash to null)).isEmpty())
        assertEquals("override", clip.copy(defaultVideoId = "override").downloadTargets("2026-12-19").single().id)
        assertTrue(clip.copy(videos = listOf(video.copy(available = false))).downloadTargets("2026-12-19").isEmpty())
    }

    @Test fun seriesWithoutReleasedEpisodesNeverBecomesAMovie() {
        val show = MetaDetails("show", "series", "Show")
        assertTrue(show.downloadTargets("2026-12-19").isEmpty())
        val later = MetaVideo("later", "Later", released = "2999-01-01", season = 1, episode = 1)
        assertTrue(show.copy(type = "anime", videos = listOf(later)).downloadTargets("2026-12-19").isEmpty())
        assertTrue(show.copy(videos = listOf(later.copy(available = false))).downloadTargets("2026-12-19").isEmpty())
    }

    @Test fun mixedQueueRestoresStandaloneAndSeriesInOrder() {
        val movie = MetaDetails("film", "movie", "Film")
        val video = MetaVideo("two", "Two", season = 2, episode = 2)
        val series = MetaDetails("show", "series", "Show", videos = listOf(video))
        val plans = listOf(movie, series).map { BatchProgress(it, it.downloadTargets("2026-12-19"), null, null) }
        val restored = decodeQueue(encodeQueue(plans))
        assertEquals(listOf("film", "two"), restored.map { it.current?.id })
        assertTrue(restored.last().meta.hasEpisodes)
        assertNull(restored.first().current?.episode)
        assertEquals(2, restored.last().current?.episode)
    }

    @Test fun resumePrefersPartialThenUnwatchedAndSkipsMissingFiles() {
        val active = item(1, DownloadStatus.Downloading)
        val saved = (2..4).map { item(it, DownloadStatus.Completed).copy(localFileUri = "file:///test/$it") }
        val episodes = listOf(active) + saved
        assertEquals(saved[2], episodes.playbackTarget { DownloadWatchStatus(progress = if (it == saved[2]) 0.5f else 0f) })
        assertEquals(saved[1], episodes.playbackTarget { DownloadWatchStatus(isWatched = it == saved[0]) })
        assertEquals(saved[0], episodes.playbackTarget { DownloadWatchStatus(isWatched = true) })
        assertNull(listOf(active, item(2, DownloadStatus.Completed)).playbackTarget { DownloadWatchStatus() })
    }
}
