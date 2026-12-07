package com.nuvio.app.features.home

import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.watched.watchedItemKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeCatalogSectionTest {
    @Test
    fun `hiding watched posters leaves partial shows and drops fully watched rows`() {
        val movie = MetaPreview("tt1", "movie", "Watched movie")
        val complete = MetaPreview("tt2", "tv", "Fully watched series")
        val partial = MetaPreview("tt3", "series", "Partially watched series")
        val unseen = MetaPreview("tt4", "movie", "Unwatched movie")
        val mixed = section(40, hasMore = true).copy(items = listOf(movie, partial, complete, unseen))
        val allWatched = mixed.copy(key = "finished", items = listOf(movie, complete))

        val visible = listOf(allWatched, mixed).withoutWatchedPosters(
            watchedKeys = setOf(watchedItemKey("movie", "tt1"), watchedItemKey("series", "tt3", 1, 1)),
            fullyWatchedSeriesKeys = setOf(watchedItemKey("series", "tt2")),
        )

        assertEquals(listOf(mixed.copy(items = listOf(partial, unseen))), visible)
        assertEquals(listOf(movie, partial, complete, unseen), mixed.items)
    }

    @Test
    fun `can open catalog when page has more below preview limit`() {
        val section = section(
            availableItemCount = 11,
            hasMore = true,
        )

        assertTrue(section.canOpenCatalog(previewLimit = 18))
    }

    @Test
    fun `can open catalog when non paginated section exceeds preview limit`() {
        val section = section(
            availableItemCount = 19,
            hasMore = false,
        )

        assertTrue(section.canOpenCatalog(previewLimit = 18))
    }

    @Test
    fun `cannot open catalog when section fits preview and has no more pages`() {
        val section = section(
            availableItemCount = 11,
            hasMore = false,
        )

        assertFalse(section.canOpenCatalog(previewLimit = 18))
    }

    private fun section(
        availableItemCount: Int,
        hasMore: Boolean,
    ): HomeCatalogSection =
        HomeCatalogSection(
            key = "addon:movie:popular",
            title = "Popular",
            subtitle = "Addon",
            addonName = "Addon",
            target = CatalogTarget.Addon(
                manifestUrl = "https://example.com/manifest.json",
                contentType = "movie",
                catalogId = "popular",
                supportsPagination = hasMore,
            ),
            items = listOf(
                MetaPreview(
                    id = "tt1",
                    type = "movie",
                    name = "Movie",
                ),
            ),
            availableItemCount = availableItemCount,
            hasMore = hasMore,
        )
}
