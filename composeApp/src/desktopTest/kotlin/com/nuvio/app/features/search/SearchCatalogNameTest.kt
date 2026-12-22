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
import com.nuvio.app.core.i18n.localizedMediaTypeLabel
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.HomeCatalogSettingsItem
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeCatalogRowSection
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchCatalogNameTest {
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
    private val addon = ManagedAddon(
        manifestUrl = catalog.manifestUrl,
        manifest = AddonManifest(
            id = "addon",
            name = catalog.addonName,
            description = "",
            version = "1.0",
            resources = emptyList(),
            types = listOf("movie", "series"),
            transportUrl = catalog.manifestUrl,
        ),
    )
    private val movie = CatalogTarget.Addon(catalog.manifestUrl, catalog.type, catalog.catalogId)
    private val result = HomeCatalogSection(
        key = "addon:search:movie:seasonal:winter:2026",
        title = "${catalog.catalogName} • ${localizedMediaTypeLabel(catalog.type)}",
        subtitle = catalog.addonName,
        addonName = catalog.addonName,
        target = movie,
        items = listOf(MetaPreview("1", catalog.type, "Winter")),
    )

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
            home.copy(key = server.key, addonKey = server.manifestUrl),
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

    @Test
    fun resultHeadingTracksEditsAndKeepsTheLocalizedType() {
        val type = localizedMediaTypeLabel(catalog.type)
        compose.setContent {
            NuvioTheme {
                HomeCatalogRowSection(result.withSearchCatalogName(settings.namedCatalogsByKey(), listOf(addon)))
            }
        }
        compose.onNodeWithText("${home.customTitle} • $type").assertExists()
        compose.runOnIdle { settings = listOf(home.copy(customTitle = "Winter favorites")) }
        compose.onNodeWithText("Winter favorites • $type").assertExists()
        compose.runOnIdle { settings = listOf(home.copy(customTitle = "  ")) }
        compose.onNodeWithText(result.title).assertExists()
        compose.runOnIdle { settings = listOf(home) }
        compose.onNodeWithText("${home.customTitle} • $type").assertExists()
        compose.runOnIdle { settings = emptyList() }
        compose.onNodeWithText(result.title).assertExists()
    }

    @Test
    fun resultUsesTheOriginalManifestAndLocalizedType() {
        compose.setContent {
            for (type in listOf(" movie ", " live sports ")) {
                val source = movie.copy(contentType = type, catalogId = "season:1")
                val section = result.copy(key = "addon:search:$type:season:1:winter:2026", target = source)
                val names = listOf(home.copy(key = "addon:$type:season:1")).namedCatalogsByKey()
                val expected = section.copy(title = "${home.customTitle} • ${localizedMediaTypeLabel(type)}")
                assertEquals(expected, section.withSearchCatalogName(names, listOf(addon)))

                val stale = section.copy(key = "old:search:$type:season:1:winter:2026")
                assertEquals(stale, stale.withSearchCatalogName(names, listOf(addon)))
            }
        }
    }

    @Test
    fun resultsRequireTheSameSourceTypeAndCatalog() {
        val otherUrl = "https://other.test/manifest.json"
        val sections = listOf(
            result.copy(key = "addon:search:series:seasonal:winter:2026", target = movie.copy(contentType = "series")),
            result.copy(key = "addon:search:movie:other:winter:2026", target = movie.copy(catalogId = "other")),
            result.copy(target = movie.copy(manifestUrl = otherUrl)),
            result.copy(target = CatalogTarget.Server("local", catalog.catalogId, catalog.type)),
        )
        compose.setContent {
            val names = settings.namedCatalogsByKey()
            sections.forEach { section ->
                assertEquals(section, section.withSearchCatalogName(names, listOf(addon)))
            }
            val other = addon.copy(manifestUrl = otherUrl, manifest = addon.manifest?.copy(transportUrl = otherUrl))
            val section = result.copy(target = movie.copy(manifestUrl = otherUrl))
            assertEquals(section, section.withSearchCatalogName(names, listOf(other)))
        }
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
                        homeCatalogs = settings.namedCatalogsByKey(),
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
