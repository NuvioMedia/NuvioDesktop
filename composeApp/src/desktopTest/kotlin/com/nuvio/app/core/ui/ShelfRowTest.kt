package com.nuvio.app.core.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.dragAndDrop
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nuvio.app.controller.LocalIsControllerNavigationActive
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_next
import nuvio.composeapp.generated.resources.action_previous
import org.jetbrains.compose.resources.getString
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShelfRowTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var state: LazyListState
    private lateinit var page: ScrollState
    private var clicks = 0
    private var navigating by mutableStateOf(false)
    private val row get() = compose.onNodeWithTag("row")
    private val next get() = compose.onNodeWithContentDescription(runBlocking { getString(Res.string.action_next) })
    private val previous get() = compose.onNodeWithContentDescription(runBlocking { getString(Res.string.action_previous) })

    @Test
    fun hoveringCatalogTitleKeepsTheBackdropVisibleAndTitleClickable() {
        val title = "Featured - Movies"
        compose.setContent {
            NuvioTheme {
                NuvioShelfSection(
                    title = title,
                    entries = listOf(1),
                    modifier = Modifier.width(800.dp).background(Color.Gray),
                    onTitleClick = { clicks++ },
                    onViewAllClick = { clicks++ },
                ) { Spacer(Modifier.size(80.dp)) }
            }
        }
        val header = compose.onNodeWithText(title)
        fun background() = header.captureToImage().toPixelMap()[500, 10]
        val original = background()
        header.performMouseInput { enter(center) }
        compose.waitForIdle()
        assertEquals(original, background())
        header.performMouseInput { click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun hoverShowsOnlyAvailableDirectionsAndPagingDoesNotOpenCards() {
        showRow(count = 10)
        next.assertDoesNotExist()
        row.performMouseInput { enter(center) }
        previous.assertDoesNotExist()
        next.performMouseInput { click() }
        waitForShelf("the first page settles") { state.firstVisibleItemIndex == 3 }
        previous.assertIsDisplayed()
        compose.runOnIdle { assertEquals(3, state.firstVisibleItemIndex) }
        next.performMouseInput { click() }
        waitForShelf("the end of the shelf") { !state.canScrollForward }
        next.assertDoesNotExist()
        compose.runOnIdle { assertFalse(state.canScrollForward) }
        previous.performMouseInput { click() }
        waitForShelf("the shelf pages back") { state.canScrollForward }
        next.assertIsDisplayed()
        row.performMouseInput { exit() }
        previous.assertDoesNotExist()
        next.assertDoesNotExist()
        assertEquals(0, clicks)
    }

    @Test
    fun shelfArrowsHideDuringControllerNavigation() {
        showRow(count = 12)
        row.performMouseInput { enter(center) }
        next.assertIsDisplayed()
        compose.runOnIdle { navigating = true }
        next.assertDoesNotExist()
        compose.runOnIdle { navigating = false }
        row.performMouseInput { moveTo(topLeft) }
        next.assertIsDisplayed()
    }

    @Test
    fun rtlMovesForwardFromTheLeftEdge() {
        showRow(count = 12, direction = LayoutDirection.Rtl)
        row.performMouseInput { enter(center) }
        val middle = row.fetchSemanticsNode().boundsInRoot.center.x
        assertTrue(next.fetchSemanticsNode().boundsInRoot.center.x < middle)
        next.performMouseInput { click() }
        waitForShelf("the first RTL page settles") { state.firstVisibleItemIndex == 3 }
        assertTrue(previous.fetchSemanticsNode().boundsInRoot.center.x > middle)
        compose.runOnIdle { assertEquals(3, state.firstVisibleItemIndex) }
        previous.performMouseInput { click() }
        waitForShelf("the start of the shelf") { !state.canScrollBackward }
        compose.runOnIdle { assertFalse(state.canScrollBackward) }
    }

    @Test
    fun shortRowsKeepTheirCardActionsWithoutArrows() {
        showRow(count = 3)
        row.performMouseInput { enter(center) }
        previous.assertDoesNotExist()
        next.assertDoesNotExist()
        row.performMouseInput { click() }
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test
    fun horizontalWheelMovesTheShelfAndVerticalWheelMovesThePage() {
        showRow(count = 12)
        row.performMouseInput {
            enter(center)
            scroll(Offset(1f, 0f))
        }
        waitForShelf("the horizontal wheel moves the shelf") { state.canScrollBackward }
        compose.runOnIdle {
            assertTrue(state.canScrollBackward)
            assertEquals(0, page.value)
        }
        row.performMouseInput { scroll(Offset(0f, 1f)) }
        waitForPageScroll()
        compose.runOnIdle { assertTrue(page.value > 0) }
    }

    @Test
    fun wheelOverArrowsStillScrollsTheShelfAndPage() {
        scrollOverArrows(LayoutDirection.Ltr, 1f)
    }

    @Test
    fun wheelOverArrowsFollowsRtlDirection() {
        scrollOverArrows(LayoutDirection.Rtl, -1f)
    }

    private fun scrollOverArrows(direction: LayoutDirection, forward: Float) {
        showRow(count = 12, direction = direction)
        row.performMouseInput { enter(center) }
        next.performMouseInput {
            moveTo(center)
            scroll(Offset(forward, 0f))
        }
        waitForShelf("the horizontal wheel moves the shelf") { state.canScrollBackward }
        compose.runOnIdle {
            assertTrue(state.canScrollBackward)
            assertEquals(0, page.value)
        }
        previous.performMouseInput {
            moveTo(center)
            scroll(Offset(-forward, 0f))
        }
        waitForShelf("the wheel returns to the start") { !state.canScrollBackward }
        compose.runOnIdle { assertFalse(state.canScrollBackward) }
        next.performMouseInput {
            moveTo(center)
            scroll(Offset(0f, 1f))
        }
        waitForPageScroll()
        compose.runOnIdle {
            assertTrue(page.value > 0)
            assertEquals(0, clicks)
        }
    }

    @Test
    fun draggingTheEpisodeScrollbarJumpsAcrossLongSeasons() {
        dragScrollbar(LayoutDirection.Ltr, start = 0.05f, end = 0.7f)
    }

    @Test
    fun rtlScrollbarStartsAtTheRight() {
        dragScrollbar(LayoutDirection.Rtl, start = 0.95f, end = 0.3f)
    }

    private fun dragScrollbar(direction: LayoutDirection, start: Float, end: Float) {
        showRow(count = 1000, direction = direction, scrollbar = true)
        row.performMouseInput {
            dragAndDrop(Offset(width * start, height - 3f), Offset(width * end, height - 3f))
        }
        waitForShelf("the scrollbar jumps across the season") { state.firstVisibleItemIndex in 600..850 }
        compose.runOnIdle {
            assertTrue(state.firstVisibleItemIndex in 600..850)
            assertEquals(0, clicks)
        }
    }

    private fun waitForShelf(description: String, condition: () -> Boolean) {
        compose.waitUntil(description, timeoutMillis = 15_000) {
            compose.runOnIdle { !state.isScrollInProgress && condition() }
        }
    }

    private fun waitForPageScroll() {
        compose.waitUntil("the vertical wheel moves the page", timeoutMillis = 15_000) {
            compose.runOnIdle { !page.isScrollInProgress && page.value > 0 }
        }
    }

    private fun showRow(count: Int, direction: LayoutDirection = LayoutDirection.Ltr, scrollbar: Boolean = false) {
        compose.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides direction,
                LocalIsControllerNavigationActive provides navigating,
            ) {
                state = rememberLazyListState()
                page = rememberScrollState()
                Column(Modifier.width(400.dp).height(150.dp).verticalScroll(page)) {
                    Box(Modifier.testTag("row")) {
                        ShelfRow(
                            state = state,
                            modifier = Modifier,
                            contentPadding = PaddingValues(),
                            horizontalArrangement = Arrangement.Start,
                            showScrollbar = scrollbar,
                        ) {
                            items(count) {
                                Box(Modifier.size(100.dp, 80.dp).clickable { clicks++ })
                            }
                        }
                    }
                    Spacer(Modifier.height(500.dp))
                }
            }
        }
        compose.waitForIdle()
    }
}
