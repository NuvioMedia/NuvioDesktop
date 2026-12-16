package com.nuvio.app.features.search

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import com.nuvio.app.LocalTitleBarSearch
import com.nuvio.app.TitleBarSearch
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.desktop.WindowsSearchBox
import com.nuvio.app.features.settings.SettingsScreen
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_search_remove_recent_search
import nuvio.composeapp.generated.resources.settings_playback_decoder_priority
import org.jetbrains.compose.resources.stringResource
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class TitleBarSearchTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun settingsUsesOneFieldAndLeavesCatalogAlone() {
        val search = TitleBarSearch()
        search.query.value = "Dune"
        search.openSearch = { error("Unexpected catalog navigation") }
        lateinit var label: String
        compose.setContent {
            label = stringResource(Res.string.settings_playback_decoder_priority)
            CompositionLocalProvider(LocalTitleBarSearch provides search) {
                Column {
                    WindowsSearchBox(0L, search)
                    NuvioTheme { SettingsScreen() }
                }
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput(label)
        compose.onNode(hasText(label) and !hasSetTextAction()).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(label, search.settingsQuery.value)
            assertEquals("Dune", search.query.value)
        }
    }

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
