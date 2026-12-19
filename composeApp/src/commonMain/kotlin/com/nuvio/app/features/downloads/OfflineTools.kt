package com.nuvio.app.features.downloads

import com.nuvio.app.features.debrid.DebridStreamMetadata
import com.nuvio.app.features.debrid.DebridStreamPreferences
import com.nuvio.app.features.debrid.DebridStreamResolution
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource

// Leave room to persist the queue, including when the server has no Content-Length.
internal fun insufficientSpace(free: Long, total: Long?, received: Long): Boolean {
    val reserve = 64L * 1024 * 1024
    val pending = ((total ?: 0L) - received.coerceAtLeast(0L)).coerceAtLeast(0L)
    return free >= 0 && free - reserve < pending
}

internal const val InsufficientStorage = "insufficient_storage"

// One shared clock for all desktop downloads. Playback never passes through it.
internal object DownloadRate {
    val limit = MutableStateFlow(DownloadsStorage.loadLimit().coerceIn(0, 20480))
    private val mutex = Mutex()
    private val clock = TimeSource.Monotonic.markNow()
    private var next = 0L

    fun set(value: Int) {
        require(value in 0..20480)
        DownloadsStorage.saveLimit(value)
        limit.value = value
    }

    suspend fun consume(bytes: Int) {
        if (limit.value == 0) return
        mutex.withLock {
            val rate = limit.value
            if (rate == 0) return
            val now = clock.elapsedNow().inWholeNanoseconds
            next = maxOf(now, next) + transferNanos(bytes, rate)
            if (next - now >= 15_000_000L) delay((next - now) / 1_000_000L)
        }
    }
}

internal fun transferNanos(bytes: Int, kib: Int): Long =
    if (kib <= 0) 0 else bytes.toLong() * 1_000_000_000L / (kib * 1024L)

private val peersPattern = Regex("""(?:👤|🌱|seeders?\s*[:=]?|seeds?\s*[:=]?|\bS:)\s*(\d+)""", RegexOption.IGNORE_CASE)
private val sizePattern = Regex("""(\d+(?:\.\d+)?)\s*([GM])i?B\b""", RegexOption.IGNORE_CASE)
private val factsPreferences = DebridStreamPreferences()
internal fun StreamItem.estimatedSize(): Long? {
    DebridStreamMetadata.facts(this, factsPreferences).size?.takeIf { it > 0 }?.let { return it }
    val match = sizePattern.find("$title $description $name") ?: return null
    val unit = if (match.groupValues[2].equals("G", true)) 1073741824L else 1048576L
    return (match.groupValues[1].toDouble() * unit).toLong().takeIf { it > 0 }
}

internal fun StreamItem.seeders(): Int? =
    peersPattern.find("$title $description $name")?.groupValues?.get(1)?.toIntOrNull()

internal fun List<StreamItem>.ranked() = sortedWith(
    compareByDescending<StreamItem> { it.seeders() ?: 1 }
        .thenByDescending { it.p2pFileIdx != null }
        .thenBy { it.estimatedSize() ?: Long.MAX_VALUE },
)

@Serializable
internal data class SavedEpisode(
    val id: String, val title: String, val season: Int?, val episode: Int?, val thumbnail: String?,
) {
    fun video() = MetaVideo(id, title, season = season, episode = episode, thumbnail = thumbnail)
}

@Serializable
internal data class SavedBatch(
    val id: String, val type: String, val name: String, val poster: String?, val logo: String?,
    val background: String?, val episodes: List<SavedEpisode>, val quality: String,
    val providerId: String?, val cursor: Int, val transferId: String?,
    val missing: Set<String>, val errors: Set<String>,
    val activeResolution: String? = null,
    val embeddedIds: Set<String> = emptySet(),
) {
    fun restore(): BatchProgress {
        val videos = episodes.map { it.video() }
        require(cursor in videos.indices && id.isNotBlank())
        val standalone = videos.size == 1 && videos.first().season == null && videos.first().episode == null &&
            !type.equals("series", ignoreCase = true)
        require(videos.all { it.id.isNotBlank() && (standalone || ((it.episode ?: 0) > 0 && (it.season ?: -1) >= 0)) })
        require(videos.distinctBy { it.id }.size == videos.size)
        return BatchProgress(
            MetaDetails(id, type, name, poster = poster, logo = logo, background = background, videos = videos),
            videos, quality.takeUnless { it == "AUTO" }?.let { DebridStreamResolution.valueOf(it) },
            providerId, cursor, missing, errors, transferId = transferId,
            activeResolution = activeResolution?.let { DebridStreamResolution.valueOf(it) },
            embeddedIds = embeddedIds,
        )
    }
}

internal fun encodeQueue(plans: List<BatchProgress>): String? {
    val pending = plans.filter { it.running }
    if (pending.isEmpty()) return null
    return Json.encodeToString(pending.map { plan ->
        val meta = plan.meta
        SavedBatch(meta.id, meta.type, meta.name, meta.poster, meta.logo, meta.background,
            plan.episodes.map { SavedEpisode(it.id, it.title, it.season, it.episode, it.thumbnail) },
            plan.quality?.name ?: "AUTO", plan.providerId, plan.cursor, plan.transferId, plan.missing, plan.errors,
            plan.activeResolution?.name, plan.embeddedIds)
    })
}

private val queueJson = Json { ignoreUnknownKeys = true }

internal fun decodeQueue(raw: String?): List<BatchProgress> {
    if (raw.isNullOrBlank()) return emptyList()
    val entries = runCatching { queueJson.parseToJsonElement(raw) as kotlinx.serialization.json.JsonArray }
        .getOrNull() ?: return emptyList()
    return entries.mapNotNull { element ->
        runCatching { queueJson.decodeFromJsonElement(SavedBatch.serializer(), element).restore() }.getOrNull()
    }
}
