package com.nuvio.app.features.streams

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.httpProbeStatus
import com.nuvio.app.features.catalog.CatalogPage
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.debrid.LocalDebridAvailabilityService
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.features.usenet.StreamReleaseQuality
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** The source qualities that count as WEBRip or higher for the movie availability filter. */
internal val MINIMUM_MOVIE_QUALITIES = setOf(
    StreamReleaseQuality.REMUX,
    StreamReleaseQuality.BLURAY,
    StreamReleaseQuality.WEB_DL,
    StreamReleaseQuality.WEBRIP,
)

/**
 * Explicit quality labels this filter trusts. A bare "WEB", a resolution ("1080p") or a label
 * such as "HDTV"/"DVD" is not enough: those are how screen recordings and other low-quality
 * releases often disguise themselves.
 */
private val EXPLICIT_QUALITY_PATTERNS: List<Pair<Regex, StreamReleaseQuality>> = listOf(
    Regex("""(?i)(?:^|[^a-z0-9])(?:remux|bd[ ._-]?remux)(?:[^a-z0-9]|$)""") to
        StreamReleaseQuality.REMUX,
    Regex("""(?i)(?:^|[^a-z0-9])(?:blu[ ._-]?ray|bd[ ._-]?rip|br[ ._-]?rip|bdmv)(?:[^a-z0-9]|$)""") to
        StreamReleaseQuality.BLURAY,
    Regex("""(?i)(?:^|[^a-z0-9])web[ ._-]?dl(?:[ ._-]?rip)?(?:[^a-z0-9]|$)""") to
        StreamReleaseQuality.WEB_DL,
    Regex("""(?i)(?:^|[^a-z0-9])web[ ._-]?rip(?:[^a-z0-9]|$)""") to StreamReleaseQuality.WEBRIP,
)

/**
 * Screen-recording markers. These are matched anywhere in the stream text, including inside
 * common suffixes such as "CAMRip", "HDCAMRip", "BDSCR" or "SCRRip", and always reject the stream
 * even when another label looks better.
 */
private val CAM_QUALITY_PATTERNS = listOf(
    Regex("""(?i)(?:^|[^a-z0-9])(?:hd|hq)?cam(?:rip|r)?(?:[^a-z0-9]|$)"""),
    Regex("""(?i)(?:^|[^a-z0-9])(?:hd)?(?:ts|tc)(?:rip|r)?(?:[^a-z0-9]|$)"""),
    Regex("""(?i)(?:^|[^a-z0-9])tele[ ._-]?(?:sync|cine)(?:[^a-z0-9]|$)"""),
    Regex("""(?i)(?:^|[^a-z0-9])(?:(?:dvd|bd|hd)[ ._-]?)?scr(?:eener|een|ip|rip|r)?(?:[^a-z0-9]|$)"""),
    Regex("""(?i)(?:^|[^a-z0-9])(?:new[ ._-]?source|newsrc)(?:[^a-z0-9]|$)"""),
)

/**
 * Reads every quality clue a stream carries. A CAM/TS/SCR mention rejects the stream even when
 * another label looks better, while an accepted quality passes only when it is named explicitly.
 * Resolution alone ("1080p", "4K"), a bare "WEB" and unknown labels do not pass.
 *
 * [movieTitle] is removed from each text before parsing so a movie called "Cam", "TS" or "Web"
 * does not turn its own title into a quality label.
 */
internal fun StreamItem.minimumMovieQuality(movieTitle: String? = null): StreamReleaseQuality {
    val titlePattern = movieTitle?.let(::movieTitlePattern)
    val qualityTexts = buildList {
        addAll(
            listOfNotNull(
                name,
                title,
                description,
                behaviorHints.filename,
                clientResolve?.title,
                clientResolve?.torrentName,
                clientResolve?.filename,
                clientResolve?.stream?.raw?.torrentName,
                clientResolve?.stream?.raw?.filename,
                clientResolve?.stream?.raw?.parsed?.rawTitle,
                clientResolve?.stream?.raw?.parsed?.parsedTitle,
                clientResolve?.stream?.raw?.parsed?.quality,
            ),
        )
    }.map { text ->
        if (titlePattern == null) text else stripMovieTitle(text, titlePattern)
    }
    if (qualityTexts.any { text -> CAM_QUALITY_PATTERNS.any { pattern -> pattern.containsMatchIn(text) } }) {
        return StreamReleaseQuality.CAM
    }
    return EXPLICIT_QUALITY_PATTERNS.firstOrNull { (pattern, _) ->
        qualityTexts.any(pattern::containsMatchIn)
    }?.second ?: StreamReleaseQuality.UNKNOWN
}

private fun movieTitlePattern(movieTitle: String): Regex? {
    val title = movieTitle.trim()
    if (title.isBlank()) return null
    val words = title.split(Regex("\\s+"))
        .filter(String::isNotBlank)
        .joinToString("[ ._-]+") { word -> Regex.escape(word) }
    if (words.isBlank()) return null
    return Regex("(?i)(?:^|[^a-z0-9])$words(?:[^a-z0-9]|$)")
}

/**
 * Removes title occurrences without eating an explicit accepted quality label they overlap, so a
 * movie named "Web" does not erase the "WEB-DL" label from its own release name.
 */
private fun stripMovieTitle(text: String, titlePattern: Regex): String {
    val titleMatches = titlePattern.findAll(text).toList()
    if (titleMatches.isEmpty()) return text
    val qualityRanges = EXPLICIT_QUALITY_PATTERNS.flatMap { (pattern, _) ->
        pattern.findAll(text).map { match -> match.range }
    }
    if (qualityRanges.isEmpty()) return titlePattern.replace(text, " ")
    return buildString(text.length) {
        var cursor = 0
        for (match in titleMatches) {
            val overlapsQuality = qualityRanges.any { range ->
                match.range.first <= range.last && range.first <= match.range.last
            }
            if (overlapsQuality) continue
            append(text, cursor, match.range.first)
            append(' ')
            cursor = match.range.last + 1
        }
        append(text, cursor, text.length)
    }
}

internal fun StreamItem.hasMinimumMovieQuality(movieTitle: String? = null): Boolean =
    minimumMovieQuality(movieTitle) in MINIMUM_MOVIE_QUALITIES

private val P2P_SEEDER_PATTERNS = listOf(
    // Regular string so the optional emoji variation selector is a real character on every target.
    Regex("[👤👥]\uFE0F?\\s*(\\d+)"),
    Regex("""(?i)\b(?:seeders?|seeds?)\b\s*[:=]?\s*(\d+)"""),
    Regex("""(?i)\b(\d+)\s*(?:seeders?|seeds?)\b"""),
)

/** Seeders an add-on reports in the stream text, or null when it does not report a count. */
internal fun StreamItem.reportedP2pSeeders(): Int? {
    for (text in listOfNotNull(name, title, description)) {
        for (pattern in P2P_SEEDER_PATTERNS) {
            pattern.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        }
    }
    return null
}

/**
 * A torrent is an available P2P source when it has an info hash and the add-on reports at least
 * one seeder. Add-ons that omit the count are rejected because availability cannot be verified
 * without starting a download.
 */
internal fun StreamItem.hasReportedP2pAvailability(): Boolean =
    isTorrentStream && p2pInfoHash != null && (reportedP2pSeeders() ?: 0) > 0

/**
 * P2P playback is available when this platform supports it and the torrent reports a seeder.
 * The profile's P2P consent toggle is deliberately not checked: the player asks for consent
 * when a P2P source starts, just like it does for any other selectable torrent stream.
 */
internal fun StreamItem.hasPlayableP2pTorrent(
    p2pSupported: Boolean = AppFeaturePolicy.p2pEnabled,
): Boolean = p2pSupported && hasReportedP2pAvailability()

/**
 * A stream is reproducible when the user's current sources can actually play it:
 * - a server candidate is ready for playback through the configured server connection;
 * - a Usenet release can be opened by the engine and was not marked unavailable;
 * - a direct debrid client-resolve stream is cached and backed by the active resolver;
 * - a direct URL answers a short HTTP range probe with 2xx;
 * - a torrent is confirmed cached by the active debrid service that can resolve it locally,
 *   or P2P playback is supported by this platform and the torrent reports at least one seeder.
 *
 * External links and YouTube ids are not media sources on their own.
 */
internal suspend fun StreamItem.isVerifiedReproducibleSource(
    probe: suspend (url: String, headers: Map<String, String>) -> Int? = { url, headers ->
        httpProbeStatus(url = url, headers = headers)
    },
    serverAvailable: () -> Boolean = { serverTarget != null },
    usenetAvailable: () -> Boolean = {
        isUsenet && UsenetRepository.isSupported && !UsenetPlayback.isMarkedUnavailable(this)
    },
    directDebridAvailable: () -> Boolean = {
        DirectDebridPlaybackResolver.shouldResolveToPlayableStream(this)
    },
    cachedTorrentAvailable: () -> Boolean = {
        isCachedDebridTorrentStream &&
            DebridSettingsRepository.snapshot().canResolvePlayableLinks &&
            DirectDebridPlaybackResolver.shouldResolveToPlayableStream(this)
    },
    p2pTorrentAvailable: () -> Boolean = { hasPlayableP2pTorrent() },
    movieTitle: String? = null,
): Boolean {
    if (!hasMinimumMovieQuality(movieTitle)) return false
    if (serverTarget != null) return serverAvailable()
    if (isUsenet) return usenetAvailable()
    val directUrl = playableDirectUrl
    if (isDirectDebridStream && directUrl == null) return directDebridAvailable()
    if (directUrl != null) {
        val status = probe(directUrl, behaviorHints.proxyHeaders?.request.orEmpty()) ?: return false
        return status in 200..299
    }
    if (isTorrentStream) return cachedTorrentAvailable() || p2pTorrentAvailable()
    return false
}

internal fun MetaPreview.isMovieForMinimumQualityFilter(): Boolean =
    type.trim().equals("movie", ignoreCase = true)

/** How many extra raw pages are fetched when a filtered page comes back empty. */
internal const val MAX_FILTERED_EMPTY_PAGE_ADVANCES = 3

/** Batch sizes used to filter long catalog pages before returning them. */
internal const val FILTERED_CATALOG_BATCH_SIZE = 12
internal const val FILTERED_CATALOG_MIN_ITEMS = 12
internal const val FILTERED_CATALOG_MAX_BATCHES = 4

/**
 * Filters only the first verified batch of a long, offset-paginated page. The returned page points
 * the next skip at the first item that was not checked yet, so the rest keeps coming in later pages
 * instead of waiting for every movie on a 100-item page to be checked. Page-numbered or
 * non-paginated sources pass [resumable] as false: they are filtered in full so no verified item is
 * dropped without a way to load it later.
 */
internal suspend fun CatalogPage.withIncrementalMovieQualityFilter(
    skip: Int,
    hideUnreleasedContent: Boolean,
    filterMovies: Boolean,
    resumable: Boolean,
): CatalogPage {
    if (!filterMovies) return withUnreleasedFilter(hideUnreleasedContent)
    if (items.isEmpty()) return withUnreleasedFilter(hideUnreleasedContent)
    val rawItems = items
    if (!resumable) {
        val filtered = MinimumMovieQualitySourceFilter.filter(rawItems, enabled = true)
        val verifiedItems = if (hideUnreleasedContent) {
            filtered.filterReleasedItems(CurrentDateProvider.todayIsoDate())
        } else {
            filtered
        }
        return copy(items = verifiedItems)
    }
    val batch = MinimumMovieQualitySourceFilter.filterBatch(
        items = rawItems,
        batchSize = FILTERED_CATALOG_BATCH_SIZE,
        minimumItems = FILTERED_CATALOG_MIN_ITEMS,
        maxBatches = FILTERED_CATALOG_MAX_BATCHES,
    )
    val verifiedItems = if (hideUnreleasedContent) {
        batch.items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
    } else {
        batch.items
    }
    val consumed = batch.nextIndex
    return CatalogPage(
        items = verifiedItems,
        rawItemCount = rawItemCount,
        nextSkip = if (consumed < rawItems.size) skip + consumed else nextSkip,
    )
}

private fun CatalogPage.withUnreleasedFilter(hideUnreleasedContent: Boolean): CatalogPage {
    if (!hideUnreleasedContent) return this
    val filteredItems = items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
    return if (filteredItems.size == items.size) this else copy(items = filteredItems)
}

internal suspend fun CatalogPage.withMinimumMovieQualityMovieFilter(enabled: Boolean): CatalogPage {
    if (!enabled) return this
    val filteredItems = MinimumMovieQualitySourceFilter.filter(items, enabled = true)
    return if (filteredItems.size == items.size) this else copy(items = filteredItems)
}

/**
 * Keeps non-movie items and movies for which [isAvailable] verifies at least one reproducible
 * source of WEBRip quality or higher. Checks run concurrently and a failing check excludes the
 * movie instead of failing the whole list.
 */
internal suspend fun filterMoviesWithVerifiedSources(
    items: List<MetaPreview>,
    isAvailable: suspend (MetaPreview) -> Boolean,
): List<MetaPreview> {
    if (items.none(MetaPreview::isMovieForMinimumQualityFilter)) return items
    val availability = coroutineScope {
        items.map { item ->
            async {
                if (!item.isMovieForMinimumQualityFilter()) return@async true
                try {
                    isAvailable(item)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    false
                }
            }
        }.awaitAll()
    }
    return items.filterIndexed { index, _ -> availability[index] }
}

/** A verified slice of a list, and the index where the next slice starts. */
internal data class FilteredMovieBatch(
    val items: List<MetaPreview>,
    val nextIndex: Int,
    val done: Boolean,
)

/**
 * Verifies [items] in small slices so callers can show results before the whole list is checked.
 * Stops after [minimumItems] verified entries, or after [maxBatches] slices, and returns the index
 * the next call should start from. A [minimumItems] of zero checks exactly one slice.
 */
internal suspend fun filterMovieBatch(
    items: List<MetaPreview>,
    startIndex: Int = 0,
    batchSize: Int,
    minimumItems: Int = 1,
    maxBatches: Int = 4,
    isAvailable: suspend (MetaPreview) -> Boolean,
): FilteredMovieBatch {
    if (items.isEmpty()) return FilteredMovieBatch(emptyList(), 0, true)
    val start = startIndex.coerceIn(0, items.size)
    if (items.none(MetaPreview::isMovieForMinimumQualityFilter)) {
        // Series, anime and mixed-shelf non-movie lists are not affected by the movie filter,
        // so return the whole slice at once instead of pacing it through background batches.
        return FilteredMovieBatch(
            items = items.drop(start),
            nextIndex = items.size,
            done = true,
        )
    }
    var index = start
    val verified = mutableListOf<MetaPreview>()
    var batches = 0
    val size = batchSize.coerceAtLeast(1)
    while (index < items.size && batches < maxBatches) {
        val end = minOf(index + size, items.size)
        verified += filterMoviesWithVerifiedSources(items.subList(index, end), isAvailable)
        index = end
        batches++
        if (verified.size >= minimumItems) break
    }
    return FilteredMovieBatch(
        items = verified,
        nextIndex = index,
        done = index >= items.size,
    )
}

/** Bounded in-memory cache with TTL, in-flight de-duplication and a concurrency limit. */
internal class AvailabilityCheckCache(
    private val ttlMs: Long,
    private val maxEntries: Int,
    private val maxConcurrentChecks: Int,
    private val nowMs: () -> Long = { epochMs() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private data class Entry(val available: Boolean, val checkedAtMs: Long)

    private val mutex = Mutex()
    private val entries = LinkedHashMap<String, Entry>()
    private val inFlight = mutableMapOf<String, CompletableDeferred<Boolean>>()
    private val permits = Semaphore(maxConcurrentChecks.coerceAtLeast(1))

    /**
     * Bumped by [clear]. A load that started before the clear still answers its waiter, but its
     * result is not stored, so it cannot repopulate the cache after the clear.
     */
    private var generation = 0L

    suspend fun getOrLoad(key: String, load: suspend () -> Boolean): Boolean {
        var owned: CompletableDeferred<Boolean>? = null
        var ownedGeneration = -1L
        val pending = mutex.withLock {
            val now = nowMs()
            purgeExpiredLocked(now)
            entries[key]?.let { entry ->
                // Reinsert to keep the map in least-recently-used order.
                entries.remove(key)
                entries[key] = entry
                return@withLock CompletableDeferred(entry.available)
            }
            inFlight[key]?.let { return@withLock it }
            CompletableDeferred<Boolean>().also { created ->
                inFlight[key] = created
                owned = created
                ownedGeneration = generation
            }
        }
        owned?.let { result ->
            scope.launch(start = CoroutineStart.DEFAULT) {
                try {
                    val available = permits.withPermit { load() }
                    mutex.withLock {
                        if (inFlight[key] === result) inFlight.remove(key)
                        if (generation == ownedGeneration) {
                            putLocked(key, Entry(available, nowMs()))
                        }
                    }
                    result.complete(available)
                } catch (error: CancellationException) {
                    mutex.withLock {
                        if (inFlight[key] === result) inFlight.remove(key)
                    }
                    result.completeExceptionally(error)
                    throw error
                } catch (error: Throwable) {
                    mutex.withLock {
                        if (inFlight[key] === result) inFlight.remove(key)
                    }
                    result.completeExceptionally(error)
                }
            }
        }
        return pending.await()
    }

    /**
     * Drops cached results. In-flight checks are left alone: their waiters must still complete,
     * and [generation] keeps their results from being cached after this call.
     */
    suspend fun clear() = mutex.withLock {
        entries.clear()
        generation++
    }

    private fun purgeExpiredLocked(now: Long) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (now - entry.checkedAtMs >= ttlMs) iterator.remove()
        }
    }

    private fun putLocked(key: String, entry: Entry) {
        entries.remove(key)
        entries[key] = entry
        while (entries.size > maxEntries) {
            val oldest = entries.entries.iterator()
            if (!oldest.hasNext()) return
            oldest.next()
            oldest.remove()
        }
    }
}

/**
 * Decides whether a movie has at least one verified, reproducible source of WEBRip quality or
 * higher with the profile's current addons, plugins, servers, Usenet and debrid setup.
 */
internal object MinimumMovieQualitySourceFilter {
    private const val CACHE_TTL_MS = 15L * 60L * 1_000L
    private const val MAX_CACHE_ENTRIES = 1_500
    private const val MAX_CONCURRENT_CHECKS = 8
    private const val VERIFY_BATCH_SIZE = 4

    private val cache = AvailabilityCheckCache(
        ttlMs = CACHE_TTL_MS,
        maxEntries = MAX_CACHE_ENTRIES,
        maxConcurrentChecks = MAX_CONCURRENT_CHECKS,
    )

    /** Filters [items] when the local setting is enabled; other items stay in order. */
    suspend fun filter(items: List<MetaPreview>, enabled: Boolean): List<MetaPreview> {
        if (!enabled) return items
        return filterMoviesWithVerifiedSources(items) { item -> isMovieAvailable(item) }
    }

    /**
     * Filters a slice of [items] at [startIndex], checking up to [batchSize] entries per pass.
     * Stops once [minimumItems] movies are verified or [maxBatches] passes ran, so callers can
     * publish a row or page without waiting for every entry to be checked.
     */
    suspend fun filterBatch(
        items: List<MetaPreview>,
        startIndex: Int = 0,
        batchSize: Int,
        minimumItems: Int = 1,
        maxBatches: Int = 4,
    ): FilteredMovieBatch = filterMovieBatch(
        items = items,
        startIndex = startIndex,
        batchSize = batchSize,
        minimumItems = minimumItems,
        maxBatches = maxBatches,
        isAvailable = { item -> isMovieAvailable(item) },
    )

    private suspend fun isMovieAvailable(item: MetaPreview): Boolean {
        val type = item.type.trim().lowercase()
        val videoId = item.id.trim()
        if (type != "movie" || videoId.isBlank()) return false

        val profileId = ProfileRepository.activeProfileId
        val debridFingerprint = debridFingerprint()
        val embeddedStreams = MetaDetailsRepository.findEmbeddedStreams(videoId)
        if (embeddedStreams.isNotEmpty()) {
            val key = buildString {
                append("embedded|")
                append(profileId)
                append('|')
                append(type)
                append('|')
                append(videoId)
                append('|')
                append(debridFingerprint)
                append('|')
                append(item.name.hashCode())
                embeddedStreams.forEach { stream ->
                    append('|')
                    append(stream.hashCode())
                }
            }
            val verifiedEmbedded = runCatchingUnlessCancelled {
                cache.getOrLoad(key) {
                    embeddedStreams.any { stream ->
                        stream.isVerifiedReproducibleSource(movieTitle = item.name)
                    }
                }
            }.getOrDefault(false)
            // Embedded streams are not the only possible source: a movie can still be playable
            // through the configured add-ons, servers or debrid when none of its embedded
            // streams meets the minimum quality.
            if (verifiedEmbedded) return true
        }

        val targets = buildSearchTargets(type = type, videoId = videoId)
        if (targets == null || targets.totalTasks == 0) return false
        val key = "$profileId|$type|$videoId|$debridFingerprint|${item.name.hashCode()}|${targets.sourceConfiguration}"
        return cache.getOrLoad(key) {
            searchForVerifiedSource(targets, movieTitle = item.name)
        }
    }

    private suspend fun buildSearchTargets(type: String, videoId: String): StreamSearchTargets? {
        if (ServerStreams.isNativeRequest(videoId)) {
            val serverSources = ServerStreams.sources(type, videoId, season = null, episode = null)
            if (serverSources.isEmpty()) return null
            return StreamSearchTargets(
                type = type,
                videoId = videoId,
                season = null,
                episode = null,
                streamAddons = emptyList(),
                serverSources = serverSources,
                pluginProviderGroups = emptyList(),
                usenetSource = null,
            )
        }

        val pluginUiState = if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.initialize()
            PluginRepository.uiState.value
        } else {
            null
        }
        val serverSources = ServerStreams.sources(type, videoId, season = null, episode = null)
        val installedAddons = AddonRepository.uiState.value.addons.enabledAddons()
        val pluginScrapers = if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.getEnabledScrapersForType(type)
        } else {
            emptyList()
        }
        val pluginProviderGroups = if (pluginUiState == null) {
            emptyList()
        } else {
            pluginScrapers.toPluginProviderGroups(
                repositories = pluginUiState.repositories,
                groupByRepository = pluginUiState.groupStreamsByRepository,
            )
        }
        val usenetSource = UsenetStreamSource.create(type, videoId, season = null, episode = null, contentId = null)
        val streamAddons = installedAddons.mapNotNull { addon ->
            val manifest = addon.manifest ?: return@mapNotNull null
            if (!manifest.supportsStream(type, videoId)) return@mapNotNull null
            InstalledStreamAddonTarget(
                addonName = addon.displayTitle.ifBlank { manifest.name },
                addonId = addon.streamAddonInstanceId(manifest.id),
                manifest = manifest,
                manifestUrl = addon.manifestUrl,
            )
        }
        if (
            streamAddons.isEmpty() &&
            pluginProviderGroups.isEmpty() &&
            serverSources.isEmpty() &&
            usenetSource == null
        ) {
            return null
        }
        return StreamSearchTargets(
            type = type,
            videoId = videoId,
            season = null,
            episode = null,
            streamAddons = streamAddons,
            serverSources = serverSources,
            pluginProviderGroups = pluginProviderGroups,
            usenetSource = usenetSource,
        )
    }

    private suspend fun searchForVerifiedSource(
        targets: StreamSearchTargets,
        movieTitle: String?,
    ): Boolean {
        if (targets.pluginProviderGroups.isNotEmpty()) {
            PluginRepository.setLocalPluginSearchPaused(false)
        }
        var verified = false
        StreamSearchSessions.search(
            profileId = ProfileRepository.activeProfileId,
            targets = targets,
            forceRefresh = false,
        ).transformWhile<StreamLoadCompletion, Boolean> { completion ->
            if (hasVerifiedStream(completion, movieTitle)) {
                verified = true
                false
            } else {
                true
            }
        }.collect()
        return verified
    }

    private suspend fun hasVerifiedStream(
        completion: StreamLoadCompletion,
        movieTitle: String?,
    ): Boolean {
        val streams = when (completion) {
            is StreamLoadCompletion.Addon -> completion.group.streams
            is StreamLoadCompletion.PluginScraper -> completion.streams
        }
        val candidates = streams.filter { stream -> stream.hasMinimumMovieQuality(movieTitle) }
        if (candidates.isEmpty()) return false
        // Probe a few candidates at a time and stop at the first batch that has a playable source.
        return candidates.chunked(VERIFY_BATCH_SIZE).any { batch ->
            coroutineScope {
                batch.map { stream ->
                    async {
                        runCatchingUnlessCancelled {
                            stream.isVerifiedReproducibleSource(movieTitle = movieTitle)
                        }.getOrDefault(false)
                    }
                }.awaitAll().any { verified -> verified }
            }
        }
    }

    private fun debridFingerprint(): String {
        val settings = DebridSettingsRepository.snapshot()
        val activeProvider = settings.activeResolverProviderId.orEmpty()
        val activeKeyHash = settings.apiKeyFor(activeProvider).hashCode()
        return buildString {
            append(settings.canResolvePlayableLinks)
            append(':')
            append(settings.enabled)
            append(':')
            append(activeProvider)
            append(':')
            append(activeKeyHash)
            append(':')
            append(LocalDebridAvailabilityService.cacheCheckConfiguration())
        }
    }
}
