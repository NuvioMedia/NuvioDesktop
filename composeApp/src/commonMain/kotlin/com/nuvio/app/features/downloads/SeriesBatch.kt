package com.nuvio.app.features.downloads

import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import kotlinx.coroutines.delay
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.debrid.DebridStreamMetadata
import com.nuvio.app.features.debrid.DebridStreamPreferences
import com.nuvio.app.features.debrid.DebridStreamResolution
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.isReleasedBy
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.canonicalP2pInfoHash
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamParser
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.streams.supportsStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal fun MetaDetails.batchEpisodes(today: String) = videos.asSequence()
    .filter { it.id.isNotBlank() && (it.season ?: -1) >= 0 && (it.episode ?: 0) > 0 }
    .filter { it.available && it.isReleasedBy(today) }
    .distinctBy { it.season to it.episode }
    .distinctBy { it.id }
    .sortedWith(compareBy({ it.season }, { it.episode }))
    .toList()

internal val MetaDetails.hasEpisodes: Boolean
    get() = type.equals("series", ignoreCase = true) || videos.any { it.season != null && it.episode != null }

// Use the real video ID for stream lookup. A standalone title keeps null season and
// episode numbers so it uses the same storage and playback key as a direct download.
internal fun MetaDetails.downloadTargets(today: String): List<MetaVideo> {
    if (hasEpisodes) return batchEpisodes(today)
    val target = defaultVideoId?.takeIf { it.isNotBlank() }
    val video = videos.firstOrNull { it.id == (target ?: id) }
        ?: videos.singleOrNull()?.takeIf { target == null }
    val sourceId = target ?: video?.id?.takeIf { it.isNotBlank() } ?: id
    if (sourceId.isBlank() || video?.available == false || video?.isReleasedBy(today) == false) return emptyList()
    return listOf(MetaVideo(sourceId, name, thumbnail = background ?: poster,
        runtime = video?.runtime ?: runtime?.substringBefore(" ")?.toIntOrNull(),
        streams = video?.streams.orEmpty()))
}

internal fun MetaVideo.inlineTorrents(used: Set<TorrentFile>): List<ProviderResult> =
    streams.groupBy { it.addonId }.mapNotNull { (id, entries) ->
        val valid = entries.batchMatches(id, null, used)
        if (valid.isEmpty()) null else ProviderResult(id, valid.first().addonName, valid)
    }

internal fun List<MetaVideo>.forBatchSeason(season: Int?) =
    filter { if (season == null) it.season != 0 else it.season == season }

internal fun batchProviders(type: String, videoId: String) =
    AddonRepository.uiState.value.addons.enabledAddons().mapNotNull { addon ->
        val manifest = addon.manifest ?: return@mapNotNull null
        if (!manifest.supportsStream(type, videoId)) return@mapNotNull null
        InstalledStreamAddonTarget(
            addon.displayTitle.ifBlank { manifest.name }, addon.streamAddonInstanceId(manifest.id),
            manifest, addon.manifestUrl,
        )
    }

private val preferences = DebridStreamPreferences()
internal typealias TorrentFile = Pair<String, Int?>

internal fun DownloadItem.torrentFile(): TorrentFile? =
    torrentSource?.let { it.infoHash.lowercase() to it.fileIdx }

internal fun StreamItem.torrentFile(): TorrentFile? {
    if (!isTorrentStream || playableDirectUrl != null || behaviorHints.clearKeys != null) return null
    val hash = p2pInfoHash ?: return null
    val index = p2pFileIdx
    if (index != null && index < 0) return null
    return runCatching { canonicalP2pInfoHash(hash) }.getOrNull()?.let { it to index }
}

// An unindexed torrent could refer to any file in the pack.
internal fun TorrentFile.conflicts(other: TorrentFile) =
    first == other.first && (second == null || other.second == null || second == other.second)

internal fun List<StreamItem>.batchMatches(
    providerId: String,
    quality: DebridStreamResolution?,
    used: Set<TorrentFile>,
): List<StreamItem> {
    if (quality == DebridStreamResolution.UNKNOWN) return emptyList()
    val seen = mutableSetOf<TorrentFile>()
    return filter { stream ->
        if (stream.addonId != providerId) return@filter false
        val file = stream.torrentFile() ?: return@filter false
        used.none(file::conflicts) && (quality == null || stream.batchResolution() == quality) &&
            seen.add(file)
    }.ranked()
}

internal data class ProviderResult(
    val id: String,
    val name: String,
    val streams: List<StreamItem>,
    val failed: Boolean = false,
    // Build the metadata index in the provider worker. Subsets made with copy reuse it.
    private val resolutions: Map<StreamItem, DebridStreamResolution> = streams.associateWith { it.batchResolution() },
) {
    fun resolutionOf(stream: StreamItem) = resolutions[stream] ?: stream.batchResolution()
}

// Stable ties follow the user's add-on order, independent of response latency.
internal fun List<ProviderResult>.bestMatch() =
    filter { !it.failed && it.streams.isNotEmpty() }.maxByOrNull { it.streams.size }

internal fun StreamItem.batchResolution() = DebridStreamMetadata.facts(this, preferences).resolution

internal data class BatchSource(
    val stream: StreamItem,
    val resolution: DebridStreamResolution,
    val matches: Int,
)

// Fetch once per provider, then choose locally. A null ceiling follows each episode independently.
internal fun List<ProviderResult>.pickSource(
    ceiling: DebridStreamResolution?,
    preferred: String?,
    attempts: Collection<DebridStreamResolution> = emptyList(),
    lastProvider: String? = null,
    playing: String? = null,
): BatchSource? {
    val grouped = filterNot { it.failed }.map { provider ->
        provider to provider.streams.groupBy(provider::resolutionOf)
    }
    val failures = attempts.groupingBy { it }.eachCount()
    // Give another source a chance at the same resolution before trying the next tier.
    // Return to richer tiers in later rounds if the lower tiers also fail.
    val order = DebridStreamResolution.defaultOrder
        .filter { ceiling == null || it.value in 1..ceiling.value }
        .sortedBy { (failures[it] ?: 0) / 2 }
    fun choose(allowBusy: Boolean, allowUnseeded: Boolean, onlyPreferred: Boolean = false): BatchSource? {
        for (resolution in order) {
            val options = grouped.mapNotNull { (provider, tiers) ->
                if (onlyPreferred && provider.id != preferred) return@mapNotNull null
                val streams = tiers[resolution]?.filter {
                    (allowBusy || playing == null || it.torrentFile()?.first != playing) &&
                        (allowUnseeded || it.seeders() != 0)
                } ?: return@mapNotNull null
                if (streams.isEmpty()) null else provider.copy(streams = streams)
            }
            val alternate = options.filterNot { it.id == lastProvider }.ifEmpty { options }
            val winner = alternate.firstOrNull { it.id == preferred } ?: alternate.bestMatch() ?: continue
            return BatchSource(winner.streams.first(), resolution, winner.streams.size)
        }
        return null
    }
    if (preferred != null && attempts.isEmpty()) {
        choose(allowBusy = false, allowUnseeded = false, onlyPreferred = true)?.let { return it }
    }
    return choose(allowBusy = false, allowUnseeded = false)
        ?: choose(allowBusy = false, allowUnseeded = true)
        ?: if (playing != null) choose(allowBusy = true, allowUnseeded = true) else null
}

private const val MaxSourcesPerEpisode = 8

private val lookups = Semaphore(4)

internal suspend fun searchProviders(
    type: String,
    videoId: String,
    providers: List<InstalledStreamAddonTarget>,
    quality: DebridStreamResolution?,
    used: Set<TorrentFile>,
    refresh: Boolean = false,
    fetch: suspend (String, Boolean) -> String = ::fetchAddonResponseText,
): List<ProviderResult> = coroutineScope {
    providers.map { provider ->
        async(Dispatchers.Default) {
            try {
                lookups.withPermit {
                    withTimeoutOrNull(20_000L) {
                        val url = buildAddonResourceUrl(provider.manifest.transportUrl, "stream", type, videoId)
                        val matches = StreamParser.parse(
                            fetch(url, refresh),
                            provider.addonName, provider.addonId, provider.manifest.logoUrl,
                        ).batchMatches(provider.addonId, quality, used)
                        ProviderResult(provider.addonId, provider.addonName, matches)
                    }
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                null
            } catch (_: Exception) {
                null
            } ?: ProviderResult(provider.addonId, provider.addonName, emptyList(), failed = true)
        }
    }.awaitAll()
}

internal fun DownloadItem.episodeKey() = seasonNumber to episodeNumber
internal fun MetaVideo.episodeKey() = season to episode

internal data class BatchProgress(
    val meta: MetaDetails,
    val episodes: List<MetaVideo>,
    val quality: DebridStreamResolution?,
    val providerId: String?,
    val cursor: Int = 0,
    val missing: Set<String> = emptySet(),
    val errors: Set<String> = emptySet(),
    val matches: Int? = null,
    val transferId: String? = null,
    val activeResolution: DebridStreamResolution? = null,
    val embeddedIds: Set<String> = episodes.filter { it.streams.isNotEmpty() }.mapTo(mutableSetOf()) { it.id },
) {
    val current get() = episodes.getOrNull(cursor)
    val running get() = current != null
    fun owns(item: DownloadItem) = meta.id == item.parentMetaId && current?.episodeKey() == item.episodeKey()
}

internal fun List<DownloadItem>.usedFiles(metaId: String): Set<TorrentFile> =
    filter { it.parentMetaId == metaId }.mapNotNullTo(mutableSetOf()) { it.torrentFile() }

internal fun List<DownloadItem>.itemFor(metaId: String, video: MetaVideo) =
    firstOrNull { it.parentMetaId == metaId && it.episodeKey() == video.episodeKey() }

internal fun BatchProgress.contains(metaId: String, video: MetaVideo): Boolean =
    meta.id == metaId && episodes.subList(cursor, episodes.size).any { it.episodeKey() == video.episodeKey() }

internal fun DownloadItem.shouldWait(queued: Set<String>, playing: String?): Boolean =
    status == DownloadStatus.Paused || id in queued ||
        (playing != null && torrentFile()?.first == playing && status == DownloadStatus.Downloading)

// Only edit waiting episodes. The active worker keeps its transfer, timeout and retry budget.
internal fun BatchProgress.editPending(video: MetaVideo, promote: Boolean, active: Boolean): BatchProgress {
    val start = if (active) cursor + 1 else cursor
    val index = episodes.indexOfFirst { it.id == video.id }
    if (index < start || (promote && index == start)) return this
    val revised = episodes.toMutableList()
    val moved = revised.removeAt(index)
    if (promote) revised.add(start, moved)
    return copy(episodes = revised)
}

internal object SeriesBatch {
    val playingHash = MutableStateFlow<String?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val state = MutableStateFlow<BatchProgress?>(null)
    val progress = state.asStateFlow()
    private val waiting = MutableStateFlow<List<BatchProgress>>(emptyList())
    val backlog = waiting.asStateFlow()
    private var job: Job? = null
    private var owner: Int? = null
    private val items get() = DownloadsRepository.uiState.value.items
    private val offline get() = when (NetworkStatusRepository.uiState.value.condition) {
        NetworkCondition.Online, NetworkCondition.ServersUnreachable -> false
        else -> true
    }

    fun detach() {
        job?.cancel()
        state.value = null
        waiting.value = emptyList()
        owner = null
    }

    fun clear() {
        if (owner == ProfileRepository.activeProfileId) DownloadsStorage.saveQueue(null)
        detach()
    }

    private fun publish(plan: BatchProgress) {
        if (owner != ProfileRepository.activeProfileId) throw CancellationException("Profile changed")
        state.value = plan
        DownloadsStorage.saveQueue(encodeQueue(listOf(plan) + waiting.value))
    }

    fun restore() {
        val profile = ProfileRepository.activeProfileId
        if (owner == profile) return
        detach()
        owner = profile
        DownloadsRepository.ensureLoaded()
        P2pSettingsRepository.ensureLoaded()
        val plans = decodeQueue(DownloadsStorage.loadQueue())
        waiting.value = plans.drop(1)
        plans.firstOrNull()?.let(::runPlan)
    }

    fun resumeInterrupted() {
        val profile = ProfileRepository.activeProfileId
        if (owner != profile || offline) return
        for (id in DownloadsRepository.interrupted.toList()) {
            val item = items.firstOrNull { it.id == id } ?: continue
            if (item.torrentSource != null && !P2pSettingsRepository.uiState.value.p2pEnabled) continue
            if (DownloadsRepository.interrupted.remove(id)) DownloadsRepository.resumeDownload(id)
        }
    }

    fun start(plan: BatchProgress): Boolean {
        restore()
        val active = state.value
        val existing = listOfNotNull(active) + waiting.value
        val reserved = items.filter { it.parentMetaId == plan.meta.id }.mapTo(mutableSetOf()) { it.episodeKey() }
        existing.filter { it.meta.id == plan.meta.id }.forEach { batch ->
            batch.episodes.drop(batch.cursor).mapTo(reserved) { it.episodeKey() }
        }
        val fresh = plan.episodes.filter { reserved.add(it.episodeKey()) }
        if (fresh.isEmpty()) return false
        val next = plan.copy(episodes = fresh)
        if (active?.running == true) {
            waiting.value += next
            publish(active)
        } else runPlan(next)
        return true
    }

    fun edit(plan: BatchProgress, video: MetaVideo, promote: Boolean) {
        val active = state.value ?: return
        if (owner != ProfileRepository.activeProfileId || !active.running) return
        if (plan === active) {
            publish(active.editPending(video, promote, true))
        } else {
            waiting.value = waiting.value.map {
                if (it === plan) it.editPending(video, promote, false) else it
            }.filter { it.running }
            publish(active)
        }
    }

    fun changeProvider(providerId: String?) {
        val plan = state.value ?: return
        if (!plan.running) return
        job?.cancel()
        runPlan(plan.copy(providerId = providerId, matches = null))
    }

    private fun runPlan(plan: BatchProgress) {
        publish(plan)
        job = scope.launch {
            var batch = plan
            while (batch.running) {
                ensureActive()
                val video = batch.current ?: break
                if (offline || !P2pSettingsRepository.uiState.value.p2pEnabled) {
                    delay(2_000)
                    continue
                }
                batch = try {
                    process(batch, video)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    batch.copy(errors = batch.errors + video.id)
                }
                ensureActive()
                batch = batch.copy(episodes = state.value?.episodes ?: batch.episodes,
                    cursor = batch.cursor + 1, matches = null, transferId = null, activeResolution = null)
                if (!batch.running && waiting.value.isNotEmpty()) {
                    batch = waiting.value.first()
                    waiting.value = waiting.value.drop(1)
                }
                publish(batch)
            }
        }
    }

    private suspend fun process(initial: BatchProgress, video: MetaVideo): BatchProgress {
        var batch = initial
        val meta = batch.meta
        fun current() = items.itemFor(meta.id, video)
        fun error() = batch.copy(errors = batch.errors + video.id)
        if (current() != null && batch.transferId == null) return batch
        val tried = mutableMapOf<TorrentFile, DebridStreamResolution>()
        var refreshes = 0
        var resumed = false
        var previous = -1L
        var idle = 0
        var retryAt = 75
        var sourceVideo = video
        while (true) {
            currentCoroutineContext().ensureActive()
            if (owner != ProfileRepository.activeProfileId) throw CancellationException("Profile changed")
            val item = current()
            if (item?.status == DownloadStatus.Completed) return batch
            if (item == null && batch.transferId != null) return error() // user removed the file
            if (offline || !P2pSettingsRepository.uiState.value.p2pEnabled) {
                idle = 0
                delay(2_000)
                continue
            }
            if (item != null) {
                if (item.id != batch.transferId) {
                    batch = batch.copy(transferId = item.id, matches = null, activeResolution = null)
                    batch = batch.copy(episodes = state.value?.episodes ?: batch.episodes)
                    publish(batch)
                    idle = 0
                }
                item.torrentFile()?.let { file ->
                    tried[file] = batch.activeResolution ?: batch.quality ?: DebridStreamResolution.UNKNOWN
                }
                if (item.shouldWait(DownloadTorrentStatsStore.queued.value, playingHash.value)) {
                    idle = 0
                    delay(1_000)
                    continue
                }
                if (item.status == DownloadStatus.Downloading) {
                    if (previous != item.downloadedBytes) idle = 0
                    previous = item.downloadedBytes
                    if (++idle == 45) NetworkStatusRepository.requestRefresh()
                    if (idle >= retryAt && tried.size >= MaxSourcesPerEpisode) {
                        DownloadsRepository.pauseDownload(item.id)
                        return error()
                    }
                    if (idle < retryAt || item.torrentSource == null) {
                        delay(1_000)
                        continue
                    }
                } else if (tried.size >= MaxSourcesPerEpisode || item.torrentSource == null) return error()
            }
            AddonRepository.initialize()
            withTimeoutOrNull(15_000) { AddonRepository.awaitManifestsLoaded() }
            if (AddonRepository.uiState.value.addons.any { it.enabled && it.manifest == null && !it.isRefreshing } &&
                batchProviders(meta.type, video.id).isEmpty()
            ) {
                AddonRepository.refreshAll()
                withTimeoutOrNull(15_000) {
                    AddonRepository.uiState.first { state -> state.addons.any { it.enabled && it.manifest != null } }
                }
            }
            val providers = batchProviders(meta.type, video.id)
            val used = items.usedFiles(meta.id) + tried.keys
            // Restore inline sources by ID instead of persisting add-on URLs or credentials.
            if (sourceVideo.streams.isEmpty() && video.id in batch.embeddedIds) {
                val refreshed = try {
                    withTimeoutOrNull(15_000) { MetaDetailsRepository.fetch(meta.type, meta.id) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    null
                }
                sourceVideo = refreshed?.videos?.firstOrNull { it.id == video.id } ?: video
            }
            val embedded = sourceVideo.inlineTorrents(used)
            val results = searchProviders(meta.type, video.id, providers, null, used,
                refresh = item != null || refreshes > 0) + embedded
            currentCoroutineContext().ensureActive()
            if (owner != ProfileRepository.activeProfileId) throw CancellationException("Profile changed")
            if (results.isNotEmpty() && results.all { it.failed }) {
                NetworkStatusRepository.requestRefresh(force = true)
                withTimeoutOrNull(4_000) {
                    NetworkStatusRepository.uiState.first { it.condition == NetworkCondition.NoInternet }
                }
            }
            if (offline || !P2pSettingsRepository.uiState.value.p2pEnabled) continue
            val latest = current()
            if (latest?.id != item?.id || latest?.status != item?.status ||
                latest?.downloadedBytes != item?.downloadedBytes || latest?.shouldWait(DownloadTorrentStatsStore.queued.value, playingHash.value) == true
            ) {
                if (item == null) return batch
                idle = 0
                continue
            }
            val enabled = batchProviders(meta.type, video.id).map { it.addonId }
            // Another transfer can claim a pack file while providers are responding.
            val occupied = items.usedFiles(meta.id) + tried.keys
            val eligible = results.filter { it.id in enabled || it in embedded }.map { provider ->
                provider.copy(streams = provider.streams.filter { stream ->
                    val file = stream.torrentFile() ?: return@filter false
                    occupied.none(file::conflicts)
                })
            }
            val winner = eligible.pickSource(batch.quality, batch.providerId, tried.values,
                item?.providerAddonId, playingHash.value)
            if (winner == null) {
                // One uncached retry for a transient outage, stale response or empty list.
                if (refreshes == 0) {
                    refreshes++
                    delay(2_000)
                    continue
                }
                if (item?.status == DownloadStatus.Failed && !resumed) {
                    resumed = true
                    DownloadsRepository.retryDownload(item.id)
                    idle = 0
                    continue
                }
                if (item?.status == DownloadStatus.Downloading) {
                    idle = 0
                    if (retryAt == 180) {
                        DownloadsRepository.pauseDownload(item.id)
                        return error()
                    }
                    retryAt = 180
                    continue
                }
                return if (item != null || results.any { it.failed }) error()
                else batch.copy(missing = batch.missing + video.id)
            }
            val result = DownloadsRepository.enqueueFromStream(
                meta.type, video.id, meta.id, meta.type, meta.name, meta.logo, meta.poster,
                meta.background, video.season, video.episode, video.title.takeIf { video.episode != null },
                video.thumbnail, winner.stream,
            )
            if (result == DownloadEnqueueResult.P2pDisabled) continue
            if (result != DownloadEnqueueResult.Started && result != DownloadEnqueueResult.Replaced) {
                val rejected = winner.stream.torrentFile() ?: return error()
                tried[rejected] = winner.resolution
                if (tried.size >= MaxSourcesPerEpisode) return error()
                continue
            }
            refreshes = 0
            resumed = false
            previous = -1L
            retryAt = 75
            idle = 0
            batch = batch.copy(episodes = state.value?.episodes ?: batch.episodes, matches = winner.matches,
                transferId = current()?.id ?: return error(), activeResolution = winner.resolution)
            publish(batch)
        }
    }
}
