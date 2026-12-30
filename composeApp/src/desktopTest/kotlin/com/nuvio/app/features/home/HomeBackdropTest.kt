package com.nuvio.app.features.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import coil3.asImage
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.details.MetaScreenBackgroundMode
import com.nuvio.app.features.home.components.HomeBackdrop
import com.nuvio.app.features.home.components.HomeBackdropState
import com.nuvio.app.features.home.components.HomeHeroSection
import com.nuvio.app.features.home.components.rememberHomeBackdrop
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ImageInfo
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeBackdropTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val list = LazyListState()
    private var mode by mutableStateOf(MetaScreenBackgroundMode.DominantColor)
    private lateinit var backdrop: HomeBackdropState

    @Test
    fun dominantColorFollowsTheDrag() = checkDrag(MetaScreenBackgroundMode.DominantColor)

    @Test
    fun cinematicBlurAndTintFollowTheDrag() = checkDrag(MetaScreenBackgroundMode.Cinematic)

    private fun showHome() {
        val items = listOf(hero("red", 0xC63B30), hero("blue", 0x226BC2))
        compose.setContent {
            NuvioTheme {
                backdrop = rememberHomeBackdrop(items, mode)
                NuvioScreen(
                    modifier = Modifier.size(900.dp, 700.dp).testTag("home"),
                    horizontalPadding = 0.dp,
                    topPadding = 0.dp,
                    listState = list,
                    backdrop = { HomeBackdrop(backdrop, list) },
                ) {
                    item {
                        HomeHeroSection(
                            items, Modifier.testTag("hero"), viewportHeight = 700.dp,
                            listState = list, backdrop = backdrop,
                        )
                    }
                    item { Spacer(Modifier.size(900.dp, 800.dp)) }
                }
            }
        }

        if (mode.usesBackdropBackground) {
            compose.waitUntil(5_000) { catalogColor().let { it.red > it.blue + 0.15f } }
        }
    }

    private fun catalogColor() = compose.onNodeWithTag("home").captureToImage().toPixelMap()[100, 699]

    private fun checkDrag(mode: MetaScreenBackgroundMode) {
        this.mode = mode
        showHome()
        val hero = compose.onNodeWithTag("hero")
        fun mixed(color: Color) = minOf(color.red, color.blue) > 0.12f && abs(color.red - color.blue) < 0.08f
        hero.performTouchInput {
            down(Offset(width * 0.75f, height * 0.3f))
            moveTo(Offset(width * 0.25f, height * 0.3f))
        }
        compose.waitUntil(5_000) { mixed(backdrop.color.value) && mixed(catalogColor()) }
        hero.performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(catalogColor().let { it.blue > it.red + 0.15f })
        assertTrue(backdrop.color.value.let { it.blue > it.red + 0.15f })
        hero.performTouchInput {
            down(Offset(width * 0.25f, height * 0.3f))
            moveTo(Offset(width * 0.75f, height * 0.3f))
        }
        assertTrue(mixed(backdrop.color.value) && mixed(catalogColor()))
        hero.performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(catalogColor().let { it.red > it.blue + 0.15f })
    }

    @Test
    fun lateImageKeepsThePreviousBackdropUntilItsColorAndBlurAreReady() {
        val items = listOf("red", "blue").map { MetaPreview(it, "movie", it, banner = it) }
        compose.setContent {
            NuvioTheme {
                backdrop = rememberHomeBackdrop(items, MetaScreenBackgroundMode.Cinematic)
                Box(Modifier.size(900.dp, 700.dp).testTag("home")) {
                    HomeBackdrop(backdrop, list)
                    HorizontalPager(backdrop.pagerState) { }
                }
            }
        }
        fun load(url: String, rgb: Int) {
            Bitmap().use { bitmap ->
                bitmap.allocPixels(ImageInfo.makeN32Premul(32, 18))
                Canvas(bitmap).use { it.clear(rgb) }
                runBlocking { backdrop.prepare(url, bitmap.asImage()) }
            }
            compose.waitForIdle()
        }

        compose.waitForIdle()
        load("red", 0xFFC63B30.toInt())
        val red = catalogColor()
        val tint = backdrop.color.value
        assertTrue(red.red > red.blue + 0.15f)
        val next = backdrop.pagerState.currentPage + 1
        compose.runOnIdle { backdrop.pagerState.requestScrollToPage(next) }
        compose.waitForIdle()
        assertEquals(next, backdrop.pagerState.settledPage)
        assertEquals(red, catalogColor())
        assertEquals(tint, backdrop.color.value)
        load("blue", 0xFF226BC2.toInt())
        assertTrue(catalogColor().let { it.blue > it.red + 0.15f })
        assertTrue(backdrop.color.value.let { it.blue > it.red + 0.15f })
    }

    @Test
    fun enablingTheBackdropBelowTheHeroLoadsTheCurrentArtwork() {
        mode = MetaScreenBackgroundMode.Normal
        showHome()
        compose.runOnIdle { list.requestScrollToItem(1) }
        compose.runOnIdle { mode = MetaScreenBackgroundMode.Cinematic }
        compose.waitUntil(5_000) { catalogColor().let { it.red > it.blue + 0.15f } }
        compose.runOnIdle { mode = MetaScreenBackgroundMode.DominantColor }
        assertTrue(catalogColor().let { it.red > it.blue + 0.15f })
    }

    @Test
    fun catalogBackgroundFollowsTheSettledHeroAndSurvivesScrolling() {
        showHome()
        val home = compose.onNodeWithTag("home")
        compose.onNodeWithTag("hero").performTouchInput { swipeLeft() }
        compose.waitUntil(5_000) { catalogColor().let { it.blue > it.red + 0.15f } }
        compose.runOnIdle { list.requestScrollToItem(1) }
        val solid = home.captureToImage().toPixelMap()
        assertEquals(solid[100, 100], solid[100, 600])
        assertTrue(solid[100, 100].blue > solid[100, 100].red + 0.15f)
        compose.runOnIdle { mode = MetaScreenBackgroundMode.Cinematic }
        compose.waitUntil(5_000) {
            val blurred = home.captureToImage().toPixelMap()
            blurred[100, 100].blue > blurred[100, 600].blue + 0.08f
        }
        compose.runOnIdle { mode = MetaScreenBackgroundMode.Normal }
        compose.waitUntil(5_000) { catalogColor().blue < 0.1f }
        compose.runOnIdle { mode = MetaScreenBackgroundMode.DominantColor }
        compose.waitUntil(5_000) { catalogColor().let { it.blue > it.red + 0.15f } }
    }

    private fun hero(name: String, rgb: Int): MetaPreview {
        val file = folder.newFile("$name.png")
        val image = BufferedImage(32, 18, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until image.width) for (y in 0 until image.height) image.setRGB(x, y, rgb)
        ImageIO.write(image, "png", file)
        return MetaPreview(name, "movie", name, banner = file.absolutePath)
    }
}
