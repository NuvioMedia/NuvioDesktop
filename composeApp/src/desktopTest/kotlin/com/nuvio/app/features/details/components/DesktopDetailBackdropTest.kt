package com.nuvio.app.features.details.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaScreenBackgroundMode
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeBackdrop
import com.nuvio.app.features.home.components.HomeHeroSection
import com.nuvio.app.features.home.components.homeHeroLayout
import com.nuvio.app.features.home.components.rememberHomeBackdrop
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopDetailBackdropTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun cinematicMatchesHomeAtDesktopWidth() = compareBackdrops(1000)

    @Test
    fun cinematicMatchesHomeAtCompactWidth() = compareBackdrops(860)

    @Test
    fun compactTitleHasContrastWithoutDrawingAnotherBackdrop() {
        compose.setContent {
            NuvioTheme {
                Box(Modifier.size(860.dp, 700.dp).background(Color.White).testTag("scene")) {
                    DetailHero(
                        meta = MetaDetails("id", "movie", "Title", background = "image"),
                        isTablet = true,
                        viewportHeight = 700.dp,
                        cinematicBackground = true,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Title").assertDoesNotExist()
        compose.onNodeWithText("Title").assertExists()
        val frame = compose.onNodeWithTag("scene").captureToImage().toPixelMap()
        assertEquals(Color.White, frame[100, 160])
        assertTrue(frame[100, 440].red < 0.65f)
        assertEquals(Color.White, frame[100, 680])
    }

    private fun compareBackdrops(width: Int) {
        val file = folder.newFile("backdrop.png")
        val image = BufferedImage(160, 90, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until image.width) for (y in 0 until image.height) {
            image.setRGB(x, y, if (y < 42) 0x226BC2 else 0xC63B30)
        }
        ImageIO.write(image, "png", file)
        val items = listOf(MetaPreview("id", "movie", "Title", banner = file.absolutePath))
        val meta = MetaDetails("id", "movie", "Title", background = file.absolutePath)
        val height = homeHeroLayout(width.toFloat(), 700f, preferDesktopLayout = true).heroHeight
        val list = LazyListState()
        var details by mutableStateOf(false)
        var tint: Color? = null
        compose.setContent {
            NuvioTheme {
                val home = rememberHomeBackdrop(items, MetaScreenBackgroundMode.Cinematic)
                NuvioScreen(
                    modifier = Modifier.size(width.dp, 700.dp).testTag("scene"),
                    horizontalPadding = 0.dp,
                    topPadding = 0.dp,
                    listState = list,
                    backdrop = {
                        if (details) {
                            DesktopDetailBackdrop(
                                meta = meta,
                                viewportHeight = 700.dp,
                                heroTrailerSourceUrl = null,
                                heroTrailerSourceAudioUrl = null,
                                heroTrailerReady = false,
                                heroTrailerPlayWhenReady = false,
                                heroTrailerMuted = true,
                                cinematic = true,
                                heroHeightPx = with(LocalDensity.current) { height.roundToPx() },
                                listState = list,
                                stretchPx = { 0f },
                                onBackdropLoaded = {},
                                onCinematicColor = { tint = it },
                                onHeroTrailerReady = {},
                                onHeroTrailerEnded = {},
                                onHeroTrailerError = {},
                            )
                        } else {
                            HomeBackdrop(home, list)
                        }
                    },
                ) {
                    item {
                        if (details) Spacer(Modifier.height(height))
                        else HomeHeroSection(items, viewportHeight = 700.dp, listState = list, backdrop = home)
                    }
                    item { Spacer(Modifier.height(800.dp)) }
                }
            }
        }

        fun pixels() = compose.onNodeWithTag("scene").captureToImage().toPixelMap()
        fun sample(): List<Color> {
            val result = mutableListOf<Color>()
            for ((index, offset) in listOf(0 to 0, 0 to 150, 1 to 0)) {
                compose.runOnIdle { list.requestScrollToItem(index, offset) }
                val frame = pixels()
                result += listOf(
                    frame[12, 72], frame[width - 100, 40], frame[width - 100, 215],
                    frame[width - 100, 385], frame[width - 100, 526], frame[width / 2, 695],
                )
            }
            return result
        }
        compose.waitUntil(5_000) { pixels()[width / 2, 695].red > 0.2f }
        val home = sample()
        assertTrue(home[2].blue > home[2].red && home[3].red > home[3].blue)
        compose.runOnIdle {
            list.requestScrollToItem(0)
            details = true
        }
        compose.waitUntil(5_000) { tint != null && pixels()[width / 2, 695].red > 0.2f }
        val detail = sample()
        for (i in home.indices) {
            assertEquals(home[i].red, detail[i].red, 0.02f, "Red at sample $i")
            assertEquals(home[i].green, detail[i].green, 0.02f, "Green at sample $i")
            assertEquals(home[i].blue, detail[i].blue, 0.02f, "Blue at sample $i")
        }
    }
}
