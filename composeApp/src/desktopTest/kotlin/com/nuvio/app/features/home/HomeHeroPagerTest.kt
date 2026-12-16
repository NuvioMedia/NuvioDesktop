package com.nuvio.app.features.home

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.nuvio.app.DesktopSidebarCollapsedWidth
import com.nuvio.app.core.ui.LocalVerticalBarWidth
import com.nuvio.app.features.home.components.HomeHeroSection
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeHeroPagerTest {
    @get:Rule
    val compose = createComposeRule()

    private val items = List(8) { index ->
        MetaPreview(id = "hero-$index", type = "movie", name = "Hero $index")
    }

    @Test
    fun backdropFillsTheWindowAndScrollsAwayWithTheHero() {
        val state = LazyListState()
        val sidebar = DesktopSidebarCollapsedWidth
        val viewportHeight = 700.dp
        compose.setContent {
            CompositionLocalProvider(LocalVerticalBarWidth provides sidebar) {
                LazyColumn(
                    modifier = Modifier.size(900.dp + sidebar, viewportHeight).testTag("window"),
                    state = state,
                    contentPadding = PaddingValues(start = sidebar),
                ) {
                    item { HomeHeroSection(items.take(1), viewportHeight = viewportHeight, listState = state) }
                    item { Spacer(Modifier.size(200.dp, viewportHeight).testTag("catalog")) }
                }
            }
        }

        val window = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        val backdrop = compose.onNodeWithContentDescription("Hero 0")
        val catalog = compose.onNodeWithTag("catalog")
        assertEquals(window, backdrop.fetchSemanticsNode().boundsInRoot)
        val row = catalog.fetchSemanticsNode().boundsInRoot
        assertTrue(row.left > window.left && row.top < window.bottom)
        assertTrue(compose.onNodeWithText("Hero 0").fetchSemanticsNode().boundsInRoot.left >= row.left)

        compose.runOnIdle { state.requestScrollToItem(0, 180) }
        assertEquals(window.bottom - 180f, backdrop.fetchSemanticsNode().boundsInRoot.bottom, 1f)
        assertEquals(row.top - 180f, catalog.fetchSemanticsNode().boundsInRoot.top, 1f)

        compose.runOnIdle { state.requestScrollToItem(1) }
        backdrop.assertDoesNotExist()
        catalog.assertIsDisplayed()
    }

    @Test
    fun swipingAcrossEitherEndSelectsTheFirstAndLastTitles() {
        showHero()

        swipeRight()
        assertSettledHero(expectedIndex = 7)

        compose.onNodeWithTag("hero").performTouchInput {
            swipe(Offset(width * 0.7f, height * 0.3f), Offset(width * 0.3f, height * 0.3f))
        }
        assertSettledHero(expectedIndex = 0)
    }

    @Test
    fun automaticCyclingWrapsFromLastToFirst() {
        showHero()
        swipeRight()
        assertSettledHero(expectedIndex = 7)

        compose.mainClock.advanceTimeBy(6_000L)
        assertSettledHero(expectedIndex = 0)
    }

    private fun showHero() {
        compose.setContent {
            MaterialTheme {
                HomeHeroSection(
                    items = items,
                    modifier = Modifier.width(960.dp).testTag("hero"),
                )
            }
        }
        compose.onNodeWithText("Hero 0").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
    }

    private fun swipeRight() {
        compose.onNodeWithTag("hero").performTouchInput {
            swipe(Offset(width * 0.3f, height * 0.3f), Offset(width * 0.7f, height * 0.3f))
        }
    }

    private fun assertSettledHero(expectedIndex: Int) {
        val intermediateTitle = (1..6)
            .map { hasText("Hero $it") }
            .reduce { matcher, next -> matcher or next }
        compose.mainClock.advanceTimeBy(1_600L)
        compose.onAllNodes(intermediateTitle).assertCountEquals(0)
        compose.onNodeWithText("Hero $expectedIndex").assertIsDisplayed()
    }
}
