package com.nuvio.app.features.home.components

import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.build.TrailerPlaybackMode
import com.nuvio.app.core.format.formatReleaseDateForDisplay
import com.nuvio.app.core.ui.NuvioPosterCard
import com.nuvio.app.core.ui.NuvioPosterShape
import com.nuvio.app.core.ui.desktopCatalogShelfPosterBaseWidthDp
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.isDesktop

@Composable
fun HomePosterCard(
    item: MetaPreview,
    modifier: Modifier = Modifier,
    useLandscapeBackdropMode: Boolean = false,
    isWatched: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    showLandscapeOverlay: Boolean = true,
) {
    val posterCardStyle = rememberPosterCardStyleUiState()
    val isLandscapeMode = useLandscapeBackdropMode || posterCardStyle.catalogLandscapeModeEnabled
    val effectiveLandscapePoster = if (posterCardStyle.alwaysShowLandscapeClearlogo) null else item.landscapePoster
    val imageUrl = if (isLandscapeMode) {
        effectiveLandscapePoster ?: item.banner ?: item.poster
    } else item.poster
    val fallbackImageUrl = if (isLandscapeMode && !effectiveLandscapePoster.isNullOrBlank()) {
        // Landscape custom poster -> fall back to original backdrop, then portrait
        item.banner ?: item.rawPosterUrl
    } else {
        item.rawPosterUrl
    }
    val detailLine = if (isLandscapeMode || posterCardStyle.hideLabelsEnabled) {
        null
    } else {
        androidx.compose.runtime.remember(item.releaseInfo) {
            item.releaseInfo?.let { formatReleaseDateForDisplay(it) }
        }
    }

    val cardShape = if (isLandscapeMode) NuvioPosterShape.Landscape else item.posterShape.toNuvioPosterShape()
    // With the hover preview on, the trailer plays in the preview. With it off, a landscape card
    // plays its own trailer in place of its artwork.
    val playsTrailerInCard = isDesktop &&
        !posterCardStyle.hoverPreviewEnabled &&
        cardShape == NuvioPosterShape.Landscape &&
        posterCardStyle.cardTrailersEnabled &&
        AppFeaturePolicy.trailerPlaybackMode == TrailerPlaybackMode.IN_APP
    val sharedHoverSource = if (isDesktop && (posterCardStyle.hoverPreviewEnabled || playsTrailerInCard)) {
        remember { MutableInteractionSource() }
    } else {
        null
    }

    HomePosterHoverPreview(
        item = item,
        isWatched = isWatched,
        onClick = onClick,
        onLongClick = onLongClick,
        anchorInteractionSource = sharedHoverSource,
    ) { hoverModifier ->
        NuvioPosterCard(
            title = item.name,
            imageUrl = imageUrl,
            modifier = modifier
                .then(hoverModifier)
                // The hover preview attaches the hover listener itself when it is on.
                .then(
                    if (playsTrailerInCard && sharedHoverSource != null) {
                        Modifier.hoverable(sharedHoverSource)
                    } else {
                        Modifier
                    },
                ),
            fallbackImageUrl = fallbackImageUrl,
            basePosterWidthDp = desktopCatalogShelfPosterBaseWidthDp(posterCardStyle.widthDp),
            shape = cardShape,
            detailLine = detailLine,
            showTitleBelow = !posterCardStyle.hideLabelsEnabled,
            bottomLeftLogoUrl = if (isLandscapeMode && showLandscapeOverlay && effectiveLandscapePoster.isNullOrBlank()) item.logo else null,
            bottomLeftText = if (isLandscapeMode && showLandscapeOverlay && effectiveLandscapePoster.isNullOrBlank() && item.logo.isNullOrBlank() && !posterCardStyle.hideLabelsEnabled) item.name else null,
            isWatched = isWatched,
            onClick = onClick,
            onLongClick = onLongClick,
            hoverInteractionSource = sharedHoverSource,
            artworkOverlay = if (playsTrailerInCard && sharedHoverSource != null) {
                {
                    HomePosterCardTrailer(
                        item = item,
                        hoverInteractionSource = sharedHoverSource,
                        delayMillis = posterCardStyle.trailerDelayMillis,
                        soundEnabled = posterCardStyle.hoverPreviewTrailerSoundEnabled,
                        startPositionSeconds = posterCardStyle.hoverPreviewTrailerStartSeconds,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                null
            },
        )
    }
}

private fun PosterShape.toNuvioPosterShape(): NuvioPosterShape =
    when (this) {
        PosterShape.Poster -> NuvioPosterShape.Poster
        PosterShape.Square -> NuvioPosterShape.Square
        PosterShape.Landscape -> NuvioPosterShape.Landscape
    }
