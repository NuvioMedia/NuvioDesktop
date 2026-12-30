package com.nuvio.app.features.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.AppScreenTab
import com.nuvio.app.controller.ControllerDirection
import com.nuvio.app.controller.ControllerFocusEngine
import com.nuvio.app.controller.ControllerManager
import com.nuvio.app.controller.ControllerNavigationHost
import com.nuvio.app.controller.ProvideControllerRowLazyListState
import com.nuvio.app.controller.RegisterControllerVerticalScroll
import com.nuvio.app.controller.controllerFocusable
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.navigation.TabsRoute
import org.junit.Rule
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeKeyboardNavigationTest {
    @get:Rule val compose = createComposeRule()

    private val list = LazyListState()

    private fun showShelves(viewportHeight: Dp, initialRow: Int, spacing: Dp = 0.dp) {
        compose.setContent {
            NuvioTheme {
                ControllerNavigationHost(TabsRoute, AppScreenTab.Home, onBack = { false })
                LazyColumn(
                    state = list,
                    verticalArrangement = Arrangement.spacedBy(spacing),
                    modifier = Modifier.size(720.dp, viewportHeight).then(RegisterControllerVerticalScroll(list)),
                ) {
                    items(8) { index ->
                        val row = rememberLazyListState()
                        ProvideControllerRowLazyListState(row) {
                            LazyRow(state = row) {
                                item {
                                    Spacer(
                                        Modifier.size(160.dp, 260.dp).controllerFocusable(
                                            id = "poster_$index",
                                            groupKey = "shelf_$index",
                                            onSelect = {},
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            assertTrue(ControllerFocusEngine.requestFocus("poster_$initialRow", triggerScroll = false))
        }
    }

    private fun down() {
        compose.runOnIdle {
            assertTrue(ControllerManager.dispatchKeyboardNavigation(ControllerDirection.Down))
        }
    }

    @AfterTest
    fun clearFocus() {
        compose.runOnIdle {
            ControllerFocusEngine.clearFocus()
            ControllerManager.forceDeactivateController()
        }
    }

    @Test
    fun downDuringAScrollAnimatesToTheNextShelf() {
        showShelves(viewportHeight = 640.dp, initialRow = 1)
        down()
        compose.mainClock.advanceTimeBy(112)
        compose.runOnIdle {
            assertEquals("poster_2", ControllerFocusEngine.focusedNodeId.value)
            assertTrue(list.isScrollInProgress)
        }
        down()
        compose.mainClock.advanceTimeBy(32)
        val midway = compose.runOnIdle {
            assertEquals("poster_3", ControllerFocusEngine.focusedNodeId.value)
            assertTrue(list.isScrollInProgress)
            list.layoutInfo.visibleItemsInfo.first { it.index == 3 }.offset
        }
        compose.mainClock.advanceTimeBy(320)
        compose.runOnIdle {
            assertEquals("poster_3", ControllerFocusEngine.focusedNodeId.value)
            assertTrue(list.layoutInfo.visibleItemsInfo.first { it.index == 3 }.offset < midway)
        }
    }

    @Test
    fun repeatedDownFindsOffscreenShelvesDuringTheScroll() {
        showShelves(viewportHeight = 360.dp, initialRow = 0, spacing = 112.dp)
        compose.runOnIdle { assertEquals(listOf(0), list.layoutInfo.visibleItemsInfo.map { it.index }) }
        down()
        compose.mainClock.advanceTimeBy(144)
        compose.runOnIdle {
            assertEquals("poster_1", ControllerFocusEngine.focusedNodeId.value)
            assertTrue(list.isScrollInProgress)
        }
        down()
        compose.mainClock.advanceTimeBy(340)
        compose.runOnIdle {
            assertEquals("poster_2", ControllerFocusEngine.focusedNodeId.value)
            val row = list.layoutInfo.visibleItemsInfo.first { it.index == 2 }
            val viewportCenter = list.layoutInfo.viewportSize.height / 2
            assertTrue(abs(row.offset + row.size / 2 - viewportCenter) < row.size / 10)
        }
    }
}
