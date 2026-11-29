package com.nuvio.app.features.audiosync

import java.util.Locale
import kotlin.concurrent.thread

internal actual fun ensureAudioSyncInitialized() = Unit

internal actual fun startAudioSyncThread(name: String, body: () -> Unit) {
    thread(name = name, isDaemon = true, block = body)
}

internal actual fun audioSyncIso3Language(value: String, code: String): String? =
    runCatching { Locale.forLanguageTag(code).isO3Language }.getOrNull()?.takeIf { it.isNotEmpty() }
        ?: code.takeIf { it.length == 3 }
