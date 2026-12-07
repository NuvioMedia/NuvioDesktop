package com.nuvio.app.features.player

import com.nuvio.app.features.player.skip.NextEpisodeThresholdMode
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.player.skip.SkipInterval
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerNextEpisodeRulesTest {

    private val durationMs = 2_428_000L

    private fun outro(startSeconds: Double, endSeconds: Double) =
        SkipInterval(startTime = startSeconds, endTime = endSeconds, type = "outro", provider = "introdb")

    private fun shouldShow(positionMs: Long, durationMs: Long, intervals: List<SkipInterval>): Boolean =
        PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
            positionMs = positionMs,
            durationMs = durationMs,
            skipIntervals = intervals,
            thresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
            thresholdPercent = 99f,
            thresholdMinutesBeforeEnd = 1f,
        )

    @Test
    fun outroStartingAfterFileEndFallsBackToThreshold() {
        val intervals = listOf(outro(2506.0, 2531.0))
        assertFalse(shouldShow(2_400_000L, durationMs, intervals))
        assertTrue(shouldShow(2_404_000L, durationMs, intervals))
    }

    @Test
    fun outroEndingNearFileEndStillFiresAtOutroStart() {
        val intervals = listOf(outro(2300.0, 2426.0))
        assertFalse(shouldShow(2_299_000L, durationMs, intervals))
        assertTrue(shouldShow(2_300_000L, durationMs, intervals))
    }

    @Test
    fun unknownDurationWithOutroDoesNotShow() {
        val intervals = listOf(outro(2300.0, 2400.0))
        assertFalse(shouldShow(2_350_000L, 0L, intervals))
    }
}
