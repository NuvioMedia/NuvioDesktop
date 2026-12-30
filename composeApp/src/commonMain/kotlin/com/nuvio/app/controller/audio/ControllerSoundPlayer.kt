/*
 * Ported from NuvioDeck (https://github.com/kllakm/NuvioDeck), GPLv3.
 */
package com.nuvio.app.controller.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal expect object ControllerSoundSettingsPlatform {
    val isSupported: Boolean
}

internal expect object ControllerSoundSettingsStorage {
    fun loadEnabled(): Boolean?
    fun saveEnabled(enabled: Boolean)
}

/** User preference for controller navigation sounds. */
object ControllerSoundSettings {
    val isSupported: Boolean
        get() = ControllerSoundSettingsPlatform.isSupported

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        hasLoaded = true
        _enabled.value = ControllerSoundSettingsStorage.loadEnabled() ?: true
    }

    fun isEnabled(): Boolean {
        ensureLoaded()
        return _enabled.value
    }

    fun setEnabled(value: Boolean) {
        ensureLoaded()
        if (_enabled.value == value) return
        _enabled.value = value
        ControllerSoundSettingsStorage.saveEnabled(value)
    }
}

/**
 * Navigation feedback sounds.
 *
 * [backend] stays null on platforms without audio support (or when audio initialisation fails),
 * which keeps every call a no-op there.
 */
object ControllerSoundPlayer {
    interface Backend {
        fun playNavigate()
        fun playSelect()
        fun playBack()
    }

    @Volatile
    var backend: Backend? = null

    fun playNavigate() {
        backend?.playNavigate()
    }

    fun playSelect() {
        backend?.playSelect()
    }

    fun playBack() {
        backend?.playBack()
    }
}
