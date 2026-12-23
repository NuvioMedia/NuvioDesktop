package com.nuvio.app.features.pages

import com.nuvio.app.features.home.HomeCatalogDefinition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PagesModelsTest {
    @Test
    fun addonMissingFromTheMapShowsOnEveryBuiltInPage() {
        BuiltInPages.all.forEach { assertTrue(showsOnPage(emptyMap(), "a", it)) }
    }

    @Test
    fun turningAPageOffNarrowsTheAddonAndTurningItBackOnDropsItFromTheMap() {
        val off = setAddonPage(emptyMap(), "a", BuiltInPages.ANIME, on = false)
        assertEquals(listOf(BuiltInPages.HOME, BuiltInPages.MOVIE, BuiltInPages.SERIES), off["a"])
        assertFalse(showsOnPage(off, "a", BuiltInPages.ANIME))
        assertTrue(showsOnPage(off, "b", BuiltInPages.ANIME))
        assertEquals(emptyMap(), setAddonPage(off, "a", BuiltInPages.ANIME, on = true))
    }

    @Test
    fun savedOrderComesFirstAndNewRowsFollowInNaturalOrder() {
        val layout = PageLayout(rowOrder = listOf("c", "gone", "a"))
        assertEquals(listOf("c", "a", "b", "d"), orderRows(listOf("a", "b", "c", "d"), layout))
        assertEquals(listOf("a", "b"), orderRows(listOf("a", "b"), PageLayout()))
    }

    @Test
    fun sortAzKeepsLockedRowsInPlace() {
        val titles = mapOf("1" to "Zeta", "2" to "alpha", "3" to "Mid", "4" to "Beta")
        assertEquals(listOf("2", "4", "3", "1"), sortRowsAz(listOf("1", "2", "3", "4"), titles::getValue, emptySet()))
        assertEquals(listOf("2", "3", "4", "1"), sortRowsAz(listOf("2", "3", "4", "1"), titles::getValue, setOf("3")))
        assertEquals(listOf("2", "1", "4", "3"), sortRowsAz(listOf("3", "1", "2", "4"), titles::getValue, setOf("1")))
    }

    @Test
    fun menuKeepsHomeAndListsCustomPagesAfterSavedOrder() {
        val settings = PagesSettings(
            customPages = listOf(CustomPage(id = "kids", name = "Kids")),
            menuOrder = listOf(BuiltInPages.ANIME, BuiltInPages.HOME),
            hiddenMenu = setOf(BuiltInPages.HOME, BuiltInPages.SERIES),
            splitPages = true,
        )
        assertEquals(
            listOf(BuiltInPages.ANIME, BuiltInPages.HOME, BuiltInPages.MOVIE, BuiltInPages.SERIES, "kids"),
            settings.allPagesInOrder(),
        )
        assertEquals(listOf(BuiltInPages.ANIME, BuiltInPages.HOME, BuiltInPages.MOVIE, "kids"), settings.menuPages())
        assertEquals("Kids", settings.pageName("kids"))
    }

    @Test
    fun animeRowsAreRecognisedByTypeOrName() {
        fun def(key: String, type: String, name: String, addon: String) = HomeCatalogDefinition(
            key = key, defaultTitle = name, catalogName = name, addonName = addon, manifestUrl = "",
            type = type, catalogId = key, supportsPagination = false, descriptorSignature = "",
        )
        assertTrue(def("x:anime:top", "anime", "Top", "X").isAnime())
        assertTrue(def("kitsu-addon:series:trending", "series", "Trending", "Kitsu").isAnime())
        assertTrue(def("x:series:mal-top", "series", "MAL Top", "X").isAnime())
        assertFalse(def("tmdb:movie:popular", "movie", "Popular", "TMDB").isAnime())
        assertFalse(def("tmdb:series:normal", "series", "Animal Planet", "TMDB").isAnime())
    }
}
