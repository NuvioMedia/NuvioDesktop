package com.nuvio.app.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.cd_in_library
import nuvio.composeapp.generated.resources.episodes_cd_watched
import org.jetbrains.compose.resources.stringResource

@Composable
fun NuvioWatchedBadge(
    modifier: Modifier = Modifier,
) {
    PosterBadge(Icons.Default.Check, stringResource(Res.string.episodes_cd_watched), modifier)
}

@Composable
private fun PosterBadge(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val palette = MaterialTheme.themePalette
    Box(
        modifier = modifier
            .size(NuvioTokens.Icon.md)
            .clip(tokens.shapes.avatar)
            .background(palette.accentBrush()),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = palette.onSecondary,
            modifier = Modifier.size(NuvioTokens.Icon.xs),
        )
    }
}

@Composable
fun NuvioAnimatedWatchedBadge(
    isVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedPosterBadge(isVisible, modifier) { NuvioWatchedBadge() }
}

@Composable
private fun AnimatedPosterBadge(
    isVisible: Boolean,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val visibleState = remember { MutableTransitionState(initialState = isVisible) }
    visibleState.targetState = isVisible
    if (!visibleState.currentState && !visibleState.targetState) return
    AnimatedVisibility(
        visibleState = visibleState,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        content()
    }
}

@Composable
fun BoxScope.NuvioPosterWatchedOverlay(
    isWatched: Boolean,
    modifier: Modifier = Modifier,
    padding: Dp = NuvioTokens.Space.s6,
    isInLibrary: Boolean = false,
) {
    val badgeModifier = modifier.align(Alignment.TopEnd).padding(padding)
    NuvioAnimatedWatchedBadge(isWatched, badgeModifier)
    AnimatedPosterBadge(isInLibrary && !isWatched, badgeModifier) {
        PosterBadge(Icons.Default.Bookmark, stringResource(Res.string.cd_in_library))
    }
}
