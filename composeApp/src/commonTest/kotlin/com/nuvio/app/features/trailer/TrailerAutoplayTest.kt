package com.nuvio.app.features.trailer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TrailerAutoplayTest {
    @Test
    fun lookupNeverStartsAtOnceAndNeverWaitsLongerThanASecond() {
        assertEquals(300L, trailerLookupDebounceMillis(0L))
        assertEquals(300L, trailerLookupDebounceMillis(200L))
        assertEquals(700L, trailerLookupDebounceMillis(700L))
        assertEquals(1_000L, trailerLookupDebounceMillis(1_000L))
        assertEquals(1_000L, trailerLookupDebounceMillis(7_000L))
        assertEquals(1_000L, trailerLookupDebounceMillis(15_000L))
    }

    @Test
    fun lookupForAHoveredTitleStartsAFewSecondsBeforeTheDelayEnds() {
        assertEquals(300L, trailerLookupStartMillis(0L))
        assertEquals(1_000L, trailerLookupStartMillis(1_000L))
        assertEquals(1_000L, trailerLookupStartMillis(5_000L))
        assertEquals(3_000L, trailerLookupStartMillis(7_000L))
        assertEquals(11_000L, trailerLookupStartMillis(15_000L))
    }

    @Test
    fun remainingDelayCountsDownToZero() {
        assertEquals(7_000L, remainingTrailerAutoplayDelayMillis(elapsedMillis = 0L, waitMillis = 7_000L))
        assertEquals(4_500L, remainingTrailerAutoplayDelayMillis(elapsedMillis = 2_500L, waitMillis = 7_000L))
        assertEquals(0L, remainingTrailerAutoplayDelayMillis(elapsedMillis = 7_000L, waitMillis = 7_000L))
        assertEquals(0L, remainingTrailerAutoplayDelayMillis(elapsedMillis = 9_000L, waitMillis = 7_000L))
        assertEquals(0L, remainingTrailerAutoplayDelayMillis(elapsedMillis = 0L, waitMillis = 0L))
        assertEquals(3_000L, remainingTrailerAutoplayDelayMillis(elapsedMillis = -50L, waitMillis = 3_000L))
    }

    @Test
    fun delayCountsFromWhenThePointerLandedNotFromWhenTheLookupFinished() = runTest {
        val landedAt = testTimeSource.markNow()
        var started = false
        launch {
            // The lookup took three of the seven seconds.
            delay(3_000L)
            awaitTrailerAutoplayDelay(landedAt, waitMillis = 7_000L)
            started = true
        }

        advanceTimeBy(6_999L)
        runCurrent()
        assertFalse(started)

        advanceTimeBy(1L)
        runCurrent()
        assertTrue(started)
    }

    @Test
    fun aWaitThatIsRestartedPicksUpWhereItWas() = runTest {
        // The pointer moves from a card onto its preview: the wait for the lookup starts again.
        val landedAt = testTimeSource.markNow()
        var due = false
        val onCard = launch { awaitTrailerAutoplayDelay(landedAt, waitMillis = 3_000L) }

        advanceTimeBy(2_000L)
        runCurrent()
        onCard.cancel()
        launch {
            awaitTrailerAutoplayDelay(landedAt, waitMillis = 3_000L)
            due = true
        }

        advanceTimeBy(999L)
        runCurrent()
        assertFalse(due)

        advanceTimeBy(1L)
        runCurrent()
        assertTrue(due, "three seconds after landing, not three seconds after moving onto the preview")
    }

    @Test
    fun aLookupSlowerThanTheDelayStartsTheTrailerAtOnce() = runTest {
        val landedAt = testTimeSource.markNow()
        var started = false
        launch {
            delay(5_000L)
            awaitTrailerAutoplayDelay(landedAt, waitMillis = 2_000L)
            started = true
        }

        advanceTimeBy(5_000L)
        runCurrent()
        assertTrue(started)
    }

    @Test
    fun trailerIsLookedUpDuringTheDelayAndHandedOverWhenItEnds() = runTest {
        var lookedUp = false
        var trailer: String? = null
        launch {
            trailer = awaitTrailerAfterAutoplayDelay(testTimeSource.markNow(), autoplayDelayMillis = 7_000L) {
                lookedUp = true
                delay(2_000L)
                "trailer"
            }
        }

        advanceTimeBy(2_999L)
        runCurrent()
        assertFalse(lookedUp, "glancing at a title must not look its trailer up")

        advanceTimeBy(1L)
        runCurrent()
        assertTrue(lookedUp)

        advanceTimeBy(3_999L)
        runCurrent()
        assertNull(trailer, "the trailer is ready but the delay has not passed")

        advanceTimeBy(1L)
        runCurrent()
        assertEquals("trailer", trailer)
    }

    @Test
    fun withNoDelayTheTrailerStartsAsSoonAsItIsFound() = runTest {
        var trailer: String? = null
        launch {
            trailer = awaitTrailerAfterAutoplayDelay(testTimeSource.markNow(), autoplayDelayMillis = 0L) {
                delay(1_200L)
                "trailer"
            }
        }

        advanceTimeBy(1_499L)
        runCurrent()
        assertNull(trailer)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals("trailer", trailer)
    }

    @Test
    fun aTitleWithoutATrailerIsReportedWithoutWaitingOutTheDelay() = runTest {
        var finished = false
        var trailer: String? = "unset"
        launch {
            trailer = awaitTrailerAfterAutoplayDelay<String>(testTimeSource.markNow(), autoplayDelayMillis = 15_000L) {
                delay(500L)
                null
            }
            finished = true
        }

        advanceTimeBy(11_500L)
        runCurrent()
        assertTrue(finished)
        assertNull(trailer)
    }

    @Test
    fun leavingWhileTheLookupRunsReportsNothing() = runTest {
        var reported = false
        val job = launch {
            awaitTrailerAfterAutoplayDelay<String>(testTimeSource.markNow(), autoplayDelayMillis = 7_000L) {
                // Mirrors a lookup wrapped in runCatching, which turns its cancellation into "nothing found".
                try {
                    delay(10_000L)
                    "trailer"
                } catch (_: CancellationException) {
                    null
                }
            }
            reported = true
        }

        advanceTimeBy(4_000L)
        runCurrent()
        job.cancel()
        runCurrent()

        assertTrue(job.isCancelled)
        assertFalse(reported, "a cancelled lookup must not be taken for a title without a trailer")
    }
}
