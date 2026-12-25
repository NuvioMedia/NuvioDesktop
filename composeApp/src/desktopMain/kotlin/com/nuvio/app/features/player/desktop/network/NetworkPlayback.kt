package com.nuvio.app.features.player.desktop.network

import java.io.Closeable

/**
 * One attempt at one Windows native playback. Returning null from prepare()
 * preserves the original libmpv source and headers. A failure once the local
 * stream is in use instead asks the controller to reopen the native path.
 */
internal class NetworkPlayback(
    private val source: NetworkSource?,
    private val options: NetworkOptions,
    private val memory: StreamMemory,
    private val owner: () -> Boolean,
    private val newCalls: (Int) -> NetworkCalls,
    private val onFailed: () -> Unit,
) : Closeable {
    private val lock = Any()
    private var probe: NetworkCalls? = null
    private var relay: ParallelRelay? = null
    private var played: PlayedStream? = null
    private var closed = false

    val usingRelay: Boolean get() = synchronized(lock) { relay != null }
    val sessionValid: Boolean get() = owner()

    /** Called only by the native-create worker, never on the event dispatch thread. */
    fun prepare(): String? {
        if (source == null || !options.active || !owner()) return null
        return try {
            val calls = synchronized(lock) {
                if (closed) return null
                newCalls(3_000).also { probe = it }
            }
            val resource = calls.use { it.probe(source) }
            val prepared = ParallelRelay(resource, options, { newCalls(8_000) }, owner, onFailed)
            synchronized(lock) {
                if (!closed && owner()) {
                    relay = prepared
                    return prepared.uri
                }
            }
            prepared.close()
            null
        } catch (_: Exception) {
            // Unsupported representation, timeout, proxy, bind failure or cancellation.
            // Never log a networking exception: client messages can include a signed URI.
            null
        } finally {
            synchronized(lock) { probe = null }
        }
    }

    /** Only an actual loaded video frame may replace the last-played target. */
    fun onFrame(durationMs: Long) {
        synchronized(lock) {
            if (closed) return
            if (source != null && (played == null || played?.durationMs == null && durationMs > 0L)) {
                played = PlayedStream(source, durationMs.takeIf { it > 0 })
            }
            memory.remember(played, owner)
        }
    }

    override fun close() {
        val (pending, active) = synchronized(lock) {
            if (closed) return
            closed = true
            played = null
            (probe to relay).also {
                probe = null
                relay = null
            }
        }
        pending?.close()
        active?.close()
    }

    companion object {
        fun desktop(source: NetworkSource?, bypass: Boolean, onFailed: () -> Unit) = NetworkPlayback(
            source,
            if (source == null || bypass) NetworkOptions()
            else runCatching { DesktopNetworkSettings.load() }.getOrDefault(NetworkOptions()),
            LastPlayedStream.memory,
            LastPlayedStream.captureSession(),
            { timeout -> NetworkCalls(timeoutMs = timeout) },
            onFailed,
        )
    }
}
