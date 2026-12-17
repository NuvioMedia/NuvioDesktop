package com.nuvio.app.features.player

internal const val MinPlaybackSpeed = 0.25f
internal const val MaxPlaybackSpeed = 4f

internal val PlaybackSpeedCycle = listOf(1f, 1.25f, 1.5f, 2f, 2.5f, 3f, 4f)

internal fun clampPlaybackSpeed(speed: Float): Float =
    if (speed.isNaN()) 1f else speed.coerceIn(MinPlaybackSpeed, MaxPlaybackSpeed)

internal fun nextPlaybackSpeed(current: Float): Float {
    val normalized = clampPlaybackSpeed(current)
    return PlaybackSpeedCycle.firstOrNull { it > normalized + 0.01f } ?: PlaybackSpeedCycle.first()
}
