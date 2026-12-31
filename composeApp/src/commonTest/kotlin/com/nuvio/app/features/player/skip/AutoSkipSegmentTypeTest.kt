package com.nuvio.app.features.player.skip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoSkipSegmentTypeTest {
    @Test
    fun mapsSupportedIntervalAliases() {
        assertEquals(AutoSkipSegmentType.INTRO, AutoSkipSegmentType.fromSkipIntervalType("opening"))
        assertEquals(AutoSkipSegmentType.INTRO, AutoSkipSegmentType.fromSkipIntervalType("mixed-op"))
        assertEquals(AutoSkipSegmentType.RECAP, AutoSkipSegmentType.fromSkipIntervalType("recap"))
        assertEquals(AutoSkipSegmentType.OUTRO, AutoSkipSegmentType.fromSkipIntervalType("ending"))
        assertEquals(AutoSkipSegmentType.OUTRO, AutoSkipSegmentType.fromSkipIntervalType("credits"))
        assertNull(AutoSkipSegmentType.fromSkipIntervalType("preview"))
    }

    @Test
    fun intervalKeyDistinguishesProviderTypeAndBounds() {
        val interval = SkipInterval(
            startTime = 12.5,
            endTime = 96.0,
            type = "intro",
            provider = "introdb",
        )

        assertEquals("introdb:intro:12.5:96.0", interval.autoSkipKey())
    }

    @Test
    fun resumedPlaybackConsumesOnlyIntervalsAlreadyPassed() {
        val intro = SkipInterval(0.0, 90.0, "intro", "introdb")
        val outro = SkipInterval(1_200.0, 1_260.0, "outro", "introdb")

        val completed = listOf(intro, outro).autoSkipKeysCompletedBy(positionMs = 600_000L)

        assertEquals(setOf(intro.autoSkipKey()), completed)
    }

    @Test
    fun freshPlaybackDoesNotPreconsumeIntervals() {
        val intro = SkipInterval(0.0, 90.0, "intro", "introdb")

        assertTrue(listOf(intro).autoSkipKeysCompletedBy(positionMs = 0L).isEmpty())
    }
    @Test
    fun movieCreditsSkipToThePostCreditsSceneWithoutSkippingTheScene() {
        val credits = SkipInterval(900.0, 960.0, "movie-credits", "introdb")
        val scene = SkipInterval(970.0, 1_000.0, "post-credits", "introdb")
        val intervals = listOf(credits, scene)

        assertTrue(credits.shouldAutoSkip(setOf(AutoSkipSegmentType.MOVIE_CREDITS)))
        assertFalse(credits.shouldAutoSkip(setOf(AutoSkipSegmentType.OUTRO)))
        assertEquals(InternalSkipAction(970_000L, true), credits.internalSkipAction(intervals, 1_020_000L))
        assertNull(scene.internalSkipAction(intervals, 1_020_000L))
        assertFalse(scene.shouldAutoSkip(AutoSkipSegmentType.entries.toSet()))
    }

    @Test
    fun seekingBackIntoCreditsConsumesTheIntervalForAutoSkip() {
        val credits = SkipInterval(900.0, 960.0, "movie-credits", "introdb")
        val scene = SkipInterval(970.0, 1_000.0, "post-credits", "introdb")
        val history = AutoSkipHistory()

        history.update(listOf(credits, scene), 0L, 980_000L to 930_000L, 930_000L)
        assertTrue(history.hasConsumed(credits))
        assertFalse(history.hasConsumed(scene))
    }

    @Test
    fun forwardSeekIntoIntroRemainsEligibleUntilSuccessfulSkip() {
        val intro = SkipInterval(433.0, 486.0, "intro", "introdb")
        val history = AutoSkipHistory()
        val seek = 420_000L to 434_000L
        history.update(listOf(intro), 420_000L, seek, 420_000L)
        history.update(listOf(intro), 420_000L, seek, 434_000L)
        assertFalse(history.hasConsumed(intro))

        history.recordSkip(intro)
        history.update(listOf(intro), 420_000L, seek, 434_250L)
        assertTrue(history.hasConsumed(intro))
        history.clear()
        assertFalse(history.hasConsumed(intro))
    }

    @Test
    fun rewindingBeforeResumedIntroAllowsNaturalEntryButRewindingIntoItDoesNot() {
        val intro = SkipInterval(433.0, 486.0, "intro", "introdb")
        val history = AutoSkipHistory()
        val intervals = listOf(intro)
        history.update(intervals, 505_000L, null, 505_000L)
        assertTrue(history.hasConsumed(intro))

        history.update(intervals, 505_000L, 505_000L to 450_000L, 450_000L)
        assertTrue(history.hasConsumed(intro))
        val seek = 450_000L to 430_000L
        history.update(intervals, 505_000L, seek, 450_000L)
        assertTrue(history.hasConsumed(intro))
        history.update(intervals, 505_000L, seek, 430_000L)
        history.update(intervals, 505_000L, seek, 433_000L)
        assertFalse(history.hasConsumed(intro))
    }

    @Test
    fun lateTimestampsRespectSeekDirectionAndHalfOpenBounds() {
        val recap = SkipInterval(0.0, 57.397, "recap", "introdb")
        val opening = SkipInterval(57.397, 145.737, "op", "aniskip")
        val history = AutoSkipHistory()
        val seek = 40_000L to 57_397L
        history.update(emptyList(), 0L, seek, 57_397L)
        history.update(listOf(recap, opening), 0L, seek, 58_000L)
        assertTrue(history.hasConsumed(recap))
        assertFalse(history.hasConsumed(opening))
        history.update(listOf(recap, opening), 0L, 150_000L to 57_397L, 58_000L)
        assertTrue(history.hasConsumed(opening))
    }

    @Test
    fun fastForwardFromBeforePreviouslySkippedOpeningStartsANewVisitOnlyOnce() {
        val opening = SkipInterval(57.397, 145.737, "op", "aniskip")
        val history = AutoSkipHistory()
        history.recordSkip(opening)
        val seek = 50_000L to 60_000L
        history.update(listOf(opening), 0L, seek, 60_000L)
        assertFalse(history.hasConsumed(opening))
        history.recordSkip(opening)
        history.update(listOf(opening), 0L, seek, 60_250L)
        assertTrue(history.hasConsumed(opening))
    }
}
