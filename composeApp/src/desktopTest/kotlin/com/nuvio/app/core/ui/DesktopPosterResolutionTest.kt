package com.nuvio.app.core.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.nuvio.app.core.ui.NuvioDesktopImageScaling.Card
import com.nuvio.app.core.ui.NuvioDesktopImageScaling.Poster
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.home.components.desktopPosterPrefetch
import java.awt.image.BufferedImage
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopPosterResolutionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun usesPhysicalCardSizeIncludingHoverAndWindowScale() {
        val width = desktopCatalogShelfPosterBaseWidthDp(DefaultPosterCardWidthDp)
        fun target(density: Float, shape: NuvioPosterShape = NuvioPosterShape.Poster) =
            posterScalingForSize(shape.cardWidth(width).value * density, shape.aspectRatio)

        assertEquals(Poster(260, 384), target(1f))
        assertEquals(Poster(260, 384), target(1.25f))
        assertEquals(Poster(346, 512), target(1.25f * 1.18f))
        assertEquals(Poster(346, 512), target(1.5f))
        assertEquals(Card, target(2f))
        assertEquals(Poster(384, 384), target(2f, NuvioPosterShape.Square))
        assertEquals(Poster(512, 290), target(1.3f, NuvioPosterShape.Landscape))
        assertEquals(Card, target(1.75f, NuvioPosterShape.Landscape))
        assertEquals(Poster(384, 384), posterScalingForSize(367f, 1f))
        assertEquals(Poster(512, 512), posterScalingForSize(368f, 1f))
        assertEquals(Poster(512, 512), posterScalingForSize(489f, 1f))
        assertEquals(Card, posterScalingForSize(490f, 1f))
    }

    @Test
    fun prefetchMatchesVisibleCardsAndTracksDisplayAndPreferenceChanges() {
        val original = automaticPosterResolution
        var density by mutableStateOf(1.5f)
        var landscape by mutableStateOf(false)
        var sizes = emptyList<NuvioDesktopImageScaling>()
        var visible: NuvioDesktopImageScaling = Card
        try {
            automaticPosterResolution = true
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(density)) {
                    val style = PosterCardStyleUiState(catalogLandscapeModeEnabled = landscape)
                    val options = desktopPosterPrefetch(style)
                    sizes = PosterShape.entries.map(options::scalingFor)
                    visible = desktopPosterScaling(desktopCatalogShelfPosterBaseWidthDp(style.widthDp), NuvioPosterShape.Poster)
                }
            }
            compose.runOnIdle {
                assertEquals(listOf(Poster(346, 512), Poster(384, 384), Poster(512, 290)), sizes)
                assertEquals(visible, sizes.first())
                landscape = true
            }
            compose.runOnIdle {
                assertEquals(List(3) { Poster(512, 290) }, sizes)
                density = 1f
            }
            compose.runOnIdle {
                assertEquals(List(3) { Poster(384, 217) }, sizes)
                automaticPosterResolution = false
            }
            compose.runOnIdle { assertEquals(List(3) { Card }, sizes) }
        } finally {
            automaticPosterResolution = original
        }
    }

    @Test
    fun reusesPrefetchedBitmapAndReplacesItWhenResolutionChanges() {
        val file = folder.newFile("poster.png")
        ImageIO.write(BufferedImage(512, 768, BufferedImage.TYPE_INT_RGB), "png", file)
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components { addPlatformDecoders() }.build()
        val loaded = AtomicReference<SuccessResult>()
        val original = automaticPosterResolution
        var density by mutableStateOf(1.25f)
        try {
            automaticPosterResolution = true
            val request = ImageRequest.Builder(PlatformContext.INSTANCE).data(file.absolutePath)
                .applyDesktopImageOptions(Poster(260, 384), animated = true).build()
            val prefetched = runBlocking { loader.execute(request) } as SuccessResult
            assertEquals(384, prefetched.image.height)
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(density)) {
                    NuvioAsyncImage(
                        model = file.absolutePath,
                        contentDescription = null,
                        desktopImageScaling = desktopPosterScaling(176, NuvioPosterShape.Poster),
                        desktopAnimation = NuvioDesktopAnimation.OnHover,
                        imageLoader = loader,
                        onSuccess = { loaded.set(it.result) },
                    )
                }
            }
            compose.waitUntil(5_000) { loaded.get()?.image?.height == 384 }
            assertEquals(DataSource.MEMORY_CACHE, loaded.get().dataSource)
            compose.runOnIdle { automaticPosterResolution = false }
            compose.waitUntil(5_000) { loaded.get()?.image?.height == 640 }
            compose.runOnIdle {
                density = 1.5f
                automaticPosterResolution = true
            }
            compose.waitUntil(5_000) { loaded.get()?.image?.height == 512 }
            compose.runOnIdle { density = 1.25f }
            compose.waitUntil(5_000) { loaded.get()?.image?.height == 384 }
            assertEquals(DataSource.MEMORY_CACHE, loaded.get().dataSource)
        } finally {
            automaticPosterResolution = original
            loader.shutdown()
        }
    }

    @Test
    fun keepsSmallSourcesAtNativeResolutionAndSeparatesExplicitCoverKeys() {
        val file = folder.newFile("cover.png")
        ImageIO.write(BufferedImage(400, 180, BufferedImage.TYPE_INT_RGB), "png", file)
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components { addPlatformDecoders() }.build()
        fun load(scaling: NuvioDesktopImageScaling): SuccessResult = runBlocking {
            val request = ImageRequest.Builder(PlatformContext.INSTANCE).data(file.absolutePath)
                .memoryCacheKey("home-collection:cover")
                .applyDesktopImageOptions(scaling).build()
            loader.execute(request) as SuccessResult
        }
        try {
            val poster = Poster(260, 384)
            val image = load(poster).image
            assertEquals(122, image.width)
            assertEquals(180, image.height)
            assertEquals(400, load(Card).image.width)
            assertEquals(DataSource.MEMORY_CACHE, load(poster).dataSource)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun fillsAndCenterCropsWideSourcesWithoutSharingWrongShape() {
        val file = folder.newFile("wide.png")
        val source = BufferedImage(2400, 600, BufferedImage.TYPE_INT_RGB)
        val graphics = source.createGraphics()
        graphics.color = java.awt.Color.GREEN
        graphics.fillRect(980, 0, 440, 600)
        graphics.dispose()
        ImageIO.write(source, "png", file)
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components { addPlatformDecoders() }.build()
        fun load(scaling: NuvioDesktopImageScaling): SuccessResult = runBlocking {
            val request = ImageRequest.Builder(PlatformContext.INSTANCE).data(file.absolutePath)
                .applyDesktopImageOptions(scaling).build()
            loader.execute(request) as SuccessResult
        }
        try {
            val poster = Poster(260, 384)
            val image = load(poster).image as BitmapImage
            assertEquals(260, image.width)
            assertEquals(384, image.height)
            assertEquals(java.awt.Color.GREEN.rgb, image.bitmap.getColor(2, 192))
            assertEquals(java.awt.Color.GREEN.rgb, image.bitmap.getColor(257, 192))
            assertEquals(384, load(Poster(384, 384)).image.width)
            assertEquals(160, load(Card).image.height)
            assertEquals(DataSource.MEMORY_CACHE, load(poster).dataSource)
        } finally {
            loader.shutdown()
        }
    }
}
