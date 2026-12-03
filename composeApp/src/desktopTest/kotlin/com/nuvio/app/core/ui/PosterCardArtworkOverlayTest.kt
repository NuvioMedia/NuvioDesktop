package com.nuvio.app.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.After
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class PosterCardArtworkOverlayTest {
    @get:Rule
    val compose = createComposeRule()

    private var clicks = 0

    @After
    fun clearAnchor() {
        PosterZoomAnchorHolder.consume()
        PosterZoomOverlayCoordinator.hide()
    }

    @Test
    fun overlayCoversTheWholeLandscapeArtwork() {
        setContent(withOverlay = true)

        val bounds = overlay().getUnclippedBoundsInRoot()
        assertEquals(16f / 9f, bounds.width.value / bounds.height.value, absoluteTolerance = 0.02f)
    }

    @Test
    fun cardWithoutAnOverlayDrawsNone() {
        setContent(withOverlay = false)

        overlay().assertDoesNotExist()
    }

    @Test
    fun clickingThroughTheOverlayStillOpensTheTitle() {
        setContent(withOverlay = true)

        overlay().performMouseInput { click(Offset(width / 2f, height / 2f)) }

        compose.runOnIdle { assertEquals(1, clicks) }
    }

    // The card is one clickable node, so the overlay is only found in the unmerged tree.
    private fun overlay() = compose.onNodeWithTag("overlay", useUnmergedTree = true)

    private fun setContent(withOverlay: Boolean) {
        compose.setContent {
            MaterialTheme {
                // Reading the style from here keeps the card off the stored settings.
                CompositionLocalProvider(LocalPosterCardStyleUiState provides PosterCardStyleUiState()) {
                    NuvioPosterCard(
                        title = "Title",
                        imageUrl = null,
                        shape = NuvioPosterShape.Landscape,
                        onClick = { clicks++ },
                        artworkOverlay = if (withOverlay) {
                            { Box(Modifier.fillMaxSize().testTag("overlay")) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}
