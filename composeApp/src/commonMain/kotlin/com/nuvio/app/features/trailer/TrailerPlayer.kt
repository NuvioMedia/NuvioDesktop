package com.nuvio.app.features.trailer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.features.player.AudioTrack
import com.nuvio.app.features.player.EnterImmersivePlayerMode
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerControlsAction
import com.nuvio.app.features.player.PlayerControlsState
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerMediaInfo
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.PlayerResizeMode
import com.nuvio.app.features.player.SubtitleTrack
import com.nuvio.app.features.player.rememberStreamInfoSections
import com.nuvio.app.isDesktop
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.cd_stream_info
import nuvio.composeapp.generated.resources.detail_tab_trailer
import nuvio.composeapp.generated.resources.trailer_unable_to_play
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun TrailerPlayer(
    source: TrailerPlaybackSource?,
    state: TrailerPlaybackState,
    isLoading: Boolean,
    errorMessage: String?,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    title: String = "",
    onExitFullscreen: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onToggleFullscreen: (() -> Unit)? = null,
    onEscapeFullscreen: (() -> Unit)? = null,
) {
    val error = errorMessage ?: state.error
    EnterImmersivePlayerMode(keepScreenAwake = error == null && state.playWhenReady && !state.snapshot.isEnded)
    Box(modifier = modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        if (source != null && !isLoading && error == null) {
            TrailerPlaybackSurface(
                source = source,
                state = state,
                resizeMode = PlayerResizeMode.Fit,
                title = title,
                onBack = onBack,
                onToggleFullscreen = onToggleFullscreen,
                onEscapeFullscreen = onEscapeFullscreen,
            )
        }
        when {
            error == null && (isLoading || source != null && state.snapshot.isLoading) -> {
                NuvioLoadingIndicator()
            }
            error != null -> Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(Res.string.trailer_unable_to_play),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.7f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (onRetry != null) {
                    TextButton(onClick = onRetry) { Text(stringResource(Res.string.action_retry)) }
                }
            }
        }
        TrailerPlayerControls(
            state = state,
            canControlPlayback = source != null && !isLoading && error == null,
            title = title,
            onExitFullscreen = onExitFullscreen,
        )
    }
}

@Composable
private fun TrailerPlaybackSurface(
    source: TrailerPlaybackSource,
    state: TrailerPlaybackState,
    resizeMode: PlayerResizeMode,
    title: String,
    onBack: (() -> Unit)?,
    onToggleFullscreen: (() -> Unit)?,
    onEscapeFullscreen: (() -> Unit)?,
) {
    val presentationId = remember { state.presentationId }
    val resumePositionMs = remember { state.snapshot.positionMs }
    var restoringPosition by remember { mutableStateOf(resumePositionMs > 0L) }
    var controller by remember { mutableStateOf<PlayerEngineController?>(null) }
    var snapshot by remember { mutableStateOf(PlayerPlaybackSnapshot()) }
    val scope = rememberCoroutineScope()
    var mediaInfo by remember(source.videoUrl, source.audioUrl) { mutableStateOf(PlayerMediaInfo()) }
    var audioTrack by remember(source.videoUrl, source.audioUrl) { mutableStateOf<AudioTrack?>(null) }
    var subtitleTrack by remember(source.videoUrl, source.audioUrl) { mutableStateOf<SubtitleTrack?>(null) }

    fun refreshStreamInfo(player: PlayerEngineController?) {
        if (!isDesktop || player == null) return
        scope.launch {
            mediaInfo = player.getMediaInfo()
            audioTrack = player.getAudioTracks().firstOrNull { it.isSelected }
            subtitleTrack = player.getSubtitleTracks().firstOrNull { it.isSelected }
        }
    }

    LaunchedEffect(controller, snapshot.isLoading, source.videoUrl, source.audioUrl) {
        val player = controller
        if (isDesktop && player != null && !snapshot.isLoading) {
            refreshStreamInfo(player)
        }
    }

    LaunchedEffect(controller, snapshot.isLoading, snapshot.durationMs, restoringPosition) {
        val player = controller
        if (restoringPosition && player != null && !snapshot.isLoading && snapshot.durationMs > 0L &&
            presentationId == state.presentationId
        ) {
            player.seekTo(resumePositionMs.coerceAtMost(snapshot.durationMs))
            restoringPosition = false
        }
    }
    DisposableEffect(state) {
        onDispose {
            if (state.controller === controller) state.controller = null
        }
    }
    val streamInfoSections = if (isDesktop) {
        rememberStreamInfoSections(
            addonName = title.ifBlank { stringResource(Res.string.detail_tab_trailer) },
            addonLogo = null,
            streamName = "",
            streamDescription = null,
            playbackEngine = controller?.playbackEngine,
            serverPlayback = null,
            mediaInfo = mediaInfo,
            audioTrack = audioTrack,
            subtitleTrack = subtitleTrack,
            addonSubtitle = null,
        )
    } else {
        emptyList()
    }
    PlatformPlayerSurface(
        sourceUrl = source.videoUrl,
        sourceAudioUrl = source.audioUrl,
        useYoutubeChunkedPlayback = true,
        modifier = Modifier.fillMaxSize(),
        playWhenReady = state.playWhenReady && !restoringPosition && !state.snapshot.isEnded &&
            presentationId == state.presentationId,
        resizeMode = resizeMode,
        useNativeController = false,
        playerControlsState = PlayerControlsState(
            pauseOverlayEnabled = false,
            streamInfoLabel = stringResource(Res.string.cd_stream_info),
            streamInfoSections = streamInfoSections,
        ),
        onPlayerControlsAction = { action ->
            action == PlayerControlsAction.Back && onBack.invokeIfPresent()
        },
        onPlayerControlsEvent = { type, value ->
            when (type) {
                "streamInfo" -> {
                    refreshStreamInfo(controller)
                    true
                }
                "toggleFullscreen" -> (if (value >= 0.5) onEscapeFullscreen else onToggleFullscreen).invokeIfPresent()
                else -> false
            }
        },
        onControllerReady = {
            controller = it
            if (presentationId == state.presentationId) state.controller = it
        },
        onSnapshot = {
            snapshot = it
            if (!restoringPosition && presentationId == state.presentationId) state.snapshot = it
        },
        onError = { if (presentationId == state.presentationId) state.error = it },
    )
    if (restoringPosition) {
        Box(Modifier.fillMaxSize().background(Color.Black))
    }
}

private fun (() -> Unit)?.invokeIfPresent(): Boolean {
    this?.invoke() ?: return false
    return true
}
