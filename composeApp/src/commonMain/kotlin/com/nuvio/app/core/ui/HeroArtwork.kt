package com.nuvio.app.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kmpalette.from
import com.kmpalette.palette.graphics.Palette
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val DesktopHeroTopFadeHeight = 160.dp
private const val DESKTOP_HERO_SCROLL_PARALLAX = 0.38f
private const val HERO_SCROLL_DOWN_SCALE_MULTIPLIER = 0.0001f
private const val HERO_SCROLL_UP_SCALE_MULTIPLIER = 0.002f
private const val HERO_SCROLL_MAX_SCALE = 1.3f

internal class HeroArtwork(val sample: ArtworkSample, val dominant: Color?, blur: ImageBitmap?) {
    var blurred by mutableStateOf(blur)
}

internal suspend fun prepareHeroArtwork(image: coil3.Image, cinematic: Boolean): HeroArtwork? =
    withContext(Dispatchers.Default) {
        runCatching {
            val sample = sampleArtwork(image) ?: return@withContext null
            val palette = Palette.from(sample.bitmap, scale = false).generate()
            val blur = if (cinematic) prepareArtworkBackdrop(sample.image) else null
            HeroArtwork(sample, palette.dominantSwatch?.rgb?.let { Color(it) }, blur)
        }.getOrNull()
    }

@Composable
internal fun CinematicBackground(
    listState: LazyListState,
    image: ImageBitmap?,
    next: ImageBitmap? = null,
    progress: () -> Float = { 0f },
) {
    val backdrop = Modifier.fillMaxSize().drawWithContent {
        if (!listState.canScrollBackward) {
            clipRect(top = size.height * ArtworkFadeStart) { this@drawWithContent.drawContent() }
        } else {
            drawContent()
        }
    }
    Box(backdrop) {
        (image ?: next)?.let {
            Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (image != null && next != null && image !== next) {
            Image(
                next,
                null,
                Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    alpha = progress()
                },
                contentScale = ContentScale.Crop,
            )
        }
        Box(Modifier.fillMaxSize().background(backdropScrim))
    }
}

internal fun Modifier.desktopHeroGradients(
    color: () -> Color,
    topFadeHeight: Dp = DesktopHeroTopFadeHeight,
    intensity: Float = 1f,
): Modifier = drawWithCache {
    val tint = color()
    val topSize = Size(size.width, topFadeHeight.roundToPx().toFloat().coerceAtMost(size.height))
    val top = Brush.verticalGradient(
        listOf(tint.copy(alpha = NuvioTokens.Opacity.overlayHeavy * intensity), Color.Transparent),
        endY = topSize.height,
    )
    val side = Brush.horizontalGradient(
        colorStops = arrayOf(
            0.00f to tint.copy(alpha = 0.96f * intensity),
            0.08f to tint.copy(alpha = 0.90f * intensity),
            0.16f to tint.copy(alpha = 0.76f * intensity),
            0.26f to tint.copy(alpha = 0.54f * intensity),
            0.36f to tint.copy(alpha = 0.30f * intensity),
            0.46f to tint.copy(alpha = 0.12f * intensity),
            0.54f to Color.Transparent,
        ),
    )
    onDrawWithContent {
        drawContent()
        drawRect(top, size = topSize)
        clipRect(right = size.width * 0.54f) { drawRect(side) }
    }
}

internal fun heroScrollOffsetPx(listState: LazyListState?, heroHeightPx: Float): Float = when {
    listState == null -> 0f
    listState.firstVisibleItemIndex > 0 -> heroHeightPx
    else -> listState.firstVisibleItemScrollOffset.toFloat()
}

internal fun heroScrollFade(offsetPx: Float, heroHeightPx: Float): Float {
    if (heroHeightPx <= 0f) return 0f
    val progress = (offsetPx / heroHeightPx).coerceIn(0f, 1f)
    return progress * progress
}

internal fun heroBackgroundScrollScale(scrollOffsetPx: Float): Float {
    val scaleIncrease = if (scrollOffsetPx < 0f) {
        abs(scrollOffsetPx) * HERO_SCROLL_UP_SCALE_MULTIPLIER
    } else {
        scrollOffsetPx * HERO_SCROLL_DOWN_SCALE_MULTIPLIER
    }
    return (1f + scaleIncrease).coerceAtMost(HERO_SCROLL_MAX_SCALE)
}

internal fun heroDesktopBackgroundScrollTranslationY(scrollOffsetPx: Float): Float {
    return scrollOffsetPx * DESKTOP_HERO_SCROLL_PARALLAX
}
