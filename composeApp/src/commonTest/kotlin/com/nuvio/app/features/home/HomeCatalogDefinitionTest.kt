package com.nuvio.app.features.home

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class HomeCatalogDefinitionTest {
    private val definition = HomeCatalogDefinition(
        key = "addon:movie:popular",
        defaultTitle = "Popular - Movie",
        catalogName = "Popular",
        addonName = "Addon",
        manifestUrl = "https://example.com/manifest.json",
        type = "movie",
        catalogId = "popular",
        supportsPagination = true,
        descriptorSignature = "signature",
    )

    @Test
    fun `shows the type suffix by default`() {
        assertEquals("Popular - Movie", definition.titleFor(showCatalogType = true))
    }

    @Test
    fun `omits the type suffix when disabled`() {
        assertEquals("Popular", definition.titleFor(showCatalogType = false))
    }

    @Test
    fun `addon refresh signature tracks unresolved terminal and loaded manifest states`() {
        val pendingAddon = ManagedAddon(
            manifestUrl = "https://example.test/manifest.json",
            isRefreshing = true,
        )
        val failedAddon = pendingAddon.copy(
            isRefreshing = false,
            errorMessage = "Timed out",
        )
        val loadedAddon = pendingAddon.copy(
            manifest = AddonManifest(
                id = "addon",
                name = "Addon",
                description = "",
                version = "1.0.0",
                resources = listOf(AddonResource(name = "meta", types = listOf("movie"))),
                types = listOf("movie"),
                catalogs = emptyList(),
                transportUrl = pendingAddon.manifestUrl,
            ),
            isRefreshing = false,
        )

        val pendingSignature = buildAddonCatalogRefreshSignature(listOf(pendingAddon))
        val failedSignature = buildAddonCatalogRefreshSignature(listOf(failedAddon))
        val loadedSignature = buildAddonCatalogRefreshSignature(listOf(loadedAddon))

        assertTrue(pendingSignature.isNotEmpty())
        assertNotEquals(pendingSignature, failedSignature)
        assertNotEquals(pendingSignature, loadedSignature)
        assertNotEquals(failedSignature, loadedSignature)
    }

    @Test
    fun `catalog cache keys ignore the addon display name and refresh state`() {
        val localAddon = catalogAddon()
        val serverAddon = localAddon.copy(userSetName = "My addon", errorMessage = "Timed out")

        val localKeys = buildHomeCatalogDefinitions(listOf(localAddon)).map(HomeCatalogDefinition::cacheKey)
        val serverDefinitions = buildHomeCatalogDefinitions(listOf(serverAddon))

        assertEquals(localKeys, serverDefinitions.map(HomeCatalogDefinition::cacheKey))
        assertEquals("My addon", serverDefinitions.single().addonName)
    }

    @Test
    fun `catalog cache keys change when the manifest changes`() {
        val addon = catalogAddon()
        val updated = addon.copy(manifest = addon.manifest?.copy(version = "2.0.0"))

        assertNotEquals(
            buildHomeCatalogDefinitions(listOf(addon)).single().cacheKey,
            buildHomeCatalogDefinitions(listOf(updated)).single().cacheKey,
        )
    }

    private fun catalogAddon() = ManagedAddon(
        manifestUrl = "https://example.test/manifest.json",
        manifest = AddonManifest(
            id = "addon",
            name = "Addon",
            description = "",
            version = "1.0.0",
            resources = listOf(AddonResource(name = "catalog", types = listOf("movie"))),
            types = listOf("movie"),
            catalogs = listOf(AddonCatalog(type = "movie", id = "popular", name = "Popular")),
            transportUrl = "https://example.test/manifest.json",
        ),
    )
    @Test
    fun `showInHome only controls home rows while preserving catalog descriptors`() {
        val addon = ManagedAddon(
            manifestUrl = "https://example.test/manifest.json",
            manifest = AddonManifest(
                id = "addon",
                name = "Addon",
                description = "",
                version = "1.0.0",
                resources = listOf(AddonResource(name = "catalog", types = listOf("movie", "series"))),
                types = listOf("movie", "series"),
                catalogs = listOf(
                    AddonCatalog(type = "movie", id = "hidden-movies", name = "Hidden Movies", showInHome = false),
                    AddonCatalog(type = "movie", id = "visible-movies", name = "Visible Movies"),
                    AddonCatalog(type = "series", id = "visible-series", name = "Series"),
                ),
                transportUrl = "https://example.test/manifest.json",
            ),
        )

        assertEquals(listOf("hidden-movies", "visible-movies", "visible-series"), addon.manifest!!.catalogs.map { it.id })
        assertEquals(listOf("visible-movies", "visible-series"), buildHomeCatalogDefinitions(listOf(addon)).map { it.catalogId })
    }


    @Test
    fun `addon refresh signature tracks showInHome changes without changing visible catalog cache keys`() {
        val addon = catalogAddon().let { original ->
            val manifest = requireNotNull(original.manifest)
            original.copy(
                manifest = manifest.copy(
                    catalogs = manifest.catalogs + AddonCatalog(
                        type = "series",
                        id = "series",
                        name = "Series",
                    ),
                ),
            )
        }
        val hidden = addon.copy(
            manifest = addon.manifest?.let { manifest ->
                manifest.copy(
                    catalogs = manifest.catalogs.map { catalog ->
                        if (catalog.id == "popular") catalog.copy(showInHome = false) else catalog
                    },
                )
            },
        )

        assertNotEquals(
            buildAddonCatalogRefreshSignature(listOf(addon)),
            buildAddonCatalogRefreshSignature(listOf(hidden)),
        )
        assertEquals(
            buildHomeCatalogDefinitions(listOf(addon)).single { it.catalogId == "series" }.cacheKey,
            buildHomeCatalogDefinitions(listOf(hidden)).single { it.catalogId == "series" }.cacheKey,
        )
    }

}
