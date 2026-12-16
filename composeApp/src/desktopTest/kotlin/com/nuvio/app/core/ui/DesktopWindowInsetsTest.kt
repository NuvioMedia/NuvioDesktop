package com.nuvio.app.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.nuvio.app.TitleBarSearch
import com.nuvio.app.features.player.playerCaptionPadding
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.WindowsTitleBar
import org.junit.Assume.assumeTrue
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class DesktopWindowInsetsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun titleBarClearanceSurvivesScalingAndFullscreenWithoutMovingTheBackdropOrResettingContent() {
        assumeTrue(DesktopHostOs.current == DesktopHostOs.MACOS)
        verifyTitleBarInsets(windows = false, expectedTop = 56f)
    }

    @Test
    fun extendedWindowsCaptionClearsControlsWithoutMovingBackdrop() {
        verifyTitleBarInsets(windows = true, expectedTop = 96f)
    }

    @Test
    fun playerClearsTheRestoredCaptionAfterFullscreen() {
        assumeTrue(DesktopHostOs.current == DesktopHostOs.WINDOWS)
        val fullscreen = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.5f)) {
                ProvideDesktopWindowInsets(isFullscreen = fullscreen.value, windowsTitleBar = true) {
                    Box(Modifier.fillMaxSize().playerCaptionPadding()) {
                        Box(Modifier.fillMaxSize().testTag("video"))
                    }
                }
            }
        }
        assertTop("video", 72f)
        repeat(2) {
            compose.runOnIdle { fullscreen.value = true }
            assertTop("video", 0f)
            compose.runOnIdle { fullscreen.value = false }
            assertTop("video", 72f)
        }
    }

    @Test
    fun windowsCaptionButtonsControlTheWindow() {
        assumeTrue(DesktopHostOs.current == DesktopHostOs.WINDOWS)
        val state = WindowState(placement = WindowPlacement.Floating, width = 900.dp)
        var closeRequests = 0
        compose.setContent { WindowsTitleBar(0L, state) { closeRequests++ } }

        compose.onNodeWithContentDescription("Maximize").performClick()
        compose.runOnIdle { assertEquals(WindowPlacement.Maximized, state.placement) }
        compose.onNodeWithContentDescription("Restore").performClick()
        compose.runOnIdle { assertEquals(WindowPlacement.Floating, state.placement) }
        compose.onNodeWithContentDescription("Minimize").performClick()
        compose.runOnIdle { assertEquals(true, state.isMinimized) }
        compose.onNodeWithContentDescription("Close").performClick()
        compose.runOnIdle { assertEquals(1, closeRequests) }
    }

    @Test
    fun titleBarSearchSharesTextWithSearchTab() {
        val search = TitleBarSearch()
        var opened = false
        search.openSearch = { opened = true }
        val state = WindowState(placement = WindowPlacement.Floating, width = 900.dp)
        compose.setContent {
            Box(Modifier.fillMaxSize()) { WindowsTitleBar(0L, state, search) {} }
        }
        val input = compose.onNode(hasSetTextAction())
        input.performClick()
        input.performTextInput("Arrival")
        compose.runOnIdle {
            assertEquals(true, opened)
            assertEquals("Arrival", search.query.value)
        }
        input.performTextClearance()
        compose.runOnIdle { assertEquals("", search.query.value) }
    }

    private fun verifyTitleBarInsets(windows: Boolean, expectedTop: Float) {
        val fullscreen = mutableStateOf(false)
        val uiScale = mutableFloatStateOf(1f)
        var contentIdentity: Any? = null

        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f)) {
                ProvideDesktopWindowInsets(isFullscreen = fullscreen.value, windowsTitleBar = windows) {
                    val identity = remember { Any() }
                    SideEffect { contentIdentity = identity }
                    NuvioTheme(desktopUiScale = uiScale.floatValue) {
                        Box(Modifier.fillMaxSize().testTag("backdrop")) {
                            Box(Modifier.statusBarsPadding()) {
                                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                                    Box(Modifier.size(40.dp).testTag("control"))
                                }
                            }
                        }
                    }
                }
            }
        }

        assertTop("backdrop", 0f)
        assertTop("control", expectedTop)
        val initialIdentity = contentIdentity
        val initialControlWidth = compose.onNodeWithTag("control").fetchSemanticsNode().boundsInRoot.width

        compose.runOnIdle { uiScale.floatValue = 1.18f }
        assertTop("control", expectedTop)
        assertEquals(
            initialControlWidth * 1.18f,
            compose.onNodeWithTag("control").fetchSemanticsNode().boundsInRoot.width,
            1f,
        )

        compose.runOnIdle { fullscreen.value = true }
        assertTop("backdrop", 0f)
        assertTop("control", 0f)
        assertSame(initialIdentity, contentIdentity)

        compose.runOnIdle { fullscreen.value = false }
        assertTop("backdrop", 0f)
        assertTop("control", expectedTop)
        assertSame(initialIdentity, contentIdentity)
    }

    private fun assertTop(tag: String, expected: Float) {
        assertEquals(expected, compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top, 1f)
    }
}
