package com.nuvio.app.features.calendar

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object CalendarStorage {
    private const val payloadKey = "calendar_payload"
    private const val viewModeKey = "calendar_view_mode"
    private val store = DesktopStorage.store("nuvio_calendar")

    actual fun loadPayload(profileId: Int): String? =
        store.getString(ProfileScopedKey.of(payloadKey, profileId))

    actual fun savePayload(profileId: Int, payload: String) {
        store.putString(ProfileScopedKey.of(payloadKey, profileId), payload)
    }

    actual fun loadViewMode(): String? =
        store.getString(ProfileScopedKey.of(viewModeKey))

    actual fun saveViewMode(value: String) {
        store.putString(ProfileScopedKey.of(viewModeKey), value)
    }
}
