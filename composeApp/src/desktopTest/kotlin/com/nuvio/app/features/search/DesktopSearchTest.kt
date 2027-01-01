package com.nuvio.app.features.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.nuvio.app.AppScreenTab
import com.nuvio.app.RootTabHost
import com.nuvio.app.controller.ControllerEvent
import com.nuvio.app.controller.ControllerFocusEngine
import com.nuvio.app.controller.XboxButton
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DesktopSearchTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun openingSearchAcceptsTypingImmediately() {
        var tab by mutableStateOf(AppScreenTab.Home)
        compose.setContent {
            NuvioTheme {
                RootTabHost(selectedTab = tab) {
                    if (it == AppScreenTab.Search) SearchScreen()
                }
            }
        }
        compose.runOnIdle { tab = AppScreenTab.Search }
        compose.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun returningToSearchKeepsTheScrollPosition() {
        var tab by mutableStateOf(AppScreenTab.Search)
        val listState = LazyListState()
        fun position() = compose.runOnIdle { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
        compose.setContent {
            NuvioTheme {
                Box(Modifier.size(400.dp, 200.dp)) {
                    RootTabHost(selectedTab = tab) {
                        if (it == AppScreenTab.Search) SearchScreen(listState = listState)
                    }
                }
            }
        }
        compose.runOnIdle { listState.requestScrollToItem(1) }
        val scrolled = position()
        assertNotEquals(0 to 0, scrolled)

        compose.runOnIdle { tab = AppScreenTab.Library }
        compose.runOnIdle { tab = AppScreenTab.Search }

        assertEquals(scrolled, position())
    }

    @Test
    fun controllerCanFocusAndClearSearch() {
        compose.setContent { NuvioTheme { SearchScreen() } }
        compose.runOnIdle { assertTrue(ControllerFocusEngine.handleEvent(ControllerEvent.ButtonPressed(XboxButton.Y))) }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("Test")
        compose.runOnIdle { assertTrue(ControllerFocusEngine.handleEvent(ControllerEvent.ButtonPressed(XboxButton.X))) }
        field.assertTextContains("")
    }

    @Test
    fun typingDoesNotTrapTabFocus() {
        lateinit var focus: FocusManager
        compose.setContent {
            NuvioTheme {
                focus = LocalFocusManager.current
                SearchScreen(searchFocusRequestCount = 1)
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("Test")
        compose.runOnIdle { assertTrue(focus.moveFocus(FocusDirection.Next)) }
        field.assertIsNotFocused()
    }
}
