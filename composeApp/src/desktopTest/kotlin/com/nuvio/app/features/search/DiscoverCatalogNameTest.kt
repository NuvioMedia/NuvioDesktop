package com.nuvio.app.features.search

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogSettingsItem
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class DiscoverCatalogNameTest {
    @get:Rule
    val compose = createComposeRule()

    private val catalog = DiscoverCatalogOption(
        key = "addon:movie:seasonal",
        addonName = "Addon",
        manifestUrl = "https://example.test/manifest.json",
        type = "movie",
        catalogId = "seasonal",
        catalogName = "Christmas Is Here",
    )
    private val home = HomeCatalogSettingsItem(
        key = catalog.key,
        defaultTitle = "Christmas Is Here - Movie",
        addonName = catalog.addonName,
        addonKey = catalog.manifestUrl,
        customTitle = "Films de Noël",
        enabled = false,
    )
    private var settings by mutableStateOf(listOf(home))
    private var selectedKey by mutableStateOf(catalog.key)

    @Test
    fun hiddenCatalogUsesLiveDisplayNameInSelectionAndMenu() {
        val other = catalog.copy(
            key = "other:movie:seasonal",
            manifestUrl = "https://other.test/manifest.json",
            catalogName = "Other",
        )
        selectedKey = other.key
        showCatalogs(other, catalog)
        compose.onNodeWithText("Other").performClick()
        compose.onNodeWithText(home.customTitle).performClick()
        compose.runOnIdle { assertEquals(catalog.key, selectedKey) }
        compose.onNodeWithText(home.customTitle).performClick()

        compose.runOnIdle { settings = listOf(home.copy(customTitle = "Winter", enabled = true)) }
        compose.onAllNodesWithText("Winter").assertCountEquals(2)
        compose.runOnIdle { settings = listOf(home.copy(customTitle = "  ")) }
        compose.onAllNodesWithText(catalog.catalogName).assertCountEquals(2)
        compose.runOnIdle { settings = listOf(home) }
        compose.onAllNodesWithText(home.customTitle).assertCountEquals(2)
        compose.runOnIdle { settings = emptyList() }
        compose.onAllNodesWithText(catalog.catalogName).assertCountEquals(2)
    }

    @Test
    fun otherTypesSourcesAndServersKeepTheirNames() {
        val server = catalog.copy(
            key = "server:local:seasonal",
            manifestUrl = "",
            catalogName = "Library",
            server = CatalogTarget.Server("local", "seasonal", "movie"),
        )
        settings = listOf(
            home,
            home.copy(key = "addon:series:classic"),
            home.copy(key = server.key, addonKey = "local"),
        )
        showCatalogs(
            catalog.copy(manifestUrl = "https://other.test/manifest.json"),
            catalog.copy(key = "addon:movie:classic", catalogId = "classic", catalogName = "Classics"),
            server,
        )
        compose.onNodeWithText(catalog.catalogName).performClick()
        compose.onNodeWithText("Classics").assertExists()
        compose.onNodeWithText("Library").assertExists()
        compose.onNodeWithText(home.customTitle).assertDoesNotExist()
    }

    private fun showCatalogs(vararg options: DiscoverCatalogOption) {
        compose.setContent {
            NuvioTheme {
                LazyColumn {
                    discoverContent(
                        state = DiscoverUiState(
                            typeOptions = listOf("movie"),
                            selectedType = "movie",
                            catalogOptions = options.toList(),
                            selectedCatalogKey = selectedKey,
                        ),
                        homeCatalogs = settings,
                        isSourceLoading = false,
                        columns = 3,
                        networkCondition = NetworkCondition.Unknown,
                        onTypeSelected = {},
                        onCatalogSelected = { selectedKey = it },
                        onGenreSelected = {},
                    )
                }
            }
        }
    }
}
