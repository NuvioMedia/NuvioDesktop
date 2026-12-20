package com.nuvio.app.controller

import com.nuvio.app.core.storage.DesktopStorage

private val store = DesktopStorage.store("nuvio_controller_input")

@Volatile
internal actual var controllerInputEnabled: Boolean = store.getBoolean("enabled") ?: true
    set(value) {
        field = value
        store.putBoolean("enabled", value)
    }
