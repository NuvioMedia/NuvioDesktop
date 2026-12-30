package com.nuvio.app.features.player

internal data class ExternalPlaybackSample(
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    val ended: Boolean = false,
)

internal interface PlaybackMonitor : AutoCloseable {
    fun configure(builder: ProcessBuilder)
    suspend fun observe(process: Process, onSample: (ExternalPlaybackSample) -> Unit)
}
