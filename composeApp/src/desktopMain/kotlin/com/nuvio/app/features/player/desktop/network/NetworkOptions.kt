package com.nuvio.app.features.player.desktop.network

import kotlinx.serialization.Serializable

/**
 * Local-only preferences. 'extended' unlocks TV's high connection counts without
 * borrowing the Android-native ExoPlayer memory controls. Each range is streamed
 * in fixed-size pages: even the largest choice is NOT allocated per connection.
 */
@Serializable
internal data class NetworkOptions(
    val custom: Boolean = false,
    val parallel: Boolean = false,
    val connections: Int = 2,
    val chunkKiB: Int = 16 * 1024,
    val extended: Boolean = false,
) {
    val active: Boolean get() = custom && parallel
    val maxConnections: Int get() = if (extended) 16 else 4

    fun normalized() = copy(
        connections = connections.coerceIn(2, maxConnections),
        chunkKiB = chunkKiB.takeIf { it in chunksKiB } ?: 16 * 1024,
    )

    companion object {
        val chunksKiB = listOf(256, 512, 1024, 2048, 4096, 8192, 16384, 24576, 32768, 49152, 65536, 98304, 131072)
    }
}

internal enum class SpeedStage { LATENCY, DOWNLOAD, BASELINE, PARALLEL, DONE, NO_STREAM, UNSUPPORTED, FAILED }

internal data class SpeedSample(
    val connections: Int,
    val chunkKiB: Int?,
    val mbps: Double?,
)

internal enum class GeneralSpeedFailureKind { HTTP_STATUS, TIMEOUT, INVALID_RESPONSE }

internal data class GeneralSpeedFailure(val kind: GeneralSpeedFailureKind, val httpStatus: Int? = null)

internal data class SpeedReport(
    val stage: SpeedStage,
    val latencyMs: Double? = null,
    val downloadMbps: Double? = null,
    val averageBitrateMbps: Double? = null,
    val samples: List<SpeedSample> = emptyList(),
    val testingConnections: Int? = null,
) {
    // Terminal general reports set this once before publishing. Retain the
    // existing constructor/copy contract used by stream diagnostics.
    var generalFailure: GeneralSpeedFailure? = null
        internal set

    companion object {
        val parallelConnections = listOf(1, 4, 8, 16)
        const val chunkKiB = 16 * 1024
    }
}
