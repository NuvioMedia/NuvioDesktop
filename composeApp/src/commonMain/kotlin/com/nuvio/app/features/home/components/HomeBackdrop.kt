package com.nuvio.app.features.home.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import coil3.compose.LocalPlatformContext
import com.nuvio.app.core.ui.CinematicBackground
import com.nuvio.app.core.ui.HeroArtwork
import com.nuvio.app.core.ui.dominantBackdropBlendColor
import com.nuvio.app.core.ui.loadArtworkThumbnail
import com.nuvio.app.core.ui.prepareArtworkBackdrop
import com.nuvio.app.core.ui.prepareHeroArtwork
import com.nuvio.app.features.details.MetaScreenBackgroundMode
import com.nuvio.app.features.home.MetaPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class HomeBackdropState(
    val pagerState: PagerState,
    private val urls: List<String?>,
    private val mode: MetaScreenBackgroundMode,
    private val background: Color,
    private val artwork: MutableMap<String, HeroArtwork?>,
) {
    val enabled = mode.usesBackdropBackground
    var previous by mutableStateOf<HeroArtwork?>(null)
    val settled by derivedStateOf { artworkFor(pagerState.settledPage) }
    val missingUrl by derivedStateOf { url(pagerState.settledPage)?.takeUnless(artwork::containsKey) }

    private val firstPage by derivedStateOf {
        pagerState.currentPage - if (pagerState.currentPageOffsetFraction < 0f) 1 else 0
    }

    private fun url(page: Int) = urls[page.mod(urls.size)]

    private fun artworkFor(page: Int): HeroArtwork? {
        val url = url(page) ?: return null
        return if (url in artwork) artwork[url] else previous
    }

    val cinematic by derivedStateOf {
        mode == MetaScreenBackgroundMode.Cinematic && url(pagerState.currentPage) != null
    }
    val first by derivedStateOf { artworkFor(firstPage) }
    val second by derivedStateOf {
        if (pagerState.currentPageOffsetFraction == 0f) null else artworkFor(firstPage + 1)
    }
    val progress: Float
        get() = ((pagerState.currentPage - firstPage) + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)

    val color = derivedStateOf {
        if (!enabled) return@derivedStateOf background
        val start = first ?: second
        val end = second ?: start
        val from = start?.dominant ?: background
        val to = end?.dominant ?: background
        dominantBackdropBlendColor(if (from == to) from else lerp(from, to, progress), background)
    }

    fun failed(url: String) {
        if (url !in artwork) artwork[url] = null
    }

    suspend fun prepare(url: String, image: coil3.Image) {
        if (!enabled || artwork[url] != null) return
        artwork[url] = prepareHeroArtwork(image, mode == MetaScreenBackgroundMode.Cinematic)
    }
}

@Composable
internal fun rememberHomeHeroPagerState(count: Int): PagerState = key(count) {
    rememberPagerState(
        initialPage = if (count > 1) {
            val middle = Int.MAX_VALUE / 2
            middle - middle % count
        } else {
            0
        },
        pageCount = { if (count > 1) Int.MAX_VALUE else count },
    )
}

@Composable
internal fun rememberHomeBackdrop(
    items: List<MetaPreview>,
    mode: MetaScreenBackgroundMode,
): HomeBackdropState {
    val pagerState = rememberHomeHeroPagerState(items.size)
    val urls = remember(items) { items.map { (it.banner ?: it.poster)?.takeIf(String::isNotBlank) } }
    val artwork = remember(urls) { mutableStateMapOf<String, HeroArtwork?>() }
    val background = MaterialTheme.colorScheme.background
    return remember(pagerState, urls, mode, background) {
        HomeBackdropState(pagerState, urls, mode, background, artwork)
    }
}

@Composable
internal fun HomeBackdrop(state: HomeBackdropState, listState: LazyListState) {
    if (state.enabled) {
        val settled = state.settled
        SideEffect { state.previous = settled }
        val offscreen by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
        if (offscreen) {
            val context = LocalPlatformContext.current
            val url = state.missingUrl
            LaunchedEffect(state, url) {
                if (url == null) return@LaunchedEffect
                val image = loadArtworkThumbnail(context, url) ?: return@LaunchedEffect
                state.prepare(url, image)
            }
        }
    }
    if (!state.cinematic) {
        Box(Modifier.fillMaxSize().drawBehind { drawRect(state.color.value) })
        return
    }

    CinematicBackground(
        listState = listState,
        image = rememberBlurredArtwork(state.first),
        next = rememberBlurredArtwork(state.second),
        progress = { state.progress },
    )
}

@Composable
private fun rememberBlurredArtwork(artwork: HeroArtwork?): ImageBitmap? {
    if (artwork == null) return null
    LaunchedEffect(artwork) {
        if (artwork.blurred == null) {
            artwork.blurred = withContext(Dispatchers.Default) {
                runCatching { prepareArtworkBackdrop(artwork.sample.image) }.getOrNull()
            }
        }
    }
    return artwork.blurred
}
