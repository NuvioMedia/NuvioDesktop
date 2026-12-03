package com.nuvio.app.features.home.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.nuvio.app.core.ui.PosterZoomOverlayCoordinator
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.components.HeroTrailerPlayerSurface
import com.nuvio.app.features.details.selectHeroTrailer
import com.nuvio.app.features.details.youtubePlaybackUrl
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.trailer.TrailerPlaybackResolver
import com.nuvio.app.features.trailer.TrailerPlaybackSource
import com.nuvio.app.features.trailer.awaitTrailerAfterAutoplayDelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.TimeSource

private const val HoverTrailerFadeDurationMillis = 480

@Composable
internal fun HomePosterHoverTrailer(
    playbackSource: TrailerPlaybackSource?,
    soundEnabled: Boolean,
    startPositionSeconds: Int,
    modifier: Modifier = Modifier,
    onFinished: () -> Unit = {},
) {
    var trailerReady by remember(playbackSource?.videoUrl, playbackSource?.audioUrl) { mutableStateOf(false) }
    var trailerFinished by remember(playbackSource?.videoUrl, playbackSource?.audioUrl) { mutableStateOf(false) }
    var playerMounted by remember(playbackSource?.videoUrl, playbackSource?.audioUrl) {
        mutableStateOf(playbackSource != null)
    }
    val trailerAlpha by animateFloatAsState(
        targetValue = if (trailerReady && !trailerFinished) 1f else 0f,
        animationSpec = tween(durationMillis = HoverTrailerFadeDurationMillis),
        label = "poster_hover_trailer_alpha",
    )

    LaunchedEffect(trailerFinished, playbackSource) {
        if (trailerFinished && playbackSource != null) {
            delay(HoverTrailerFadeDurationMillis.toLong())
            playerMounted = false
            onFinished()
        }
    }

    playbackSource?.takeIf { playerMounted }?.let { source ->
        HeroTrailerPlayerSurface(
            sourceUrl = source.videoUrl,
            sourceAudioUrl = source.audioUrl,
            playWhenReady = !trailerFinished,
            muted = !soundEnabled,
            startPositionMillis = startPositionSeconds.toLong() * 1_000L,
            fillFrame = true,
            modifier = modifier.graphicsLayer { alpha = trailerAlpha },
            onReady = {
                if (!trailerFinished) {
                    trailerReady = true
                }
            },
            onEnded = {
                trailerReady = false
                trailerFinished = true
            },
            onError = {
                trailerReady = false
                trailerFinished = true
            },
        )
    }
}

/**
 * Plays a title's trailer inside its own card once the pointer has rested on it for [delayMillis].
 * Landscape cards use it when the hover preview, which otherwise shows the trailer, is turned off.
 * The trailer is dropped as soon as the pointer leaves the card.
 */
@Composable
internal fun HomePosterCardTrailer(
    item: MetaPreview,
    hoverInteractionSource: InteractionSource,
    delayMillis: Long,
    soundEnabled: Boolean,
    startPositionSeconds: Int,
    modifier: Modifier = Modifier,
) {
    val hovered by hoverInteractionSource.collectIsHoveredAsState()
    if (!hovered || PosterZoomOverlayCoordinator.isVisible) return

    var playbackSource by remember(item.type, item.id) { mutableStateOf<TrailerPlaybackSource?>(null) }
    LaunchedEffect(item.type, item.id, delayMillis) {
        playbackSource = awaitTrailerAfterAutoplayDelay(
            startedAt = TimeSource.Monotonic.markNow(),
            autoplayDelayMillis = delayMillis,
        ) {
            resolveHomePosterHoverTrailerPlaybackSource(item)
        }
    }

    HomePosterHoverTrailer(
        playbackSource = playbackSource,
        soundEnabled = soundEnabled,
        startPositionSeconds = startPositionSeconds,
        modifier = modifier,
    )
}

internal suspend fun resolveHomePosterHoverTrailerPlaybackSource(
    item: MetaPreview,
): TrailerPlaybackSource? {
    val meta = MetaDetailsRepository.peek(type = item.type, id = item.id)
        ?: MetaDetailsRepository.fetch(type = item.type, id = item.id)
    val trailer = selectHeroTrailer(meta?.trailers.orEmpty())
        ?: return null
    return try {
        TrailerPlaybackResolver.resolveFromYouTubeUrl(trailer.youtubePlaybackUrl())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Throwable) {
        null
    }
}
