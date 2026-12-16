package com.nuvio.app.features.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import com.nuvio.app.core.ui.NuvioTheme
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_search_remove_recent_search
import org.jetbrains.compose.resources.stringResource
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class TitleBarSearchTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun removingOneRecentSearchLeavesTheOtherClickable() {
        var history by mutableStateOf(listOf("Dune", "Arrival"))
        var selected: String? = null
        lateinit var remove: String
        compose.setContent {
            NuvioTheme {
                remove = stringResource(Res.string.compose_search_remove_recent_search)
                SearchRecentSection(history, { selected = it }, { history = history - it })
            }
        }
        compose.onAllNodesWithContentDescription(remove)[0].performMouseInput { click() }
        compose.onNodeWithText("Dune").assertDoesNotExist()
        compose.runOnIdle { assertEquals(null, selected) }
        compose.onNodeWithText("Arrival").assertIsDisplayed().performMouseInput { click() }
        compose.runOnIdle { assertEquals("Arrival", selected) }
    }
}
