package com.nuvio.app.features.home

import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.catalog.CatalogPage
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.catalog.mergeCatalogItems
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.reapplyCustomPosterUrls
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.collection.Collection
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.collection.CollectionSource
import com.nuvio.app.features.collection.TmdbCollectionSourceResolver
import com.nuvio.app.features.collection.catalogRouteKey
import com.nuvio.app.features.collection.findCollectionCatalog
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.streams.MAX_FILTERED_EMPTY_PAGE_ADVANCES
import com.nuvio.app.features.streams.MinimumMovieQualitySourceFilter
import com.nuvio.app.features.streams.isMovieForMinimumQualityFilter
import com.nuvio.app.features.streams.withMinimumMovieQualityMovieFilter
import com.nuvio.app.features.trakt.TraktPublicListSourceResolver
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.isDesktop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.absoluteValue
import kotlin.random.Random

object HomeRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var activeRequestKey: String? = null
    private var loadedRequestKey: String? = null
    private var currentRequestKey: String? = null
    private var currentDefinitions: List<HomeCatalogDefinition> = emptyList()
    private var cachedSections: Map<String, HomeCatalogSection> = emptyMap()
    private var cachedCollectionHeroItems: List<MetaPreview> = emptyList()
    private var collectionHeroJob: Job? = null
    private var collectionHeroRequestKey: String? = null
    private var lastPublishedCatalogHeroEmpty: Boolean = true
    private var lastErrorMessage: String? = null

    fun refresh(
        addons: List<ManagedAddon>,
        force: Boolean = false,
        definitions: List<HomeCatalogDefinition>? = null,
    ) {
        val activeAddons = addons.enabledAddons()
        val requests = definitions ?: buildHomeCatalogDefinitions(activeAddons)
        currentDefinitions = requests
        val requestCacheKeys = requests.mapTo(mutableSetOf(), HomeCatalogDefinition::cacheKey)
        cachedSections = cachedSections.filterKeys(requestCacheKeys::contains)
        // Sorted: the server's addon list can come back in another order, which does not change
        // what the home has to load (rows are ordered by the home settings when published).
        val requestKey = requests.map(HomeCatalogDefinition::cacheKey).sorted().joinToString(separator = "|")
        currentRequestKey = requestKey

        if (!force && activeRequestKey == requestKey && _uiState.value.isLoading) return
        if (!force && loadedRequestKey == requestKey && !_uiState.value.isLoading) {
            // Same catalogs as the rows already loaded, for example after an addon was renamed:
            // show the new names without fetching every catalog again.
            publishCurrentState(isLoading = false, requestKey = requestKey)
            return
        }
        loadedRequestKey = null
        activeRequestKey = requestKey

        if (requests.isEmpty()) {
            activeJob?.cancel()
            activeJob = null
            activeRequestKey = null
            cachedSections = emptyMap()
            lastErrorMessage = null
            publishCurrentState(
                isLoading = false,
                requestKey = requestKey,
            )
            ensureCollectionHeroFallback(
                addons = activeAddons,
                forceRefresh = force,
                refreshSources = true,
                requestKey = requestKey,
            )
            return
        }

        activeJob?.cancel()
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        activeJob = scope.launch {
            val settingsSnapshot = HomeCatalogSettingsRepository.snapshot()
            val prioritizedRequests = prioritizeDefinitions(
                definitions = requests,
                snapshot = settingsSnapshot,
            )
            val loadedSections = linkedMapOf<String, HomeCatalogSection>().apply {
                putAll(cachedSections)
            }
            val heroSourceKeys = prioritizedRequests
                .filter { definition ->
                    settingsSnapshot.heroEnabled &&
                        settingsSnapshot.preferences[definition.key]?.heroSourceEnabled != false
                }
                .mapTo(mutableSetOf(), HomeCatalogDefinition::cacheKey)
            val attemptedKeys = mutableSetOf<String>()
            val desktopCompletions = mutableMapOf<String, DesktopRowCompletion>()
            var heroSourcesPublished = false
            var firstErrorMessage: String? = null

            // Up to HOME_CATALOG_FETCH_BATCH_SIZE catalogs load at a time, in priority order, and a
            // slot goes to the next catalog as soon as its own one answers. With fixed batches one
            // slow addon held back every row after it until it answered. The first rows are still
            // published together, once all of them have answered, so the top of the home does not
            // shift while it fills in.
            val firstRowKeys = prioritizedRequests
                .take(HOME_CATALOG_FETCH_BATCH_SIZE)
                .mapTo(mutableSetOf(), HomeCatalogDefinition::cacheKey)
            val finished = Channel<Pair<HomeCatalogDefinition, Result<LoadedHomeRow>>>(Channel.UNLIMITED)
            val slots = Semaphore(HOME_CATALOG_FETCH_BATCH_SIZE)
            val fetches = prioritizedRequests.map { request ->
                launch {
                    slots.withPermit {
                        finished.send(request to runCatching { request.toRow(forceRefresh = force) })
                    }
                }
            }
            var firstRowsPublished = false
            var finishedSincePublish = 0

            repeat(prioritizedRequests.size) {
                val (request, result) = finished.receive()
                if (activeRequestKey != requestKey) {
                    fetches.forEach(Job::cancel)
                    return@launch
                }

                result.getOrNull()?.let { row ->
                    val cacheKey = request.cacheKey
                    val earlier = loadedSections[cacheKey]
                    if (!force && earlier != null && earlier.continuesWith(row.section)) {
                        // Keep the grown row, but a filtered row may still have batches to verify.
                        val completion = row.completion
                        if (
                            completion is DesktopRowCompletion.Filter &&
                            earlier.items.size < DESKTOP_HOME_ROW_ITEM_LIMIT
                        ) {
                            desktopCompletions[cacheKey] = completion
                        } else {
                            desktopCompletions.remove(cacheKey)
                        }
                    } else {
                        loadedSections[cacheKey] = row.section
                        val completion = row.completion
                        if (completion != null) {
                            desktopCompletions[cacheKey] = completion
                        } else {
                            desktopCompletions.remove(cacheKey)
                        }
                    }
                }
                if (firstErrorMessage == null) {
                    firstErrorMessage = result.exceptionOrNull()?.message
                }
                attemptedKeys += request.cacheKey
                finishedSincePublish++
                val heroSourcesResolved = attemptedKeys.containsAll(heroSourceKeys)
                val firstRowsReady = attemptedKeys.containsAll(firstRowKeys)
                cachedSections = loadedSections.toMap()
                lastErrorMessage = firstErrorMessage
                if (
                    (firstRowsReady && !firstRowsPublished) ||
                    (
                        firstRowsPublished &&
                            finishedSincePublish >= HOME_CATALOG_FETCH_BATCH_SIZE * HOME_CATALOG_PUBLISH_INTERVAL
                        ) ||
                    (firstRowsReady && heroSourcesResolved && !heroSourcesPublished)
                ) {
                    publishCurrentState(
                        isLoading = true,
                        requestKey = requestKey,
                        heroSourcesResolved = heroSourcesResolved,
                    )
                    heroSourcesPublished = heroSourcesResolved
                    firstRowsPublished = true
                    finishedSincePublish = 0
                }
            }

            if (activeRequestKey != requestKey) return@launch

            cachedSections = loadedSections.toMap()
            lastErrorMessage = firstErrorMessage
            activeRequestKey = null
            loadedRequestKey = requestKey
            publishCurrentState(
                isLoading = false,
                requestKey = requestKey,
            )
            ensureCollectionHeroFallback(
                addons = activeAddons,
                forceRefresh = force,
                refreshSources = true,
                requestKey = requestKey,
            )
            if (desktopCompletions.isNotEmpty()) {
                completeDesktopRows(
                    definitions = prioritizedRequests,
                    completions = desktopCompletions,
                    requestKey = requestKey,
                    forceRefresh = force,
                )
            }
        }
    }

    fun applyCurrentSettings() {
        publishCurrentState(
            isLoading = _uiState.value.isLoading,
            requestKey = currentRequestKey,
        )
        ensureCollectionHeroFallback(
            addons = AddonRepository.uiState.value.addons.enabledAddons(),
            forceRefresh = false,
            refreshSources = false,
            requestKey = currentRequestKey,
        )
    }

    /** Reloads rows and collection heroes after the movie source filter was turned on or off. */
    fun reloadForMinimumQualityChange() {
        cachedSections = emptyMap()
        loadedRequestKey = null
        lastErrorMessage = null
        cachedCollectionHeroItems = emptyList()
        collectionHeroJob?.cancel()
        collectionHeroJob = null
        collectionHeroRequestKey = null
        lastPublishedCatalogHeroEmpty = true
        refresh(
            addons = AddonRepository.uiState.value.addons.enabledAddons(),
            force = true,
        )
    }

    fun clear() {
        activeJob?.cancel()
        activeJob = null
        activeRequestKey = null
        loadedRequestKey = null
        currentRequestKey = null
        currentDefinitions = emptyList()
        cachedSections = emptyMap()
        cachedCollectionHeroItems = emptyList()
        collectionHeroJob?.cancel()
        collectionHeroJob = null
        collectionHeroRequestKey = null
        lastPublishedCatalogHeroEmpty = true
        lastErrorMessage = null
        _uiState.value = HomeUiState()
    }

    private fun publishCurrentState(
        isLoading: Boolean,
        requestKey: String?,
        heroSourcesResolved: Boolean = !isLoading,
        keepHeroItems: Boolean = false,
    ) {
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        val preferences = snapshot.preferences
        val todayIsoDate = if (snapshot.hideUnreleasedContent) CurrentDateProvider.todayIsoDate() else null
        CustomPosterUrlRepository.ensureLoaded()
        val posterPattern = CustomPosterUrlRepository.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.HOME)
        fun HomeCatalogSection.withReleaseFilter(): HomeCatalogSection =
            if (todayIsoDate == null) this else filterReleasedItems(todayIsoDate)
        fun HomeCatalogSection.withPosterOverlay(): HomeCatalogSection =
            copy(items = items.reapplyCustomPosterUrls(posterPattern))

        val sections = currentDefinitions
            .sortedBy { definition -> preferences[definition.key]?.order ?: Int.MAX_VALUE }
            .mapNotNull { definition ->
                val preference = preferences[definition.key]
                if (preference?.enabled == false) return@mapNotNull null

                val section = cachedSections[definition.cacheKey]
                    ?.withPosterOverlay()
                    ?.withReleaseFilter()
                    ?: return@mapNotNull null
                if (section.items.isEmpty()) return@mapNotNull null
                val customTitle = preference?.customTitle.orEmpty()
                section.copy(
                    title = customTitle.ifBlank { definition.titleFor(snapshot.showCatalogType) },
                    // The addon name is not part of the cache key, so a rename shows up here.
                    subtitle = definition.addonName,
                    addonName = definition.addonName,
                )
            }

        if (snapshot.heroEnabled && !heroSourcesResolved) {
            _uiState.value = HomeUiState(
                isLoading = isLoading,
                heroItems = _uiState.value.heroItems,
                sections = sections,
                errorMessage = if (sections.isEmpty()) lastErrorMessage else null,
            )
            return
        }

        val catalogHeroItems = if (snapshot.heroEnabled) {
            val heroRandom = Random((requestKey?.hashCode() ?: 0).absoluteValue + 1)
            currentDefinitions
                .filter { definition -> preferences[definition.key]?.heroSourceEnabled != false }
                .mapNotNull { definition -> cachedSections[definition.cacheKey] }
                .map { section -> section.withPosterOverlay().withReleaseFilter() }
                .flatMap { section -> section.items }
                .distinctBy { item -> "${item.type}:${item.id}" }
                .shuffled(heroRandom)
                .take(HOME_HERO_ITEM_LIMIT)
        } else {
            emptyList()
        }
        lastPublishedCatalogHeroEmpty = snapshot.heroEnabled && catalogHeroItems.isEmpty()
        val currentHeroItems = _uiState.value.heroItems
        val heroItems = when {
            !snapshot.heroEnabled -> emptyList()
            keepHeroItems && currentHeroItems.isNotEmpty() -> currentHeroItems
            else -> catalogHeroItems.ifEmpty { cachedCollectionHeroItems }
        }

        val nextState = HomeUiState(
            isLoading = isLoading,
            heroItems = heroItems,
            sections = sections,
            errorMessage = if (sections.isEmpty()) lastErrorMessage else null,
        )
        if (_uiState.value != nextState) _uiState.value = nextState
    }

    private suspend fun HomeCatalogDefinition.toRow(forceRefresh: Boolean): LoadedHomeRow {
        serverConnectionId?.let { connectionId -> return LoadedHomeRow(toServerSection(connectionId)) }
        CustomPosterUrlRepository.ensureLoaded()
        val pattern = CustomPosterUrlRepository.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.HOME)
        val filterMovies = HomeCatalogSettingsRepository.snapshot().onlyMoviesWithMinimumQualitySources
        val maxItems = if (isDesktop) DESKTOP_HOME_ROW_ITEM_LIMIT else HOME_CATALOG_PREVIEW_FETCH_LIMIT
        val firstPage = fetchCatalogPage(
            manifestUrl = manifestUrl,
            type = type,
            catalogId = catalogId,
            maxItems = maxItems,
            forceRefresh = forceRefresh,
        )
        if (filterMovies && isDesktop && firstPage.items.any(MetaPreview::isMovieForMinimumQualityFilter)) {
            return toIncrementallyFilteredRow(
                firstPage = firstPage,
                pattern = pattern,
            )
        }
        var page = firstPage.withMinimumMovieQualityMovieFilter(filterMovies)
        if (filterMovies && page.items.isEmpty() && supportsPagination) {
            var extraPages = 0
            var nextSkip = page.nextSkip
            while (
                page.items.isEmpty() &&
                nextSkip != null &&
                extraPages < MAX_FILTERED_EMPTY_PAGE_ADVANCES
            ) {
                val skip = nextSkip ?: break
                val next = fetchCatalogPage(
                    manifestUrl = manifestUrl,
                    type = type,
                    catalogId = catalogId,
                    skip = skip,
                    maxItems = maxItems,
                    forceRefresh = forceRefresh,
                ).withMinimumMovieQualityMovieFilter(enabled = true)
                page = CatalogPage(
                    items = mergeCatalogItems(page.items, next.items),
                    rawItemCount = page.rawItemCount + next.rawItemCount,
                    nextSkip = next.nextSkip?.takeIf { it > skip },
                )
                nextSkip = page.nextSkip
                extraPages++
            }
        }
        val rawItems = page.items
        val items = if (pattern.isNotBlank()) rawItems.withCustomPosterUrls(pattern) else rawItems
        if (items.isEmpty()) {
            return LoadedHomeRow(HomeCatalogSection(
                key = key,
                title = defaultTitle,
                subtitle = addonName,
                addonName = addonName,
                target = CatalogTarget.Addon(
                    manifestUrl = manifestUrl,
                    contentType = type,
                    catalogId = catalogId,
                    supportsPagination = supportsPagination,
                ),
                items = emptyList(),
                availableItemCount = 0,
                hasMore = false,
            ))
        }

        val section = HomeCatalogSection(
            key = key,
            title = defaultTitle,
            subtitle = addonName,
            addonName = addonName,
            target = CatalogTarget.Addon(
                manifestUrl = manifestUrl,
                contentType = type,
                catalogId = catalogId,
                supportsPagination = supportsPagination,
            ),
            items = items,
            availableItemCount = if (filterMovies) rawItems.size else page.rawItemCount,
            hasMore = supportsPagination && page.nextSkip != null,
        )
        val continuation = if (isDesktop) {
            desktopRowContinuation(supportsPagination, page, items.size)
        } else {
            null
        }
        return LoadedHomeRow(
            section = section,
            completion = continuation?.let(DesktopRowCompletion::Pages),
        )
    }

    /**
     * Desktop rows with the movie filter enabled only wait for a small first batch of verified
     * movies before they are shown. The rest of the page and its later catalog pages are verified
     * in the background by [completeDesktopRows], which keeps scanning even when this first batch
     * found nothing.
     */
    private suspend fun HomeCatalogDefinition.toIncrementallyFilteredRow(
        firstPage: CatalogPage,
        pattern: String,
    ): LoadedHomeRow {
        val candidates = firstPage.items
        val batch = MinimumMovieQualitySourceFilter.filterBatch(
            items = candidates,
            batchSize = FILTERED_HOME_FIRST_BATCH_SIZE,
            minimumItems = FILTERED_HOME_FIRST_MIN_ITEMS,
            maxBatches = FILTERED_HOME_FIRST_MAX_BATCHES,
        )
        val verified = batch.items
        val remaining = candidates.drop(batch.nextIndex)
        val hasMore = remaining.isNotEmpty() || (supportsPagination && firstPage.nextSkip != null)
        val items = if (pattern.isNotBlank()) verified.withCustomPosterUrls(pattern) else verified
        val section = HomeCatalogSection(
            key = key,
            title = defaultTitle,
            subtitle = addonName,
            addonName = addonName,
            target = CatalogTarget.Addon(
                manifestUrl = manifestUrl,
                contentType = type,
                catalogId = catalogId,
                supportsPagination = supportsPagination,
            ),
            items = items,
            availableItemCount = items.size,
            hasMore = hasMore,
        )
        val completion = if (hasMore) {
            DesktopRowCompletion.Filter(
                FilteredRowContinuation(
                    pendingItems = remaining,
                    nextSkip = firstPage.nextSkip,
                    pagesFetched = 1,
                ),
            )
        } else {
            null
        }
        return LoadedHomeRow(section = section, completion = completion)
    }

    /** Fetches the pages of a desktop row after the ones already loaded, up to the row limit. */
    private suspend fun HomeCatalogDefinition.fetchDesktopRowRest(
        continuation: DesktopRowContinuation,
        loadedItemCount: Int,
        forceRefresh: Boolean,
    ): CatalogPage {
        var items = emptyList<MetaPreview>()
        var rawItemCount = 0
        var nextSkip: Int? = continuation.nextSkip
        var pagesFetched = continuation.pagesFetched
        val filterMovies = HomeCatalogSettingsRepository.snapshot().onlyMoviesWithMinimumQualitySources
        while (
            nextSkip != null &&
            loadedItemCount + items.size < DESKTOP_HOME_ROW_ITEM_LIMIT &&
            pagesFetched < DESKTOP_HOME_ROW_MAX_PAGES
        ) {
            val page = fetchCatalogPage(
                manifestUrl = manifestUrl,
                type = type,
                catalogId = catalogId,
                skip = nextSkip,
                maxItems = DESKTOP_HOME_ROW_ITEM_LIMIT - loadedItemCount - items.size,
                forceRefresh = forceRefresh,
            ).withMinimumMovieQualityMovieFilter(filterMovies)
            items = mergeCatalogItems(items, page.items)
            rawItemCount += page.rawItemCount
            nextSkip = page.nextSkip
            pagesFetched++
        }
        return CatalogPage(
            items = items,
            rawItemCount = rawItemCount,
            nextSkip = nextSkip,
        )
    }

    /** Verifies one small batch of the raw items still pending on a filtered desktop row. */
    private suspend fun HomeCatalogDefinition.fetchFilteredRowBatch(
        continuation: FilteredRowContinuation,
        loadedItemCount: Int,
        forceRefresh: Boolean,
    ): FilteredRowBatchResult {
        var pendingItems = continuation.pendingItems
        var nextSkip = continuation.nextSkip
        var pagesFetched = continuation.pagesFetched
        while (
            pendingItems.isEmpty() &&
            supportsPagination &&
            nextSkip != null &&
            pagesFetched < DESKTOP_HOME_ROW_MAX_PAGES &&
            loadedItemCount < DESKTOP_HOME_ROW_ITEM_LIMIT
        ) {
            val page = fetchCatalogPage(
                manifestUrl = manifestUrl,
                type = type,
                catalogId = catalogId,
                skip = nextSkip,
                maxItems = DESKTOP_HOME_ROW_ITEM_LIMIT - loadedItemCount,
                forceRefresh = forceRefresh,
            )
            pendingItems = page.items
            nextSkip = page.nextSkip
            pagesFetched++
        }
        if (pendingItems.isEmpty()) return FilteredRowBatchResult(emptyList(), null)
        val batch = MinimumMovieQualitySourceFilter.filterBatch(
            items = pendingItems,
            startIndex = 0,
            batchSize = FILTERED_HOME_COMPLETION_BATCH_SIZE,
            minimumItems = 0,
            maxBatches = 1,
        )
        val remaining = pendingItems.drop(batch.nextIndex)
        val done = loadedItemCount + batch.items.size >= DESKTOP_HOME_ROW_ITEM_LIMIT ||
            (
                remaining.isEmpty() &&
                    (
                        !supportsPagination ||
                            nextSkip == null ||
                            pagesFetched >= DESKTOP_HOME_ROW_MAX_PAGES
                        )
                )
        val next = if (done) {
            null
        } else {
            continuation.copy(
                pendingItems = remaining,
                nextSkip = nextSkip,
                pagesFetched = pagesFetched,
            )
        }
        return FilteredRowBatchResult(items = batch.items, next = next)
    }

    /**
     * Completes desktop rows that were shown with only their first batch, a batch at a time,
     * publishing after each batch. Stops when a newer home load has started.
     */
    private suspend fun completeDesktopRows(
        definitions: List<HomeCatalogDefinition>,
        completions: Map<String, DesktopRowCompletion>,
        requestKey: String,
        forceRefresh: Boolean,
    ) = coroutineScope {
        val pending = definitions.mapNotNullTo(mutableListOf()) { definition ->
            completions[definition.cacheKey]?.let { completion -> definition to completion }
        }
        while (pending.isNotEmpty()) {
            if (currentRequestKey != requestKey) return@coroutineScope
            val batch = pending.take(HOME_CATALOG_FETCH_BATCH_SIZE)
            pending.subList(0, batch.size).clear()
            val results = batch.map { (definition, completion) ->
                async {
                    val loadedItemCount = cachedSections[definition.cacheKey]?.items?.size
                        ?: return@async null
                    runCatching {
                        when (completion) {
                            is DesktopRowCompletion.Pages -> DesktopRowBatchResult(
                                definition = definition,
                                completion = completion,
                                page = definition.fetchDesktopRowRest(
                                    continuation = completion.continuation,
                                    loadedItemCount = loadedItemCount,
                                    forceRefresh = forceRefresh,
                                ),
                            )
                            is DesktopRowCompletion.Filter -> DesktopRowBatchResult(
                                definition = definition,
                                completion = completion,
                                filtered = definition.fetchFilteredRowBatch(
                                    continuation = completion.continuation,
                                    loadedItemCount = loadedItemCount,
                                    forceRefresh = forceRefresh,
                                ),
                            )
                        }
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull()
            if (currentRequestKey != requestKey) return@coroutineScope

            val pattern = CustomPosterUrlRepository.patternForScreen(
                com.nuvio.app.core.poster.CustomPosterScreen.HOME,
            )
            val updated = cachedSections.toMutableMap()
            var changed = false
            results.forEach { result ->
                val cacheKey = result.definition.cacheKey
                val section = updated[cacheKey] ?: return@forEach
                when (val completion = result.completion) {
                    is DesktopRowCompletion.Pages -> {
                        val page = result.page ?: return@forEach
                        val laterItems = if (pattern.isNotBlank()) {
                            page.items.withCustomPosterUrls(pattern)
                        } else {
                            page.items
                        }
                        val extended = section.extendedWith(
                            laterPages = page.copy(items = laterItems),
                            continuation = completion.continuation,
                        )
                        if (extended != section) {
                            updated[cacheKey] = extended
                            changed = true
                        }
                    }
                    is DesktopRowCompletion.Filter -> {
                        val filtered = result.filtered ?: return@forEach
                        val newItems = if (pattern.isNotBlank()) {
                            filtered.items.withCustomPosterUrls(pattern)
                        } else {
                            filtered.items
                        }
                        val mergedItems = mergeCatalogItems(section.items, newItems)
                            .take(DESKTOP_HOME_ROW_ITEM_LIMIT)
                        val next = filtered.next
                        val updatedSection = section.copy(
                            items = mergedItems,
                            availableItemCount = mergedItems.size,
                            hasMore = next != null,
                        )
                        if (updatedSection != section) {
                            updated[cacheKey] = updatedSection
                            changed = true
                        }
                        if (next != null) {
                            pending += result.definition to DesktopRowCompletion.Filter(next)
                        }
                    }
                }
            }
            if (changed) {
                cachedSections = updated
                // The hero was picked when the home appeared; growing rows must not reshuffle it.
                publishCurrentState(isLoading = false, requestKey = requestKey, keepHeroItems = true)
            }
        }
    }

    private data class FilteredRowContinuation(
        val pendingItems: List<MetaPreview>,
        val nextSkip: Int?,
        val pagesFetched: Int,
    )

    private data class FilteredRowBatchResult(
        val items: List<MetaPreview>,
        val next: FilteredRowContinuation?,
    )

    private class DesktopRowBatchResult(
        val definition: HomeCatalogDefinition,
        val completion: DesktopRowCompletion,
        val page: CatalogPage? = null,
        val filtered: FilteredRowBatchResult? = null,
    )

    private sealed interface DesktopRowCompletion {
        data class Pages(val continuation: DesktopRowContinuation) : DesktopRowCompletion
        data class Filter(val continuation: FilteredRowContinuation) : DesktopRowCompletion
    }

    private class LoadedHomeRow(
        val section: HomeCatalogSection,
        /** Set for desktop rows that still have pages or filtered items to load. */
        val completion: DesktopRowCompletion? = null,
    )

    private suspend fun HomeCatalogDefinition.toServerSection(connectionId: String): HomeCatalogSection {
        val target = CatalogTarget.Server(connectionId, catalogId, type)
        val filterMovies = HomeCatalogSettingsRepository.snapshot().onlyMoviesWithMinimumQualitySources
        var page = ServerCatalog.page(target, skip = 0, limit = HOME_CATALOG_PREVIEW_FETCH_LIMIT)
            .withMinimumMovieQualityMovieFilter(filterMovies)
        if (filterMovies && page.items.isEmpty()) {
            var extraPages = 0
            var nextSkip = page.nextSkip
            while (
                page.items.isEmpty() &&
                nextSkip != null &&
                extraPages < MAX_FILTERED_EMPTY_PAGE_ADVANCES
            ) {
                val skip = nextSkip ?: break
                val next = ServerCatalog.page(target, skip = skip, limit = HOME_CATALOG_PREVIEW_FETCH_LIMIT)
                    .withMinimumMovieQualityMovieFilter(enabled = true)
                page = CatalogPage(
                    items = mergeCatalogItems(page.items, next.items),
                    rawItemCount = page.rawItemCount + next.rawItemCount,
                    nextSkip = next.nextSkip?.takeIf { it > skip },
                )
                nextSkip = page.nextSkip
                extraPages++
            }
        }
        return HomeCatalogSection(
            key = key,
            title = defaultTitle,
            subtitle = addonName,
            addonName = addonName,
            target = target,
            items = page.items,
            availableItemCount = if (filterMovies) page.items.size else page.rawItemCount,
            hasMore = page.nextSkip != null,
        )
    }

    private fun ensureCollectionHeroFallback(
        addons: List<ManagedAddon>,
        forceRefresh: Boolean,
        refreshSources: Boolean,
        requestKey: String?,
    ) {
        if (!lastPublishedCatalogHeroEmpty) return
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        if (!snapshot.heroEnabled) return
        val collections = enabledCollectionsForHero(snapshot)
        if (collections.isEmpty()) {
            cachedCollectionHeroItems = emptyList()
            collectionHeroRequestKey = null
            return
        }

        val nextRequestKey = collectionHeroRequestKey(
            collections = collections,
            addons = addons,
            snapshot = snapshot,
            requestKey = requestKey,
        )
        if (!refreshSources && collectionHeroRequestKey == nextRequestKey) return

        collectionHeroJob?.cancel()
        collectionHeroRequestKey = nextRequestKey
        cachedCollectionHeroItems = emptyList()
        publishCurrentState(
            isLoading = _uiState.value.isLoading,
            requestKey = requestKey,
        )

        collectionHeroJob = scope.launch {
            val sources = collectionHeroSources(collections)
            val sourceResults = sources.map { source ->
                async {
                    runCatching {
                        source.resolveCollectionHeroItems(
                            addons = addons,
                            forceRefresh = forceRefresh,
                        )
                    }.getOrDefault(emptyList())
                }
            }.awaitAll()
            val random = Random((nextRequestKey.hashCode()).absoluteValue + 7)
            cachedCollectionHeroItems = roundRobinCollectionHeroItems(sourceResults)
                .distinctBy { item -> item.stableKey() }
                .shuffled(random)
                .take(HOME_HERO_ITEM_LIMIT)
            publishCurrentState(
                isLoading = _uiState.value.isLoading,
                requestKey = requestKey,
            )
        }
    }

    private fun enabledCollectionsForHero(snapshot: HomeCatalogSettingsSnapshot): List<Collection> {
        val preferences = snapshot.preferences
        return CollectionRepository.collections.value
            .filter { collection ->
                collection.folders.isNotEmpty() &&
                    preferences["collection_${collection.id}"]?.enabled != false
            }
            .sortedBy { collection ->
                preferences["collection_${collection.id}"]?.order ?: Int.MAX_VALUE
            }
    }

    private fun collectionHeroSources(collections: List<Collection>): List<CollectionSource> =
        collections
            .flatMap { collection -> collection.folders }
            .flatMap { folder -> folder.resolvedSources }
            .take(HOME_COLLECTION_HERO_SOURCE_LIMIT)

    private suspend fun CollectionSource.resolveCollectionHeroItems(
        addons: List<ManagedAddon>,
        forceRefresh: Boolean,
    ): List<MetaPreview> {
        val page = when {
            isTmdb -> TmdbCollectionSourceResolver.resolve(source = this, page = 1)
            isTrakt -> TraktPublicListSourceResolver.resolve(source = this, page = 1)
            else -> {
                val catalogSource = addonCatalogSource() ?: return emptyList()
                val resolvedCatalog = addons.findCollectionCatalog(catalogSource) ?: return emptyList()
                fetchCatalogPage(
                    manifestUrl = resolvedCatalog.addon.manifestUrl,
                    type = catalogSource.type,
                    catalogId = catalogSource.catalogId,
                    genre = catalogSource.genre,
                    maxItems = HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT,
                    forceRefresh = forceRefresh,
                )
            }
        }
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        val releasedItems = if (snapshot.hideUnreleasedContent) {
            page.items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
        } else {
            page.items
        }
        return if (snapshot.onlyMoviesWithMinimumQualitySources) {
            MinimumMovieQualitySourceFilter.filter(releasedItems, enabled = true)
        } else {
            releasedItems
        }
    }

    private fun roundRobinCollectionHeroItems(sourceResults: List<List<MetaPreview>>): List<MetaPreview> {
        val iterators = sourceResults.filter { it.isNotEmpty() }.map { it.iterator() }
        if (iterators.isEmpty()) return emptyList()
        val merged = mutableListOf<MetaPreview>()
        var hasMore = true
        while (hasMore && merged.size < HOME_COLLECTION_HERO_SOURCE_LIMIT * HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT) {
            hasMore = false
            iterators.forEach { iterator ->
                if (iterator.hasNext()) {
                    merged.add(iterator.next())
                    hasMore = true
                }
            }
        }
        return merged
    }

    private fun collectionHeroRequestKey(
        collections: List<Collection>,
        addons: List<ManagedAddon>,
        snapshot: HomeCatalogSettingsSnapshot,
        requestKey: String?,
    ): String = buildString {
        append(requestKey.orEmpty())
        append("|hideUnreleased=")
        append(snapshot.hideUnreleasedContent)
        append("|onlyMoviesWithMinQuality=")
        append(snapshot.onlyMoviesWithMinimumQualitySources)
        append("|collections=")
        collections.forEach { collection ->
            val preference = snapshot.preferences["collection_${collection.id}"]
            append(collection.id)
            append(":")
            append(preference?.order ?: Int.MAX_VALUE)
            append(":")
            collection.folders.forEach { folder ->
                append(folder.id)
                append("[")
                folder.resolvedSources.forEach { source ->
                    append(collectionSourceKey(source))
                    append(",")
                }
                append("]")
            }
            append(";")
        }
        append("|addons=")
        addons.forEach { addon ->
            append(addon.manifest?.id.orEmpty())
            append(":")
            append(addon.manifestUrl)
            append(":")
            append(addon.manifest?.catalogs?.size ?: 0)
            append(";")
        }
    }

    private fun collectionSourceKey(source: CollectionSource): String =
        source.catalogRouteKey()
}

private const val HOME_HERO_ITEM_LIMIT = 8
private const val HOME_COLLECTION_HERO_SOURCE_LIMIT = 6
private const val HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT = 8
private const val HOME_CATALOG_FETCH_BATCH_SIZE = 4
private const val HOME_CATALOG_PREVIEW_FETCH_LIMIT = 18
private const val HOME_CATALOG_PUBLISH_INTERVAL = 2
/** Items verified before a filtered desktop row is first shown; at most two batches are waited on. */
private const val FILTERED_HOME_FIRST_BATCH_SIZE = 6
private const val FILTERED_HOME_FIRST_MIN_ITEMS = 3
private const val FILTERED_HOME_FIRST_MAX_BATCHES = 2
/** Items verified per background batch when completing a filtered desktop row. */
private const val FILTERED_HOME_COMPLETION_BATCH_SIZE = 12

private fun prioritizeDefinitions(
    definitions: List<HomeCatalogDefinition>,
    snapshot: HomeCatalogSettingsSnapshot,
): List<HomeCatalogDefinition> {
    val orderedDefinitions = definitions.sortedBy { definition ->
        snapshot.preferences[definition.key]?.order ?: Int.MAX_VALUE
    }
    val (priority, remainder) = orderedDefinitions.partition { definition ->
        val preference = snapshot.preferences[definition.key]
        if (preference == null) {
            true
        } else {
            preference.enabled || (snapshot.heroEnabled && preference.heroSourceEnabled)
        }
    }
    return priority + remainder
}

