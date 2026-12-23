package com.nuvio.app.features.pages

import co.touchlab.kermit.Logger
import com.nuvio.app.core.poster.CustomPosterScreen
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.home.HomeCatalogDefinition
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.buildHomeCatalogDefinitions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlin.random.Random

/** One catalog row on a page, with the user's choices for it applied. */
data class PageRow(
    val key: String,
    val definition: HomeCatalogDefinition,
    val title: String,
    val defaultTitle: String,
    val shape: RowShape,
    val hidden: Boolean,
    val locked: Boolean,
)

sealed interface PageRowLoad {
    data object Loading : PageRowLoad
    data class Loaded(val section: HomeCatalogSection) : PageRowLoad
    data class Failed(val message: String) : PageRowLoad
}

object PagesRepository {
    private val log = Logger.withTag("PagesRepository")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fetchPermits = Semaphore(4)

    private val _settings = MutableStateFlow(PagesSettings())
    val settings: StateFlow<PagesSettings> = _settings.asStateFlow()

    private val _currentPage = MutableStateFlow(BuiltInPages.HOME)
    /** The page the Home tab shows. */
    val currentPage: StateFlow<String> = _currentPage.asStateFlow()

    private val _rows = MutableStateFlow<Map<String, PageRowLoad>>(emptyMap())
    /** Loaded rows by [HomeCatalogDefinition.cacheKey]. */
    val rows: StateFlow<Map<String, PageRowLoad>> = _rows.asStateFlow()

    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _settings.value = PagesStorage.loadPayload()
            ?.let { payload -> runCatching { json.decodeFromString(PagesSettings.serializer(), payload) }.getOrNull() }
            ?: PagesSettings()
    }

    fun onProfileChanged() {
        loaded = false
        _currentPage.value = BuiltInPages.HOME
        _rows.value = emptyMap()
        ensureLoaded()
    }

    fun clearLocalState() {
        loaded = false
        _settings.value = PagesSettings()
        _currentPage.value = BuiltInPages.HOME
        _rows.value = emptyMap()
    }

    private fun edit(transform: (PagesSettings) -> PagesSettings) {
        ensureLoaded()
        val next = transform(_settings.value)
        if (next == _settings.value) return
        _settings.value = next
        PagesStorage.savePayload(json.encodeToString(PagesSettings.serializer(), next))
    }

    private fun editLayout(pageId: String, transform: (PageLayout) -> PageLayout) = edit { s ->
        s.copy(layouts = s.layouts + (pageId to transform(s.layoutOf(pageId))))
    }

    // ── Menu ──────────────────────────────────────────────────────────────────────────────────────────────────

    fun openPage(pageId: String) {
        ensureLoaded()
        _currentPage.value = if (pageId in _settings.value.allPagesInOrder()) pageId else BuiltInPages.HOME
    }

    fun moveMenuPage(fromIndex: Int, toIndex: Int) = edit { s ->
        val order = s.allPagesInOrder().toMutableList()
        if (fromIndex !in order.indices || toIndex !in order.indices) return@edit s
        order.add(toIndex, order.removeAt(fromIndex))
        s.copy(menuOrder = order)
    }

    /** Split: Movies, TV Shows and Anime as pages of their own (on) or one Home with everything (off, as Nuvio). */
    fun setSplitPages(on: Boolean) {
        edit { s -> s.copy(splitPages = on) }
        if (!on && _currentPage.value in BuiltInPages.split) _currentPage.value = BuiltInPages.HOME
    }

    fun setMenuHidden(pageId: String, hidden: Boolean) {
        if (pageId == BuiltInPages.HOME) return
        edit { s -> s.copy(hiddenMenu = if (hidden) s.hiddenMenu + pageId else s.hiddenMenu - pageId) }
        if (hidden && _currentPage.value == pageId) _currentPage.value = BuiltInPages.HOME
    }

    // ── Custom pages ──────────────────────────────────────────────────────────────────────────────────────────

    fun addCustomPage(name: String): String {
        val id = "page-" + Random.nextLong().toULong().toString(36)
        edit { s -> s.copy(customPages = s.customPages + CustomPage(id = id, name = name.trim().ifBlank { "New page" })) }
        return id
    }

    fun renameCustomPage(pageId: String, name: String) = edit { s ->
        s.copy(customPages = s.customPages.map { if (it.id == pageId) it.copy(name = name) else it })
    }

    fun deleteCustomPage(pageId: String) {
        edit { s ->
            s.copy(
                customPages = s.customPages.filterNot { it.id == pageId },
                layouts = s.layouts - pageId,
                menuOrder = s.menuOrder - pageId,
                hiddenMenu = s.hiddenMenu - pageId,
            )
        }
        if (_currentPage.value == pageId) _currentPage.value = BuiltInPages.HOME
    }

    fun setCustomPageAddon(pageId: String, addonId: String, on: Boolean) = edit { s ->
        s.copy(
            customPages = s.customPages.map { page ->
                if (page.id != pageId) page
                else page.copy(addons = if (on) (page.addons + addonId).distinct() else page.addons - addonId)
            },
        )
    }

    fun setCustomPageType(pageId: String, type: String, on: Boolean) = edit { s ->
        s.copy(
            customPages = s.customPages.map { page ->
                if (page.id != pageId) page
                else page.copy(rowTypes = if (on) (page.rowTypes + type).distinct() else page.rowTypes - type)
            },
        )
    }

    // ── Addon assignment (built-in pages) ─────────────────────────────────────────────────────────────────────

    fun setAddonOnPage(addonId: String, pageId: String, on: Boolean) = edit { s ->
        s.copy(addonPages = setAddonPage(s.addonPages, addonId, pageId, on))
    }

    // ── Rows ──────────────────────────────────────────────────────────────────────────────────────────────────

    /** Moves a row within [orderedKeys] (the page's rows as shown) and saves the whole order. */
    fun moveRow(pageId: String, orderedKeys: List<String>, fromIndex: Int, toIndex: Int) {
        if (fromIndex !in orderedKeys.indices || toIndex !in orderedKeys.indices) return
        val next = orderedKeys.toMutableList()
        next.add(toIndex, next.removeAt(fromIndex))
        editLayout(pageId) { it.copy(rowOrder = next) }
    }

    fun sortRowsAz(pageId: String, orderedKeys: List<String>, titleOf: (String) -> String) =
        editLayout(pageId) { it.copy(rowOrder = sortRowsAz(orderedKeys, titleOf, it.lockedRows)) }

    fun setRowHidden(pageId: String, key: String, hidden: Boolean) =
        editLayout(pageId) { it.copy(hiddenRows = if (hidden) it.hiddenRows + key else it.hiddenRows - key) }

    fun setAllRowsHidden(pageId: String, keys: List<String>, hidden: Boolean) =
        editLayout(pageId) { it.copy(hiddenRows = if (hidden) it.hiddenRows + keys else it.hiddenRows - keys.toSet()) }

    fun setRowLocked(pageId: String, orderedKeys: List<String>, key: String, locked: Boolean) = editLayout(pageId) {
        // Locking pins the row where it is now, so the current order is saved with it.
        it.copy(lockedRows = if (locked) it.lockedRows + key else it.lockedRows - key, rowOrder = orderedKeys)
    }

    fun setRowTitle(pageId: String, key: String, title: String) = editLayout(pageId) {
        it.copy(rowTitles = if (title.isBlank()) it.rowTitles - key else it.rowTitles + (key to title))
    }

    fun setRowShape(pageId: String, key: String, shape: RowShape) = editLayout(pageId) {
        it.copy(rowShapes = if (shape == RowShape.Auto) it.rowShapes - key else it.rowShapes + (key to shape))
    }

    fun resetRow(pageId: String, key: String) = editLayout(pageId) {
        it.copy(
            hiddenRows = it.hiddenRows - key,
            lockedRows = it.lockedRows - key,
            rowTitles = it.rowTitles - key,
            rowShapes = it.rowShapes - key,
        )
    }

    fun setPageShape(pageId: String, shape: RowShape) = editLayout(pageId) { it.copy(cardShape = shape) }

    fun setPageView(pageId: String, view: PageView) = editLayout(pageId) { it.copy(view = view) }

    fun resetPage(pageId: String) = edit { s -> s.copy(layouts = s.layouts - pageId) }

    // ── What a page shows ─────────────────────────────────────────────────────────────────────────────────────

    /** The catalogs a page draws from, before the user's layout is applied. */
    fun definitionsFor(pageId: String, addons: List<ManagedAddon>, settings: PagesSettings): List<HomeCatalogDefinition> {
        val active = addons.enabledAddons().filter { it.manifest != null }
        val custom = settings.customPages.firstOrNull { it.id == pageId }
        if (custom != null) {
            val chosen = active.filter { it.manifest!!.id in custom.addons }
            return buildHomeCatalogDefinitions(chosen)
                .filter { it.serverConnectionId == null && (custom.rowTypes.isEmpty() || it.type in custom.rowTypes) }
        }
        val onPage = active.filter { showsOnPage(settings.addonPages, it.manifest!!.id, pageId) }
        val defs = buildHomeCatalogDefinitions(onPage).filter { it.serverConnectionId == null }
        return when (pageId) {
            BuiltInPages.MOVIE -> defs.filter { it.type == "movie" && !it.isAnime() }
            BuiltInPages.SERIES -> defs.filter { it.type == "series" && !it.isAnime() }
            // As in Mevio: the Animation-genre rows first (always offered, so they can be hidden in Settings › Pages),
            // then every anime addon's catalogs.
            BuiltInPages.ANIME -> animationGenreDefinitions(onPage, defs) + defs.filter { it.isAnime() }
            else -> defs
        }
    }

    /**
     * The Anime page's default rows: every movie/series catalog (Cinemeta's, mostly) that offers an optional
     * "Animation" genre, filtered to it, series first. Anime catalogs are left out; they're rows of their own.
     */
    private fun animationGenreDefinitions(
        addons: List<ManagedAddon>,
        defs: List<HomeCatalogDefinition>,
    ): List<HomeCatalogDefinition> {
        val byKey = defs.associateBy { it.key }
        val out = addons.flatMap { addon ->
            val manifest = addon.manifest ?: return@flatMap emptyList()
            manifest.catalogs.mapNotNull { catalog ->
                if (catalog.type != "movie" && catalog.type != "series") return@mapNotNull null
                val genreExtra = catalog.extra.firstOrNull { it.name == "genre" } ?: return@mapNotNull null
                if (genreExtra.isRequired || ANIMATION !in genreExtra.options) return@mapNotNull null
                val base = byKey["${manifest.id}:${catalog.type}:${catalog.id}"] ?: return@mapNotNull null
                if (base.isAnime()) return@mapNotNull null
                val name = catalog.name.ifBlank { catalog.id }
                val title = "$name Animated ${if (catalog.type == "movie") "Movies" else "Series"}"
                base.copy(
                    key = base.key + ANIMATION_ROW_SUFFIX,
                    defaultTitle = title,
                    catalogName = title,
                    genre = ANIMATION,
                )
            }
        }
        return out.sortedBy { if (it.type == "series") 0 else 1 }
    }

    /** A page's rows in the user's order, hidden ones included (flagged). */
    fun rowsFor(pageId: String, addons: List<ManagedAddon>, settings: PagesSettings): List<PageRow> {
        val layout = settings.layoutOf(pageId)
        val defs = definitionsFor(pageId, addons, settings).associateBy { it.key }
        // A custom page with one addon reads better with plain catalog names; mixed pages keep the type suffix.
        return orderRows(defs.keys.toList(), layout).mapNotNull { key ->
            val def = defs[key] ?: return@mapNotNull null
            PageRow(
                key = key,
                definition = def,
                title = layout.rowTitles[key]?.takeIf { it.isNotBlank() } ?: def.defaultTitle,
                defaultTitle = def.defaultTitle,
                shape = layout.rowShapes[key] ?: layout.cardShape,
                hidden = key in layout.hiddenRows,
                locked = key in layout.lockedRows,
            )
        }
    }

    // ── Loading ───────────────────────────────────────────────────────────────────────────────────────────────

    fun load(definitions: List<HomeCatalogDefinition>, force: Boolean = false) {
        val current = _rows.value
        val wanted = definitions.filter { force || current[it.cacheKey] == null || current[it.cacheKey] is PageRowLoad.Failed }
        if (wanted.isEmpty()) return
        _rows.update { map -> map + wanted.associate { it.cacheKey to PageRowLoad.Loading } }
        wanted.forEach { def ->
            scope.launch {
                val result = fetchPermits.withPermit {
                    runCatching { def.loadSection(force) }
                }
                _rows.update { map ->
                    map + (def.cacheKey to result.fold(
                        onSuccess = { PageRowLoad.Loaded(it) },
                        onFailure = { e ->
                            log.w(e) { "Row ${def.key} failed" }
                            PageRowLoad.Failed(e.message ?: "Couldn't load")
                        },
                    ))
                }
            }
        }
    }

    private suspend fun HomeCatalogDefinition.loadSection(force: Boolean): HomeCatalogSection {
        CustomPosterUrlRepository.ensureLoaded()
        val pattern = CustomPosterUrlRepository.patternForScreen(CustomPosterScreen.HOME)
        val page = fetchCatalogPage(
            manifestUrl = manifestUrl,
            type = type,
            catalogId = catalogId,
            genre = genre,
            maxItems = PAGE_ROW_ITEM_LIMIT,
            forceRefresh = force,
        )
        val items = if (pattern.isNotBlank()) page.items.withCustomPosterUrls(pattern) else page.items
        return HomeCatalogSection(
            key = key,
            title = defaultTitle,
            subtitle = addonName,
            addonName = addonName,
            target = CatalogTarget.Addon(
                manifestUrl = manifestUrl,
                contentType = type,
                catalogId = catalogId,
                genre = genre,
                supportsPagination = supportsPagination,
            ),
            items = items,
            availableItemCount = page.rawItemCount,
            hasMore = supportsPagination && page.nextSkip != null,
        )
    }
}

private const val PAGE_ROW_ITEM_LIMIT = 40
private const val ANIMATION = "Animation"

/** The suffix on the keys of the Anime page's Animation-genre rows (made from other addons' catalogs). */
internal const val ANIMATION_ROW_SUFFIX = ":genre=$ANIMATION"

private val animeWords = Regex("""anime|kitsu|anilist|myanimelist|\bmal\b|crunchyroll""", RegexOption.IGNORE_CASE)

internal fun HomeCatalogDefinition.isAnime(): Boolean =
    type == "anime" || animeWords.containsMatchIn("$key $catalogName $addonName")

/** The poster/card choice for a row as HomePosterCard's override: null follows the global setting. */
fun RowShape.landscapeOverride(): Boolean? = when (this) {
    RowShape.Auto -> null
    RowShape.Poster -> false
    RowShape.Card -> true
}
