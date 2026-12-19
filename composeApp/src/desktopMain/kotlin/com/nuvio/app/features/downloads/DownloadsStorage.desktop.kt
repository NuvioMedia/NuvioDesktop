package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object DownloadsStorage {
    private val store = DesktopStorage.store("nuvio_downloads")

    actual fun loadPayload(): String? =
        store.getString(ProfileScopedKey.of("downloads"))

    actual fun savePayload(payload: String) {
        store.putString(ProfileScopedKey.of("downloads"), payload)
    }

    actual fun loadQueue(): String? = store.getString(ProfileScopedKey.of("episode_queue_v1"))
    actual fun saveQueue(payload: String?) = store.putString(ProfileScopedKey.of("episode_queue_v1"), payload)
    actual fun freeBytes(): Long = DesktopStorage.rootDir.toFile().usableSpace
    actual fun loadLimit(): Int = store.getInt("transfer_limit_kib") ?: 0
    actual fun saveLimit(value: Int) = store.putInt("transfer_limit_kib", value)
}
