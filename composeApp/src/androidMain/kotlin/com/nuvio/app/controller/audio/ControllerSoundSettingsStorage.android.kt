package com.nuvio.app.controller.audio

internal actual object ControllerSoundSettingsPlatform {
    actual val isSupported: Boolean = false
}

internal actual object ControllerSoundSettingsStorage {
    actual fun loadEnabled(): Boolean? = null
    actual fun saveEnabled(enabled: Boolean) = Unit
}
