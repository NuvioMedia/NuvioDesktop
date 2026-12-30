package com.nuvio.app.controller.audio

import com.nuvio.app.core.storage.DesktopStorage

internal actual object ControllerSoundSettingsPlatform {
    actual val isSupported: Boolean = true
}

internal actual object ControllerSoundSettingsStorage {
    private const val enabledKey = "enabled"
    private val store = DesktopStorage.store("nuvio_controller_sound")

    actual fun loadEnabled(): Boolean? =
        if (store.contains(enabledKey)) store.getBoolean(enabledKey) else null

    actual fun saveEnabled(enabled: Boolean) {
        store.putBoolean(enabledKey, enabled)
    }
}
