package com.nuvio.app.features.catalog

import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.collection.TmdbCollectionSourceResolver
import com.nuvio.app.features.collection.catalogRouteKey
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.servers.serverMessage
import com.nuvio.app.features.streams.MAX_FILTERED_EMPTY_PAGE_ADVANCES
import com.nuvio.app.features.streams.withIncrementalMovieQualityFilter
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.trakt.TraktPublicListSourceResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object CatalogRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(CatalogUiState())
    val uiState: StateFlow<CatalogUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var activeRequest: CatalogRequest? = null
    private val scrollPositions = linkedMapOf<CatalogRequest, CatalogScrollPosition>()

    fun load(
        target: CatalogTarget,
        force: Boolean = false,
    ) {
        val request = catalogRequest(target)
        if (!force && activeRequest == request && (_uiState.value.items.isNotEmpty() || _uiState.value.isLoading)) {
            return
        }
        activeRequest = request
        if (target is CatalogTarget.Library) {
            observeInternalLibrary(request)
            return
        }
        fetchPage(
            request = request,
            reset = true,
            forceRefresh = force,
        )
    }

    fun loadMore() {
        val request = activeRequest ?: return
        val current = _uiState.value
        if (current.isLoading || current.nextSkip == null) return
        fetchPage(
            request = request,
            reset = false,
            forceRefresh = false,
        )
    }

    fun clear() {
        activeJob?.cancel()
        activeRequest = null
        scrollPositions.clear()
        _uiState.value = CatalogUiState()
    }

    fun scrollPosition(
        target: CatalogTarget,
    ): CatalogScrollPosition =
        scrollPositions[catalogRequest(target)]
            ?: CatalogScrollPosition()

    fun saveScrollPosition(
        target: CatalogTarget,
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
    ) {
        val request = catalogRequest(target)
        scrollPositions[request] = CatalogScrollPosition(
            firstVisibleItemIndex = firstVisibleItemIndex,
            firstVisibleItemScrollOffset = firstVisibleItemScrollOffset,
        )
    }

    private fun observeInternalLibrary(request: CatalogRequest) {
        activeJob?.cancel()
        _uiState.value = _uiState.value.copy(
            isLoading = true,
            errorMessage = null,
        )

        activeJob = scope.launch {
            try {
                val target = request.target as CatalogTarget.Library
                LibraryRepository.ensureLoaded()
                LibraryRepository.uiState.libraryCatalogStates(
                    target, LibraryRepository.uiState.libraryCatalogOrders(target),
                ).collect { state ->
                    if (activeRequest != request) return@collect
                    CustomPosterUrlRepository.ensureLoaded()
                    val posterPattern = CustomPosterUrlRepository.patternForScreen(
                        com.nuvio.app.core.poster.CustomPosterScreen.LIBRARY
                    )
                    _uiState.value = state.copy(
                        items = state.items.withCustomPosterUrls(posterPattern)
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (activeRequest != request) return@launch
                _uiState.value = CatalogUiState(
                    errorMessage = error.serverMessage() ?: error.message ?: getString(Res.string.catalog_load_failed),
                )
            }
        }
    }

    private fun fetchPage(
        request: CatalogRequest,
        reset: Boolean,
        forceRefresh: Boolean,
    ) {
        activeJob?.cancel()
        val current = _uiState.value
        val requestedSkip = if (reset) 0 else current.nextSkip ?: return

        _uiState.value = current.copy(
            items = if (reset) emptyList() else current.items,
            isLoading = true,
            nextSkip = if (reset) null else current.nextSkip,
            errorMessage = null,
        )

        activeJob = scope.launch {
            runCatching {
                fetchFilteredCatalogPage(
                    request = request,
                    requestedSkip = requestedSkip,
                    forceRefresh = forceRefresh,
                )
            }.fold(
                onSuccess = { page ->
                    if (activeRequest != request) return@fold

                    val mergedItems = if (reset) {
                        dedupeCatalogItems(page.items)
                    } else {
                        mergeCatalogItems(_uiState.value.items, page.items)
                    }
                    val supportsPagination = request.target.supportsPagination || page.rawItemCount >= CATALOG_PAGE_SIZE
                    val loadedNewItems = reset || mergedItems.size > current.items.size
                    val paginationState = nextCatalogPaginationState(
                        supportsPagination = supportsPagination,
                        requestedSkip = requestedSkip,
                        page = page,
                        loadedNewItems = loadedNewItems,
                        consecutiveDuplicatePages = if (reset) 0 else current.consecutiveDuplicatePages,
                    )
                    CustomPosterUrlRepository.ensureLoaded()
                    val posterScreen = when (request.target) {
                        is CatalogTarget.Library -> com.nuvio.app.core.poster.CustomPosterScreen.LIBRARY
                        is CatalogTarget.CollectionSource -> com.nuvio.app.core.poster.CustomPosterScreen.COLLECTIONS
                        else -> com.nuvio.app.core.poster.CustomPosterScreen.HOME
                    }
                    val posterPattern = CustomPosterUrlRepository.patternForScreen(posterScreen)
                    _uiState.value = CatalogUiState(
                        items = mergedItems.withCustomPosterUrls(posterPattern),
                        isLoading = false,
                        nextSkip = paginationState.nextSkip,
                        consecutiveDuplicatePages = paginationState.consecutiveDuplicatePages,
                        errorMessage = null,
                    )
                },
                onFailure = { error ->
                    if (activeRequest != request) return@fold

                    _uiState.value = current.copy(
                        items = if (reset) emptyList() else current.items,
                        isLoading = false,
                        nextSkip = null,
                        errorMessage = error.serverMessage() ?: error.message ?: getString(Res.string.catalog_load_failed),
                    )
                },
            )
        }
    }

    private fun catalogRequest(target: CatalogTarget): CatalogRequest {
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        return CatalogRequest(
            target = target,
            hideUnreleasedContent = snapshot.hideUnreleasedContent,
            onlyMoviesWithMinimumQualitySources = snapshot.onlyMoviesWithMinimumQualitySources,
        )
    }
}

private suspend fun fetchFilteredCatalogPage(
    request: CatalogRequest,
    requestedSkip: Int,
    forceRefresh: Boolean,
): CatalogPage {
    suspend fun fetchAt(skip: Int): CatalogPage {
        val rawPage = fetchCatalogPageAt(request, skip, forceRefresh)
        // Offset pagination is only resumable when the target supports it or the page is large
        // enough for the catalog screen to treat it as paginated. Page-numbered collection
        // sources cannot resume at an item offset, and short fixed pages have no load-more.
        val resumable = request.target !is CatalogTarget.CollectionSource &&
            (request.target.supportsPagination || rawPage.rawItemCount >= CATALOG_PAGE_SIZE)
        return rawPage.withIncrementalMovieQualityFilter(
            skip = skip,
            hideUnreleasedContent = request.hideUnreleasedContent,
            filterMovies = request.onlyMoviesWithMinimumQualitySources,
            resumable = resumable,
        )
    }

    var skip = requestedSkip
    var page = fetchAt(skip)
    if (!request.onlyMoviesWithMinimumQualitySources) return page
    var aggregate = page
    var extraPages = 0
    while (
        aggregate.items.isEmpty() &&
        aggregate.nextSkip != null &&
        extraPages < MAX_FILTERED_EMPTY_PAGE_ADVANCES
    ) {
        val supportsPagination = request.target.supportsPagination || page.rawItemCount >= CATALOG_PAGE_SIZE
        if (!supportsPagination) break
        val nextSkip = aggregate.nextSkip ?: break
        if (nextSkip <= skip) break
        skip = nextSkip
        page = fetchAt(skip)
        aggregate = CatalogPage(
            items = mergeCatalogItems(aggregate.items, page.items),
            rawItemCount = aggregate.rawItemCount + page.rawItemCount,
            nextSkip = page.nextSkip,
        )
        extraPages++
    }
    return aggregate
}

private suspend fun fetchCatalogPageAt(
    request: CatalogRequest,
    skip: Int,
    forceRefresh: Boolean,
): CatalogPage = when (val target = request.target) {
    is CatalogTarget.Addon -> fetchCatalogPage(
        manifestUrl = target.manifestUrl,
        type = target.contentType,
        catalogId = target.catalogId,
        genre = target.genre,
        skip = skip.takeIf { it > 0 },
        forceRefresh = forceRefresh,
    )

    is CatalogTarget.CollectionSource -> fetchCollectionSourcePage(
        target = target,
        page = skip.takeIf { it > 0 } ?: 1,
    )

    is CatalogTarget.Server -> ServerCatalog.page(target, skip = skip)

    is CatalogTarget.Library -> error(getString(Res.string.catalog_load_failed))
}

private suspend fun fetchCollectionSourcePage(
    target: CatalogTarget.CollectionSource,
    page: Int,
): CatalogPage {
    CollectionRepository.initialize()
    val source = CollectionRepository.getCollection(target.collectionId)
        ?.folders
        ?.firstOrNull { it.id == target.folderId }
        ?.resolvedSources
        ?.firstOrNull { it.catalogRouteKey() == target.sourceKey }
        ?: error(getString(Res.string.catalog_load_failed))

    return when {
        source.isTmdb -> TmdbCollectionSourceResolver.resolve(source = source, page = page)
        source.isTrakt -> TraktPublicListSourceResolver.resolve(source = source, page = page)
        else -> error(getString(Res.string.catalog_load_failed))
    }
}

private data class CatalogRequest(
    val target: CatalogTarget,
    val hideUnreleasedContent: Boolean,
    val onlyMoviesWithMinimumQualitySources: Boolean,
)
