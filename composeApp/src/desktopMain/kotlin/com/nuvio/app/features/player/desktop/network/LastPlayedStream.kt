package com.nuvio.app.features.player.desktop.network

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.features.profiles.ProfileRepository
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** No generated toString(), serialization, disk storage or logs for playback credentials. */
internal class PlayedStream(val source: NetworkSource, val durationMs: Long?)

internal class StreamMemory(
    private val now: () -> Long = System::nanoTime,
    private val lifetimeNs: Long = TimeUnit.MINUTES.toNanos(30),
) {
    private var last: PlayedStream? = null
    private var owner: (() -> Boolean)? = null
    private var touched = 0L
    private var cleanup: ScheduledFuture<*>? = null

    @Synchronized
    fun remember(stream: PlayedStream?, stillCurrent: () -> Boolean) {
        if (!stillCurrent()) return
        val currentTime = now()
        if (last === stream && currentTime - touched < lifetimeNs / 30) return
        clear()
        if (stream == null) return
        last = stream
        owner = stillCurrent
        touched = currentTime
        // Discard secrets even when the network page is never opened again.
        cleanup = timer.schedule({ current() }, lifetimeNs, TimeUnit.NANOSECONDS)
    }

    @Synchronized
    fun current(): PlayedStream? {
        if (last != null && (owner?.invoke() != true || now() - touched >= lifetimeNs)) clear()
        return last
    }

    @Synchronized
    fun clear() {
        cleanup?.cancel(false)
        cleanup = null
        last = null
        owner = null
    }

    companion object {
        private val timer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "nuvio-network-expiry").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}

internal object LastPlayedStream {
    val memory = StreamMemory()
    fun current(): PlayedStream? = memory.current()

    // Compare the exact sign-in session as well as profile. Never reuse a test URL
    // after logout/login, even for the same user or a reused profile index.
    fun captureSession(): () -> Boolean {
        val auth = AuthRepository.state.value as? AuthState.Authenticated ?: return { false }
        val profile = ProfileRepository.state.value.activeProfile?.id
        val index = ProfileRepository.activeProfileId
        return {
            AuthRepository.state.value === auth &&
                ProfileRepository.state.value.activeProfile?.id == profile &&
                ProfileRepository.activeProfileId == index
        }
    }
}
