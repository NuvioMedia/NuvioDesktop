package com.nuvio.app.features.player

internal class FractionResumeHold(var fraction: Float?) {
    var seekIssued: Boolean = false
    val isHolding: Boolean get() = fraction != null
}

internal fun PlayerPlaybackSnapshot.withFractionResumeHold(hold: FractionResumeHold): PlayerPlaybackSnapshot =
    if (hold.isHolding) copy(isLoading = true) else this
