package com.nuvio.app.features.following

import co.touchlab.kermit.Logger
import com.nuvio.app.features.details.PersonDetail
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.library.LibraryClock
import com.nuvio.app.features.tmdb.TmdbMetadataService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * People you follow (actors, directors, writers from TMDB), per profile, and what they've released in the last year
 * for Home's "New from people you follow" row.
 */
object FollowingRepository {
    private val log = Logger.withTag("FollowingRepository")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }

    private val _follows = MutableStateFlow<List<FollowedPerson>>(emptyList())
    /** Who you follow, most recently followed first. */
    val follows: StateFlow<List<FollowedPerson>> = _follows.asStateFlow()

    private val _newTitles = MutableStateFlow<List<MetaPreview>>(emptyList())
    /** What the people you follow released in the last year, newest first. */
    val newTitles: StateFlow<List<MetaPreview>> = _newTitles.asStateFlow()

    private var hasLoaded = false
    private var refreshJob: Job? = null
    private var lastRefreshKey: String? = null
    private var lastRefreshAt = 0L

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    fun onProfileChanged() {
        resetNewTitles()
        loadFromDisk()
    }

    fun clearLocalState() {
        hasLoaded = false
        _follows.value = emptyList()
        resetNewTitles()
    }

    fun isFollowing(follows: List<FollowedPerson>, tmdbId: Int): Boolean = follows.any { it.tmdbId == tmdbId }

    fun setFollowing(person: PersonDetail, following: Boolean) {
        ensureLoaded()
        val followed = FollowedPerson(
            tmdbId = person.tmdbId,
            name = person.name,
            photo = person.profilePhoto,
            knownFor = person.knownFor,
            followedAt = LibraryClock.nowEpochMs(),
        )
        update(followsWith(_follows.value, followed, following))
    }

    fun unfollow(tmdbId: Int) {
        ensureLoaded()
        update(_follows.value.filter { it.tmdbId != tmdbId })
    }

    /** Takes who you follow from synced settings; null keeps the follows on this device (see [followsAfterSync]). */
    fun applySynced(synced: List<FollowedPerson>?) {
        ensureLoaded()
        val next = followsAfterSync(_follows.value, synced)
        if (next != _follows.value) update(next)
    }

    /**
     * Asks TMDB for the titles of the [MAX_PEOPLE] most recently followed people, a few at a time, unless the same
     * people were asked about within [REFRESH_INTERVAL_MS].
     */
    fun refreshNewTitles(force: Boolean = false) {
        ensureLoaded()
        val people = _follows.value.take(MAX_PEOPLE)
        val key = people.joinToString(",") { it.tmdbId.toString() }
        val now = LibraryClock.nowEpochMs()
        if (!force && key == lastRefreshKey && now - lastRefreshAt < REFRESH_INTERVAL_MS) return
        lastRefreshKey = key
        lastRefreshAt = now
        refreshJob?.cancel()
        if (people.isEmpty()) {
            _newTitles.value = emptyList()
            return
        }
        refreshJob = scope.launch {
            val since = isoDate(now - YEAR_MS)
            val today = isoDate(now)
            val permits = Semaphore(PARALLEL_REQUESTS)
            val lists = people.map { person ->
                async {
                    permits.withPermit {
                        val detail = try {
                            TmdbMetadataService.fetchPersonDetail(person.tmdbId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log.w(e) { "Couldn't load titles for person ${person.tmdbId}" }
                            null
                        }
                        (detail?.movieCredits.orEmpty() + detail?.tvCredits.orEmpty())
                            .filter { isReleasedBetween(it.rawReleaseDate, since, today) }
                    }
                }
            }.awaitAll()
            _newTitles.value = mergeNewTitles(lists, MAX_NEW_TITLES)
        }
    }

    private fun update(next: List<FollowedPerson>) {
        _follows.value = next
        FollowingStorage.savePayload(json.encodeToString(next))
        refreshNewTitles(force = true)
    }

    private fun loadFromDisk() {
        hasLoaded = true
        _follows.value = decodeFollows(FollowingStorage.loadPayload())
    }

    private fun decodeFollows(payload: String?): List<FollowedPerson> {
        if (payload.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<FollowedPerson>>(payload) }
            .onFailure { log.w(it) { "Couldn't read followed people" } }
            .getOrDefault(emptyList())
    }

    private fun resetNewTitles() {
        refreshJob?.cancel()
        refreshJob = null
        lastRefreshKey = null
        lastRefreshAt = 0L
        _newTitles.value = emptyList()
    }

    private const val MAX_PEOPLE = 24
    private const val PARALLEL_REQUESTS = 3
    private const val MAX_NEW_TITLES = 40
    private const val REFRESH_INTERVAL_MS = 6 * 3_600_000L
    private const val YEAR_MS = 365 * 86_400_000L
}
