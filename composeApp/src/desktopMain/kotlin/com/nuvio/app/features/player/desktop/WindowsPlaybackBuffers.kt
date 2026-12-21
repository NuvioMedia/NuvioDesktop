package com.nuvio.app.features.player.desktop

import com.nuvio.app.core.storage.DesktopStorage

internal enum class WindowsBufferMode { DEFAULT, AUTOMATIC, CUSTOM }

/** Windows mpv packet-cache limits and optional time bounds; zero keeps mpv defaults. */
internal data class WindowsPlaybackBuffers(
    val forwardMiB: Int = 150,
    val backMiB: Int = 50,
    val maxAheadSeconds: Int = 0,
    val minAheadSeconds: Int = 0,
    val autoForward: Boolean = false,
    val manualForwardBytes: Long? = null,
    val manualBackBytes: Long? = null,
    private val explicitMode: WindowsBufferMode? = null,
) {
    init {
        require(forwardMiB in forwardOptions && backMiB in backOptions)
        require(manualForwardBytes == null || isValidForwardBytes(manualForwardBytes))
        require(manualBackBytes == null || manualBackBytes in BACK_BYTES_PRESETS)
        require(maxAheadSeconds in 0..MAX_AHEAD_SECONDS)
        require(minAheadSeconds in 0..MAX_MIN_SECONDS)
        require(maxAheadSeconds == 0 || minAheadSeconds <= maxAheadSeconds)
    }

    val requestedForwardBytes: Long get() = manualForwardBytes ?: forwardMiB.toLong() * 1_048_576L
    val requestedBackBytes: Long get() = manualBackBytes ?: backMiB.toLong() * 1_048_576L

    val mode: WindowsBufferMode get() = explicitMode ?: when {
        autoForward -> WindowsBufferMode.AUTOMATIC
        this == defaults -> WindowsBufferMode.DEFAULT
        else -> WindowsBufferMode.CUSTOM
    }

    /** Keep slider choices while switching modes. Default bypasses all of them. */
    fun withMode(mode: WindowsBufferMode): WindowsPlaybackBuffers =
        if (mode == this.mode) this else copy(
            autoForward = mode == WindowsBufferMode.AUTOMATIC,
            explicitMode = mode,
        )

    /** Lowering max stops at the min; raising min can raise an explicit max. */
    fun withMaxAheadSeconds(requested: Int): WindowsPlaybackBuffers {
        val next = requested.coerceIn(windowsAheadSecondsRange)
        return copy(maxAheadSeconds = maxOf(next, minAheadSeconds))
    }

    fun withMinAheadSeconds(requested: Int): WindowsPlaybackBuffers {
        val next = requested.coerceIn(windowsAheadSecondsRange)
        return copy(minAheadSeconds = next, maxAheadSeconds = maxOf(maxAheadSeconds, next))
    }

    internal fun stored(): String? {
        if (this == defaults) return null
        val version = if (explicitMode == null) "v3" else "v4"
        val modeField = explicitMode?.name ?: if (autoForward) "1" else "0"
        return "$version:$forwardMiB:$backMiB:$maxAheadSeconds:$minAheadSeconds:$modeField:${manualForwardBytes ?: ""}:${manualBackBytes ?: ""}"
    }

    companion object {
        const val MAX_AHEAD_SECONDS = 1200
        const val MAX_MIN_SECONDS = MAX_AHEAD_SECONDS
        const val FORWARD_BYTE_STEP = 25_000_000L
        const val MAX_FORWARD_BYTES = 64_000_000_000L
        val BACK_BYTES_PRESETS = listOf(0L, 25_000_000L, 50_000_000L, 100_000_000L, 150_000_000L, 200_000_000L, 250_000_000L)
        fun isValidForwardBytes(bytes: Long) =
            bytes in FORWARD_BYTE_STEP..MAX_FORWARD_BYTES && bytes % FORWARD_BYTE_STEP == 0L
        val forwardOptions: List<Int> = listOf(50, 100, 150, 175, 250, 375, 500, 750, 900, 1000, 1024)
        val backOptions: List<Int> = listOf(0, 25, 50, 100, 150, 200, 256)
        val defaults = WindowsPlaybackBuffers()

        internal fun fromStored(value: String?): WindowsPlaybackBuffers {
            val parts = value?.split(':', limit = 9) ?: return defaults
            val v2 = parts.size == 6 && parts[0] == "v2"
            val hasBytes = parts.size == 8 && parts[0] in listOf("v3", "v4")
            val explicitMode = if (hasBytes && parts[0] == "v4") {
                WindowsBufferMode.entries.firstOrNull { it.name == parts[5] } ?: return defaults
            } else null
            if (!v2 && !hasBytes && parts.size != 2) return defaults
            val offset = if (v2 || hasBytes) 1 else 0
            val forward = parts[offset].toIntOrNull()?.takeIf(forwardOptions::contains) ?: defaults.forwardMiB
            val back = parts[offset + 1].toIntOrNull()?.takeIf(backOptions::contains) ?: defaults.backMiB
            if (!v2 && !hasBytes) return WindowsPlaybackBuffers(forward, back)
            val maxSeconds = parts[3].toIntOrNull()?.takeIf { it in 0..MAX_AHEAD_SECONDS } ?: 0
            val minSeconds = parts[4].toIntOrNull()?.takeIf { it in 0..MAX_MIN_SECONDS } ?: 0
            return WindowsPlaybackBuffers(
                forward, back, maxSeconds,
                if (maxSeconds == 0) minSeconds else minSeconds.coerceAtMost(maxSeconds),
                explicitMode == WindowsBufferMode.AUTOMATIC || parts[5] == "1",
                if (hasBytes) parts[6].toLongOrNull()?.takeIf(::isValidForwardBytes) else null,
                if (hasBytes) parts[7].toLongOrNull()?.takeIf { it in BACK_BYTES_PRESETS } else null,
                explicitMode,
            )
        }
    }
}

/** Shared, immutable slider scale. Zero represents automatic/default. */
internal val windowsAheadSecondsRange = 0..WindowsPlaybackBuffers.MAX_AHEAD_SECONDS

/** Local-only. Never import or sync Android ExoPlayer preferences into this cache policy. */
internal class WindowsPlaybackBufferPreferences(private val store: DesktopStorage.Store) {
    fun load(): WindowsPlaybackBuffers =
        WindowsPlaybackBuffers.fromStored(store.getString("limits_v4") ?: store.getString("limits_v3") ?: store.getString("limits_v2") ?: store.getString("limits_mib"))

    fun save(buffers: WindowsPlaybackBuffers) {
        // A newer record (including reset) wins over legacy keys.
        store.putString("limits_v4", buffers.stored() ?: "v3:150:50:0:0:0::")
    }

    companion object {
        fun local() = WindowsPlaybackBufferPreferences(DesktopStorage.store("nuvio_windows_playback_buffers"))
    }
}
