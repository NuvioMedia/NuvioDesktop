package com.nuvio.app.features.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import com.nuvio.app.controller.LocalIsControllerNavigationActive
import com.nuvio.app.core.ui.LocalPosterCardStyleUiState
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.PosterCardStyleUiState
import com.nuvio.app.features.home.components.HomePosterHoverPreview
import org.junit.Rule
import kotlin.test.Test

class DesktopPosterHoverTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun controllerNavigationDismissesAndBlocksPreviewsUntilMouseUse() {
        var navigating by mutableStateOf(false)
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(
                    LocalIsControllerNavigationActive provides navigating,
                    LocalPosterCardStyleUiState provides PosterCardStyleUiState(hoverPreviewOpenDelayMillis = 0),
                ) {
                    HomePosterHoverPreview(MetaPreview("local", "movie", "Preview"), false, null, null) {
                        Box(it.size(120.dp, 180.dp).testTag("poster"))
                    }
                }
            }
        }
        val poster = compose.onNodeWithTag("poster")
        val preview = compose.onNode(isPopup())
        poster.performMouseInput { enter(center) }
        preview.assertExists()
        compose.runOnIdle { navigating = true }
        preview.assertDoesNotExist()
        poster.performMouseInput {
            exit()
            enter(center)
        }
        preview.assertDoesNotExist()
        compose.runOnIdle { navigating = false }
        poster.performMouseInput { moveTo(topLeft) }
        preview.assertExists()
    }
}
