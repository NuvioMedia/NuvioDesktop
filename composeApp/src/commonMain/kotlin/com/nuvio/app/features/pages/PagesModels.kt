package com.nuvio.app.features.pages

import kotlinx.serialization.Serializable

// Pages, menus and per-page row layouts.
//
// Built-in pages (Home, Movies, TV Shows, Anime) show every addon's matching catalogs until the user narrows an addon
// down in Settings › Pages › Addons. The user's own pages are the opposite: they show only the addons assigned to them.

object BuiltInPages {
    const val HOME = "home"
    const val MOVIE = "movie"
    const val SERIES = "series"
    const val ANIME = "anime"

    val all: List<String> = listOf(HOME, MOVIE, SERIES, ANIME)

    /** The pages Home splits into when Split is on ([PagesSettings.splitPages]). */
    val split: List<String> = listOf(MOVIE, SERIES, ANIME)

    fun label(id: String): String = when (id) {
        HOME -> "Home"
        MOVIE -> "Movies"
        SERIES -> "TV Shows"
        ANIME -> "Anime"
        else -> id
    }

    fun isBuiltIn(id: String): Boolean = id in all
}

/** How a row draws its items. [Auto] follows the addon's own poster shape and the global landscape setting. */
@Serializable
enum class RowShape { Auto, Poster, Card }

/** A page as rows (one shelf per catalog) or as one merged grid of everything on it. */
@Serializable
enum class PageView { Rows, Grid }

@Serializable
data class CustomPage(
    val id: String,
    val name: String,
    /** Addon manifest ids shown on this page. */
    val addons: List<String> = emptyList(),
    /** Catalog types kept (movie, series, …); empty keeps every type. */
    val rowTypes: List<String> = emptyList(),
)

@Serializable
data class PageLayout(
    /** Row keys in the user's order; rows not listed follow in their natural order. */
    val rowOrder: List<String> = emptyList(),
    val hiddenRows: Set<String> = emptySet(),
    /** Locked rows can't be dragged and stay where they are when the page is sorted. */
    val lockedRows: Set<String> = emptySet(),
    val rowTitles: Map<String, String> = emptyMap(),
    val rowShapes: Map<String, RowShape> = emptyMap(),
    /** The page-wide shape; a row's own shape wins. */
    val cardShape: RowShape = RowShape.Auto,
    val view: PageView = PageView.Rows,
)

@Serializable
data class PagesSettings(
    val customPages: List<CustomPage> = emptyList(),
    /** addon manifest id → the built-in pages it's limited to; an addon missing from the map shows on all of them. */
    val addonPages: Map<String, List<String>> = emptyMap(),
    val layouts: Map<String, PageLayout> = emptyMap(),
    /** Page ids in menu order; pages not listed follow. */
    val menuOrder: List<String> = emptyList(),
    val hiddenMenu: Set<String> = emptySet(),
    /**
     * Split: off (the default, as Nuvio) the menu has one Home with everything on it; on, Movies, TV Shows and Anime
     * get pages of their own beside Home.
     */
    val splitPages: Boolean = false,
) {
    fun layoutOf(pageId: String): PageLayout = layouts[pageId] ?: PageLayout()

    fun pageName(pageId: String): String =
        customPages.firstOrNull { it.id == pageId }?.name ?: BuiltInPages.label(pageId)

    /** Every page id (built-in and custom) in menu order. */
    fun allPagesInOrder(): List<String> {
        val all = BuiltInPages.all + customPages.map { it.id }
        val known = menuOrder.filter { it in all }
        return known + all.filterNot { it in known }
    }

    /** Pages shown in the menu. Home is always shown. */
    fun isMenuHidden(id: String): Boolean = id != BuiltInPages.HOME &&
        ((!splitPages && id in BuiltInPages.split) || id in hiddenMenu)

    fun menuPages(): List<String> = allPagesInOrder().filterNot(::isMenuHidden)
}

fun showsOnPage(pages: Map<String, List<String>>, addonId: String, page: String): Boolean {
    val only = pages[addonId] ?: return true
    return page in only
}

/** Turns one built-in page on or off for an addon. Back on every page, it drops out of the map (the default). */
fun setAddonPage(pages: Map<String, List<String>>, addonId: String, page: String, on: Boolean): Map<String, List<String>> {
    val current = pages[addonId] ?: BuiltInPages.all
    val next = BuiltInPages.all.filter { id -> if (id == page) on else id in current }
    return if (next.size == BuiltInPages.all.size) pages - addonId else pages + (addonId to next)
}

/**
 * Orders [keys] by the layout: the saved order first, new rows after in their natural order. Locked rows keep the
 * position they were saved at.
 */
fun orderRows(keys: List<String>, layout: PageLayout): List<String> {
    if (layout.rowOrder.isEmpty()) return keys
    val present = keys.toSet()
    val saved = layout.rowOrder.filter { it in present }
    val savedSet = saved.toSet()
    return saved + keys.filterNot { it in savedSet }
}

/** Sorts rows A–Z by title, leaving locked rows at their indexes. */
fun sortRowsAz(keys: List<String>, titleOf: (String) -> String, locked: Set<String>): List<String> {
    val sorted = keys.filterNot { it in locked }.sortedBy { titleOf(it).lowercase() }.iterator()
    return keys.map { key -> if (key in locked) key else sorted.next() }
}
