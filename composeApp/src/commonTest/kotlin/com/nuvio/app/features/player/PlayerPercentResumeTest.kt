package com.nuvio.app.features.player

import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerPercentResumeTest {
    private val runtimeMs = 175 * 60_000L

    @Test
    fun anMdbListPositionFromTheRuntimeBecomesItsPercentage() {
        val entry = row("mdblist", percent = 2.8f)

        assertEquals(0.028f, entry.percentOnlyResumeFraction(entry.lastPositionMs)!!, 1e-6f)
        assertEquals(0L, entry.playerResumePositionMs)
    }

    @Test
    fun aSimklMoviePositionFromTheRuntimeBecomesItsPercentage() {
        val entry = row("simkl", percent = 51.5f)

        assertEquals(0.515f, entry.percentOnlyResumeFraction(entry.lastPositionMs)!!, 1e-6f)
        assertEquals(0L, entry.playerResumePositionMs)
    }

    @Test
    fun otherSourcesKeepTheirPosition() {
        val trakt = row("trakt", percent = 2.8f)
        val local = row(null, percent = null)

        assertNull(trakt.percentOnlyResumeFraction(trakt.lastPositionMs))
        assertNull(local.percentOnlyResumeFraction(local.lastPositionMs))
        assertEquals(trakt.lastPositionMs, trakt.playerResumePositionMs)
        assertEquals(local.lastPositionMs, local.playerResumePositionMs)
    }

    @Test
    fun aLaunchPositionThatDidNotComeFromTheRowIsLeftAlone() {
        val entry = row("mdblist", percent = 2.8f)

        assertNull(entry.percentOnlyResumeFraction(60_000L))
        assertNull(entry.percentOnlyResumeFraction(0L))
        assertNull(null.percentOnlyResumeFraction(entry.lastPositionMs))
        assertNull(entry.copy(progressPercent = null).percentOnlyResumeFraction(entry.lastPositionMs))
    }

    @Test
    fun aPercentageOnlyRowResumesOnceAndNeverStartsAtTheEndOfTheFile() {
        val entry = row("simkl", percent = 40f)
        val fraction = entry.percentOnlyResumeFraction(entry.lastPositionMs)
        assertEquals(0.4f, fraction.resumeStartFraction(entry.playerResumePositionMs))
        assertNull(fraction.resumeStartFraction(20_000L))

        val complete = row("simkl", percent = 100f)
        val end = complete.percentOnlyResumeFraction(complete.lastPositionMs)
        assertNull(end.resumeStartFraction(complete.playerResumePositionMs))
    }

    private fun row(providerId: String?, percent: Float?) = WatchProgressEntry(
        contentType = "movie",
        parentMetaId = "tt0000001",
        parentMetaType = "movie",
        videoId = "tt0000001",
        title = "Movie",
        lastPositionMs = (runtimeMs * (percent ?: 10f).toDouble() / 100.0).toLong(),
        durationMs = runtimeMs,
        lastUpdatedEpochMs = 1_000L,
        progressPercent = percent,
        trackingProviderId = providerId,
    )
}
