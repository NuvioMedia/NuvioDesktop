package com.nuvio.app.features.player.desktop.network

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One local, atomic snapshot per profile. No synced settings, test results or stream data. */
internal object DesktopNetworkSettings {
    private val json = Json { ignoreUnknownKeys = true }
    private val store get() = DesktopStorage.store("nuvio_desktop_network")
    private val key get() = ProfileScopedKey.of("playback")

    fun load(): NetworkOptions {
        val saved = store.getString(key) ?: return NetworkOptions()
        return runCatching { json.decodeFromString<NetworkOptions>(saved).normalized() }
            .getOrDefault(NetworkOptions())
    }

    fun save(options: NetworkOptions) {
        store.putString(key, json.encodeToString(options.normalized()))
    }
}
