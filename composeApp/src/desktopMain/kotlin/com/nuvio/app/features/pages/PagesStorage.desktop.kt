package com.nuvio.app.features.pages

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object PagesStorage {
    private val store = DesktopStorage.store("nuvio_pages_settings")

    actual fun loadPayload(): String? =
        store.getString(ProfileScopedKey.of("pages_settings"))

    actual fun savePayload(payload: String) {
        store.putString(ProfileScopedKey.of("pages_settings"), payload)
    }
}
