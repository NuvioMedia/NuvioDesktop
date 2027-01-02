package com.nuvio.app.features.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.details.MetaScreenSettingsUiState
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeControlsStateIsolationTest {
    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun positionOnlyTicksDoNotRebuildControlsState() {
        val runtime = buildRuntime()
        val states = mutableListOf<PlayerControlsState>()

        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalNativeControlsStateProbe provides { states += it }) {
                    runtime.RenderPlayerRuntimeUi(
                        partyPanelWidth = 420.dp,
                        partyPanelInset = 0.dp,
                        dockPartyPanel = false,
                    )
                }
            }
        }
        compose.waitForIdle()
        assertTrue(states.isNotEmpty())
        assertEquals(0L, states.last().positionMs)
        assertEquals(0L, states.last().bufferedPositionMs)

        val initialCount = states.size
        for (i in 1..20) {
            val pos = 10_000L + i * 250L
            compose.runOnIdle {
                runtime.playbackSnapshot = runtime.playbackSnapshot.copy(
                    positionMs = pos,
                    bufferedPositionMs = pos + 50_000L,
                )
            }
            compose.waitForIdle()
        }

        assertEquals(initialCount, states.size)
    }

    @Test
    fun scrubbingPositionWritesDoNotRebuildControlsState() {
        val runtime = buildRuntime()
        val states = mutableListOf<PlayerControlsState>()

        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalNativeControlsStateProbe provides { states += it }) {
                    runtime.RenderPlayerRuntimeUi(
                        partyPanelWidth = 420.dp,
                        partyPanelInset = 0.dp,
                        dockPartyPanel = false,
                    )
                }
            }
        }
        compose.waitForIdle()
        val initialCount = states.size

        for (i in 1..30) {
            compose.runOnIdle {
                runtime.scrubbingPositionMs = i * 15_000L
            }
            compose.waitForIdle()
        }
        compose.runOnIdle {
            runtime.scrubbingPositionMs = null
        }
        compose.waitForIdle()

        assertEquals(initialCount, states.size)
    }

    @Test
    fun playbackStatusAndDurationChangesRebuildControlsState() {
        val runtime = buildRuntime()
        val states = mutableListOf<PlayerControlsState>()

        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalNativeControlsStateProbe provides { states += it }) {
                    runtime.RenderPlayerRuntimeUi(
                        partyPanelWidth = 420.dp,
                        partyPanelInset = 0.dp,
                        dockPartyPanel = false,
                    )
                }
            }
        }
        compose.waitForIdle()
        var expectedCount = states.size
        assertTrue(states.last().isPlaying)

        compose.runOnIdle {
            runtime.playbackSnapshot = runtime.playbackSnapshot.copy(isPlaying = false)
        }
        compose.waitForIdle()
        expectedCount += 1
        assertEquals(expectedCount, states.size)
        assertFalse(states.last().isPlaying)

        compose.runOnIdle {
            runtime.playbackSnapshot = runtime.playbackSnapshot.copy(durationMs = 1_500_000L)
        }
        compose.waitForIdle()
        expectedCount += 1
        assertEquals(expectedCount, states.size)
        assertEquals(1_500_000L, states.last().durationMs)

        compose.runOnIdle {
            runtime.playbackSnapshot = runtime.playbackSnapshot.copy(playbackSpeed = 1.5f)
        }
        compose.waitForIdle()
        expectedCount += 1
        assertEquals(expectedCount, states.size)
        assertEquals("1.5x", states.last().playbackSpeedLabel)

        compose.runOnIdle {
            runtime.playbackSnapshot = runtime.playbackSnapshot.copy(isLoading = true)
        }
        compose.waitForIdle()
        expectedCount += 1
        assertEquals(expectedCount, states.size)
        assertTrue(states.last().isLoading)
    }

    @Test
    fun structuralAndForwardedStateChangesRebuildControlsState() {
        val runtime = buildRuntime()
        val states = mutableListOf<PlayerControlsState>()

        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalNativeControlsStateProbe provides { states += it }) {
                    runtime.RenderPlayerRuntimeUi(
                        partyPanelWidth = 420.dp,
                        partyPanelInset = 0.dp,
                        dockPartyPanel = false,
                    )
                }
            }
        }
        compose.waitForIdle()
        assertFalse(states.last().episodeItems.first().isWatched)
        assertFalse(states.last().blurUnwatchedEpisodes)

        // Direct snapshot state change inside RenderNativeControlsPlayerSurface
        compose.runOnIdle {
            runtime.sourceStreamsState = StreamsUiState(
                groups = listOf(
                    AddonStreamGroup(
                        addonId = "torrentio",
                        addonName = "Torrentio",
                        streams = listOf(
                            StreamItem(
                                addonId = "torrentio",
                                addonName = "Torrentio",
                                name = "Torrentio 4K",
                                description = "Updated.4K.Remux.mkv",
                                url = "https://example.com/updated-4k.mp4",
                                behaviorHints = StreamBehaviorHints(videoSize = 5_000_000_000L),
                            ),
                        ),
                    ),
                ),
            )
        }
        compose.waitForIdle()
        assertTrue(
            states.last().sourceItems.any {
                it.label == "Torrentio 4K" && it.subtitle == "Updated.4K.Remux.mkv"
            },
        )

        // Plain non-snapshot runtime vars forwarded as parameters still refresh when parent recomposes
        val beforeForwarded = states.size
        compose.runOnIdle {
            runtime.watchProgressUiState = WatchProgressUiState(
                entries = listOf(
                    WatchProgressEntry(
                        contentType = "series",
                        parentMetaId = "tt0388629",
                        parentMetaType = "series",
                        videoId = "tt0388629:1:1",
                        title = "One Piece",
                        seasonNumber = 1,
                        episodeNumber = 1,
                        lastPositionMs = 1_400_000L,
                        durationMs = 1_440_000L,
                        lastUpdatedEpochMs = 1_700_000_000_000L,
                    ),
                ),
            )
            runtime.metaScreenSettingsUiState = MetaScreenSettingsUiState(blurUnwatchedEpisodes = true)
            runtime.playbackSnapshot = runtime.playbackSnapshot.copy(positionMs = 12_000L)
        }
        compose.waitForIdle()
        assertEquals(beforeForwarded + 1, states.size)
        assertTrue(states.last().episodeItems.first().isWatched)
        assertTrue(states.last().blurUnwatchedEpisodes)
    }

    private fun buildRuntime(): PlayerScreenRuntime {
        val runtime = PlayerScreenRuntime(
            PlayerScreenArgs(
                profileId = 1,
                title = "One Piece",
                sourceUrl = "",
                sourceAudioUrl = null,
                sourceHeaders = emptyMap(),
                sourceResponseHeaders = emptyMap(),
                streamType = null,
                providerName = "Torrentio",
                streamTitle = "1080p WEB-DL",
                streamSubtitle = "Test release",
                initialBingeGroup = null,
                pauseDescription = null,
                onBack = {},
                onOpenInExternalPlayer = null,
                onOpenExternalUrl = null,
                modifier = Modifier,
                logo = null,
                poster = null,
                background = null,
                seasonNumber = 1,
                episodeNumber = 1,
                episodeTitle = "I'm Luffy!",
                episodeThumbnail = null,
                contentType = "series",
                videoId = "tt0388629:1:1",
                parentMetaId = "tt0388629",
                parentMetaType = "series",
                providerAddonId = "torrentio",
                torrentInfoHash = "test-no-surface",
                torrentFileIdx = null,
                torrentFilename = null,
                torrentTrackers = emptyList(),
                initialPositionMs = 0L,
                initialProgressFraction = null,
            ),
        )
        runtime.scope = scope
        runtime.initialLoadCompleted = true
        runtime.p2pStreamingState = P2pStreamingState.Idle
        runtime.p2pResolvedSourceUrl = null
        runtime.playbackSnapshot = PlayerPlaybackSnapshot(
            isLoading = false,
            isOpening = false,
            isPlaying = true,
            durationMs = 1_440_000L,
            positionMs = 10_000L,
            bufferedPositionMs = 60_000L,
            playbackSpeed = 1f,
        )
        runtime.playerMetaVideos = (1..10).map { ep ->
            MetaVideo(
                id = "tt0388629:1:$ep",
                title = "Episode $ep",
                season = 1,
                episode = ep,
                released = "2024-01-${ep.toString().padStart(2, '0')}T00:00:00.000Z",
                overview = "Overview for episode $ep",
            )
        }
        runtime.sourceStreamsState = StreamsUiState(
            groups = listOf(
                AddonStreamGroup(
                    addonId = "torrentio",
                    addonName = "Torrentio",
                    streams = listOf(
                        StreamItem(
                            addonId = "torrentio",
                            addonName = "Torrentio",
                            name = "Torrentio 1080p",
                            title = "One.Piece.S01E01.1080p.WEB-DL.mkv",
                            url = "https://example.com/stream-1.mp4",
                            behaviorHints = StreamBehaviorHints(videoSize = 1_500_000_000L),
                        ),
                    ),
                ),
            ),
        )
        runtime.addonSubtitles = listOf(
            AddonSubtitle(
                id = "sub-1",
                url = "https://example.com/sub-1.srt",
                language = "eng",
                display = "English",
                addonName = "OpenSubtitles",
            ),
        )
        runtime.subtitleTracks = listOf(
            SubtitleTrack(index = 0, id = "0", label = "English", language = "eng"),
        )
        return runtime
    }
}
