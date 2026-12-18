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
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.usenet.StreamRankingFacts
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
 * Reads every quality clue a stream carries. A CAM/TS/SCR mention rejects the stream even when
 * another label looks better, while an accepted quality passes only when no CAM label was found.
 * Resolution alone ("1080p", "4K") and unknown labels do not pass.
 */
internal fun StreamItem.minimumMovieQuality(): StreamReleaseQuality {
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
            ),
        )
    }
    val qualities = buildList {
        qualityTexts.forEach { text -> add(StreamRankingFacts.parse(text).quality) }
        clientResolve?.stream?.raw?.parsed?.quality
            ?.takeIf { it.isNotBlank() }
            ?.let { quality -> add(StreamRankingFacts.parse(quality).quality) }
    }
    if (qualities.any { it == StreamReleaseQuality.CAM }) return StreamReleaseQuality.CAM
    return qualities.firstOrNull { it in MINIMUM_MOVIE_QUALITIES }
        ?: qualities.firstOrNull { it != StreamReleaseQuality.UNKNOWN }
        ?: StreamReleaseQuality.UNKNOWN
}

internal fun StreamItem.hasMinimumMovieQuality(): Boolean =
    minimumMovieQuality() in MINIMUM_MOVIE_QUALITIES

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
): Boolean {
    if (!hasMinimumMovieQuality()) return false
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
    private const val MAX_CACHE_ENTRIES = 500
    private const val MAX_CONCURRENT_CHECKS = 4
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
                embeddedStreams.forEach { stream ->
                    append('|')
                    append(stream.hashCode())
                }
            }
            val verifiedEmbedded = runCatchingUnlessCancelled {
                cache.getOrLoad(key) {
                    embeddedStreams.any { stream -> stream.isVerifiedReproducibleSource() }
                }
            }.getOrDefault(false)
            // Embedded streams are not the only possible source: a movie can still be playable
            // through the configured add-ons, servers or debrid when none of its embedded
            // streams meets the minimum quality.
            if (verifiedEmbedded) return true
        }

        val targets = buildSearchTargets(type = type, videoId = videoId)
        if (targets == null || targets.totalTasks == 0) return false
        val key = "$profileId|$type|$videoId|$debridFingerprint|${targets.sourceConfiguration}"
        return cache.getOrLoad(key) {
            searchForVerifiedSource(targets)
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

    private suspend fun searchForVerifiedSource(targets: StreamSearchTargets): Boolean {
        if (targets.pluginProviderGroups.isNotEmpty()) {
            PluginRepository.setLocalPluginSearchPaused(false)
        }
        var verified = false
        StreamSearchSessions.search(
            profileId = ProfileRepository.activeProfileId,
            targets = targets,
            forceRefresh = false,
        ).transformWhile<StreamLoadCompletion, Boolean> { completion ->
            if (hasVerifiedStream(completion)) {
                verified = true
                false
            } else {
                true
            }
        }.collect()
        return verified
    }

    private suspend fun hasVerifiedStream(completion: StreamLoadCompletion): Boolean {
        val streams = when (completion) {
            is StreamLoadCompletion.Addon -> completion.group.streams
            is StreamLoadCompletion.PluginScraper -> completion.streams
        }
        val candidates = streams.filter { stream -> stream.hasMinimumMovieQuality() }
        if (candidates.isEmpty()) return false
        // Probe a few candidates at a time and stop at the first batch that has a playable source.
        return candidates.chunked(VERIFY_BATCH_SIZE).any { batch ->
            coroutineScope {
                batch.map { stream ->
                    async {
                        runCatchingUnlessCancelled { stream.isVerifiedReproducibleSource() }
                            .getOrDefault(false)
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
