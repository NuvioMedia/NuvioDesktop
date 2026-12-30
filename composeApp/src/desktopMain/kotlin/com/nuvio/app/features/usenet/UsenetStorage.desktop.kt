package com.nuvio.app.features.usenet

import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.serialization.json.Json

/**
 * Profile-local sources, kept in the app's data directory like the desktop's other credentials.
 * They are never part of profile or cloud sync.
 */
internal class DesktopUsenetSourceStorage {
    private val store = DesktopStorage.store("nuvio_usenet_sources")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    // Screens read the sources on the main thread: each profile is decoded once, every later read is this copy.
    private val decoded = HashMap<Int, UsenetSourceConfiguration>()

    @Synchronized
    fun read(profileId: Int): UsenetSourceConfiguration {
        decoded[profileId]?.let { return it }
        val stored = store.getString(key(profileId)) ?: return UsenetSourceConfiguration()
        // Sources that cannot be read throw: they must not be silently replaced by empty ones.
        return json.decodeFromString(UsenetSourceConfiguration.serializer(), stored).also { decoded[profileId] = it }
    }

    @Synchronized
    fun update(profileId: Int, value: UsenetSourceConfiguration) {
        value.validate()
        store.putString(key(profileId), json.encodeToString(UsenetSourceConfiguration.serializer(), value))
        decoded[profileId] = value
    }

    @Synchronized
    fun removeProfile(profileId: Int) {
        // Dropped first: a failed write must not leave removed credentials readable.
        decoded.remove(profileId)
        store.remove(key(profileId))
    }

    @Synchronized
    fun clear() {
        decoded.clear()
        store.clear()
    }

    private fun key(profileId: Int) = "profile_$profileId"
}

/** Device-local engine tuning, shared by profiles; never holds credentials or NZB URLs. */
internal class DesktopUsenetEngineSettingsStorage {
    private val store = DesktopStorage.store("nuvio_usenet_performance")
    private val json = Json { ignoreUnknownKeys = true }

    fun read(): UsenetConfiguration = store.getString(KEY)
        ?.let { runCatching { json.decodeFromString(UsenetConfiguration.serializer(), it) }.getOrNull() }
        ?.sanitized()
        ?: UsenetConfiguration()

    fun update(value: UsenetConfiguration) {
        store.putString(KEY, json.encodeToString(UsenetConfiguration.serializer(), value.sanitized()))
    }

    private companion object { const val KEY = "configuration" }
}

/** Holds no credentials and is shared by profiles; only an account reset clears it. */
internal class DesktopNewznabStateStorage : NewznabStateStorage {
    private val store = DesktopStorage.store("nuvio_usenet_indexer_state")

    override fun load(): String? = store.getString(KEY)
    override fun save(value: String) = store.putString(KEY, value)
    @Volatile override var generation = 0
        private set

    fun clear() {
        store.clear()
        generation += 1
    }

    private companion object { const val KEY = "indexers" }
}

/** Holds no credentials and is shared by profiles; only an account reset clears it. */
internal class DesktopUnplayableReleaseStorage : UnplayableReleaseStorage {
    private val store = DesktopStorage.store("nuvio_usenet_unplayable_releases")

    override fun load(): String? = store.getString(KEY)
    override fun save(value: String) = store.putString(KEY, value)
    @Volatile override var generation = 0
        private set

    fun clear() {
        store.clear()
        generation += 1
    }

    private companion object { const val KEY = "releases" }
}

internal class DesktopUsenetStatsStorage : UsenetStatsStorage {
    private val store = DesktopStorage.store("nuvio_usenet_source_stats")

    override fun load(): String? = store.getString(KEY)
    override fun save(value: String) = store.putString(KEY, value)
    override fun clear() = store.remove(KEY)
    override fun loadPreference(name: String): String? = store.getString(name)
    override fun savePreference(name: String, value: String) = store.putString(name, value)
    @Volatile override var generation = 0
        private set

    /** An account reset: the counts and the chosen filters go. They hold no credential and are shared by profiles. */
    fun clearAll() {
        store.clear()
        generation += 1
    }

    private companion object { const val KEY = "stats" }
}

/** One store of the app's data directory. */
internal class DesktopUsenetPreferences(name: String) : UsenetPreferences {
    private val store = DesktopStorage.store(name)

    override fun getString(key: String): String? = store.getString(key)
    override fun putString(key: String, value: String) = store.putString(key, value)
    override fun remove(key: String) = store.remove(key)
}
