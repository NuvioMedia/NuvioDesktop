package com.nuvio.app.features.player

import com.nuvio.app.features.home.buildHomeContinueWatchingItems
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingAuthProvider
import com.nuvio.app.features.tracking.TrackingCapability
import com.nuvio.app.features.tracking.TrackingProviderDescriptor
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.TrackingScrobbler
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watching.sync.ProgressSyncAdapter
import com.nuvio.app.features.watching.sync.WatchedSyncAdapter
import com.nuvio.app.features.watchprogress.WatchProgressCodec
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressStorage
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DesktopExternalProgressTest {
    @Test
    fun liveProgressAndEarlyExit() = runBlocking {
        ProgressFixture("tt9010123").use { fixture ->
            val tracker = ExternalPlaybackTracker(fixture.session, this, startPositionMs = 20_000, contentEndSeconds = 175.0)
            tracker.update(ExternalPlaybackSample(20_000, 200_000, true), 0)
            assertEquals(20_000L, fixture.homeItem()?.resumePositionMs)
            tracker.update(ExternalPlaybackSample(30_000, 200_000, true), 10_000)
            assertEquals(0.15f, fixture.homeItem()?.progressFraction)
            tracker.update(ExternalPlaybackSample(32_000, 200_000, false), 12_000)
            tracker.update(ExternalPlaybackSample(32_000, 200_000, false), 13_000)
            assertEquals(32_000L, fixture.homeItem()?.resumePositionMs)
            tracker.update(ExternalPlaybackSample(32_000, 200_000, true), 14_000)
            tracker.update(ExternalPlaybackSample(56_000, 200_000, true), 14_500)
            tracker.update(ExternalPlaybackSample(80_000, 200_000, true), 15_000)
            withTimeout(3_000) {
                while (fixture.homeItem()?.resumePositionMs != 80_000L) delay(20)
            }
            tracker.update(ExternalPlaybackSample(83_000, 200_000, true), 18_000)
            val result = assertNotNull(tracker.finish())
            assertTrue(result.endedByUser)
            recordExternalPlaybackProgress(result, null)
            assertEquals(83_000L, fixture.homeItem()?.resumePositionMs)
            assertEquals(listOf("start", "pause", "start", "stop", "start", "stop"), fixture.actions)
            assertEquals(listOf(10.0, 16.0, 16.0, 40.0, 40.0, 41.5), fixture.events.map { it.progressPercent })
            assertTrue(fixture.events.all { it.media.ids.imdb == fixture.session.videoId })
            assertTrue(fixture.events.all { it.playbackId == result.playbackId && it.hasPlaybackSession })
            assertTrue(fixture.events.all { it.startProgressPercent == 10.0 && it.contentEndPercent == 85.0 })
            assertNull(tracker.finish())
            fixture.awaitPush(32_000L)
            fixture.awaitPush(80_000L)
            fixture.awaitPush(83_000L)
        }
    }

    @Test
    fun resumingInCreditsDoesNotRecordAnotherTraktWatch() = runBlocking {
        ProgressFixture("tt9010129").use { fixture ->
            val tracker = ExternalPlaybackTracker(fixture.session, this, startPositionMs = 195_000)
            tracker.update(ExternalPlaybackSample(195_000, 200_000, true))
            tracker.update(ExternalPlaybackSample(200_000, 200_000, false, ended = true))
            recordExternalPlaybackProgress(assertNotNull(tracker.finish()), null)
            assertTrue(fixture.events.isEmpty())
        }
    }

    @Test
    fun completionRemovesContinueWatchingAndRecordsHistory() = runBlocking {
        ProgressFixture("tt9010124").use { fixture ->
            val tracker = ExternalPlaybackTracker(fixture.session, this)
            tracker.update(ExternalPlaybackSample(20_000, 200_000, true))
            assertNotNull(fixture.homeItem())
            tracker.update(ExternalPlaybackSample(199_000, 200_000, false, ended = true))
            val result = assertNotNull(tracker.finish())
            recordExternalPlaybackProgress(result, null)
            assertNull(fixture.homeItem())
            assertTrue(WatchedRepository.isWatched(fixture.session.videoId, "movie"))
            assertEquals(listOf("start", "stop"), fixture.actions)
            assertEquals(100.0, fixture.events.last().progressPercent)
            fixture.awaitPush(200_000L)
            withTimeout(3_000) { fixture.watchedPush.await() }
        }
    }

    @Test
    fun episodeSeekUsesTheConnectedProvidersPolicy() = runBlocking {
        ProgressFixture("tt9010126", TrackingProviderId.SIMKL).use { fixture ->
            val series = fixture.session.copy(
                contentType = "series",
                parentMetaType = "series",
                videoId = "tt9010126:2:4",
                seasonNumber = 2,
                episodeNumber = 4,
                episodeTitle = "Episode four",
            )
            val tracker = ExternalPlaybackTracker(series, this)
            tracker.update(ExternalPlaybackSample(95_000, 200_000, true), 0)
            tracker.update(ExternalPlaybackSample(45_000, 200_000, true), 500)
            fixture.awaitPush(45_000L)
            recordExternalPlaybackProgress(assertNotNull(tracker.finish()), fixture.session)
            val item = WatchProgressRepository.resumeEntryForSeries(series.parentMetaId)
            assertEquals(series.videoId, item?.videoId)
            assertEquals(45_000L, item?.lastPositionMs)
            assertEquals(listOf("start", "stop"), fixture.actions)
            val event = fixture.events.last()
            assertEquals(22.5, event.progressPercent)
            assertEquals(2, event.media.episode?.season)
            assertEquals(4, event.media.episode?.number)
            assertEquals(series.parentMetaId, event.media.ids.imdb)
        }
    }

    @Test
    fun pausedSeekUpdatesHomeEvenAfterALongPause() = runBlocking {
        ProgressFixture("tt9010127").use { fixture ->
            val tracker = ExternalPlaybackTracker(fixture.session, this)
            tracker.update(ExternalPlaybackSample(20_000, 200_000, true), 0)
            tracker.update(ExternalPlaybackSample(21_000, 200_000, false), 1_000)
            tracker.update(ExternalPlaybackSample(41_000, 200_000, false), 31_000)
            fixture.awaitPush(21_000L)
            fixture.awaitPush(41_000L)
            assertEquals(41_000L, fixture.homeItem()?.resumePositionMs)
            tracker.update(ExternalPlaybackSample(0, 200_000, false), 32_000)
            recordExternalPlaybackProgress(assertNotNull(tracker.finish()), null)
            assertEquals(listOf("start", "pause", "stop"), fixture.actions)
            assertEquals(0.0, fixture.events.last().progressPercent)
        }
    }

    @Test
    fun finalPositionIsVisibleWhileStartScrobbleIsPending() = runBlocking {
        ProgressFixture("tt9010128").use { fixture ->
            val gate = CompletableDeferred<Unit>()
            fixture.beforeScrobble = { gate.await() }
            val tracker = ExternalPlaybackTracker(fixture.session, this)
            tracker.update(ExternalPlaybackSample(20_000, 200_000, true), 0)
            tracker.update(ExternalPlaybackSample(26_000, 200_000, true), 6_000)
            val finishing = async(start = CoroutineStart.UNDISPATCHED) { tracker.finish() }
            try {
                assertEquals(26_000L, fixture.homeItem()?.resumePositionMs)
                assertTrue(fixture.events.isEmpty())
            } finally {
                gate.complete(Unit)
            }
            recordExternalPlaybackProgress(assertNotNull(finishing.await()), null)
            assertEquals(listOf("start", "stop"), fixture.actions)
            fixture.awaitPush(26_000L)
        }
    }

    @Test
    fun invalidSamplesAndOtherProfilesDoNotScrobble() = runBlocking {
        ProgressFixture("tt9010125").use { fixture ->
            val other = fixture.session.copy(profileId = 99)
            val tracker = ExternalPlaybackTracker(other, this)
            tracker.update(ExternalPlaybackSample(0, 182_000, true))
            tracker.update(ExternalPlaybackSample(10_000, 182_000, false))
            tracker.update(ExternalPlaybackSample(5_000, 0, true))
            tracker.update(ExternalPlaybackSample(5_000, 30_000, true, ended = true))
            assertNull(tracker.finish())
            tracker.update(ExternalPlaybackSample(20_000, 182_000, true))
            recordExternalPlaybackProgress(assertNotNull(tracker.finish()), fixture.session)
            assertNull(fixture.homeItem())
            assertTrue(fixture.events.isEmpty())
            fixture.awaitPush(20_000L)
            val stored = WatchProgressCodec.decodeEntries(assertNotNull(WatchProgressStorage.loadPayload(other.profileId)))
            assertEquals(20_000L, stored.single { it.videoId == other.videoId }.lastPositionMs)
        }
    }
}

internal class ProgressFixture(
    id: String,
    private val provider: TrackingProviderId = TrackingProviderId.TRAKT,
) : AutoCloseable {
    private val sync = WatchProgressRepository.syncAdapter
    private val watched = WatchedRepository.syncAdapter
    private val auth = requireNotNull(TrackingProviderRegistry.authProvider(provider))
    private val scrobbler = requireNotNull(TrackingProviderRegistry.scrobbler(provider))
    val session = WatchProgressPlaybackSession(
        profileId = ProfileRepository.activeProfileId,
        contentType = "movie",
        parentMetaId = id,
        parentMetaType = "movie",
        videoId = id,
        title = "External playback",
        poster = "poster",
        background = "background",
    )
    val actions = mutableListOf<String>()
    val events = mutableListOf<TrackingScrobbleEvent>()
    val pushes = CopyOnWriteArrayList<WatchProgressEntry>()
    val watchedPush = CompletableDeferred<Unit>()
    var beforeScrobble: suspend () -> Unit = {}

    suspend fun awaitPush(position: Long) {
        withTimeout(3_000) {
            while (pushes.none { it.lastPositionMs == position }) delay(20)
        }
    }

    init {
        WatchProgressRepository.ensureLoaded()
        WatchedRepository.ensureLoaded()
        WatchProgressRepository.syncAdapter = object : ProgressSyncAdapter by sync {
            override suspend fun push(profileId: Int, entries: Collection<WatchProgressEntry>) {
                pushes.addAll(entries)
            }
        }
        WatchedRepository.syncAdapter = object : WatchedSyncAdapter by watched {
            override suspend fun push(profileId: Int, items: Collection<WatchedItem>) {
                if (items.any { it.id == session.parentMetaId }) watchedPush.complete(Unit)
            }
        }
        TrackingProviderRegistry.register(object : TrackingAuthProvider by auth {
            override val descriptor = TrackingProviderDescriptor(provider, "Test", setOf(TrackingCapability.SCROBBLE))
            override val isAuthenticated = MutableStateFlow(true)
        })
        TrackingProviderRegistry.registerScrobbler(object : TrackingScrobbler {
            override val providerId = provider
            override val seekScrobblePolicy = scrobbler.seekScrobblePolicy
            override suspend fun scrobble(profileId: Int, action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
                beforeScrobble()
                actions.add(action.wireValue)
                events.add(event)
            }
        })
    }

    fun homeItem() = buildHomeContinueWatchingItems(
        visibleEntries = WatchProgressRepository.uiState.value.continueWatchingEntries,
        nextUpItemsBySeries = emptyMap(),
    ).singleOrNull { it.videoId == session.videoId }

    override fun close() {
        TrackingProviderRegistry.registerScrobbler(scrobbler)
        TrackingProviderRegistry.register(auth)
        WatchProgressRepository.syncAdapter = sync
        WatchedRepository.syncAdapter = watched
    }
}
