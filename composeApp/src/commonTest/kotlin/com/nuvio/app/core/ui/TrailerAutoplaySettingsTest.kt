package com.nuvio.app.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrailerAutoplaySettingsTest {
    @Test
    fun trailersAutoplayOutOfTheBoxWithSoundOff() {
        val defaults = PosterCardStyleUiState()

        assertTrue(defaults.trailerAutoplayEnabled)
        assertTrue(defaults.backgroundTrailersEnabled)
        assertFalse(defaults.trailerSoundEnabled)
        assertFalse(defaults.hoverPreviewTrailerSoundEnabled)
        assertEquals(7, defaults.trailerDelaySeconds)
        assertEquals(7_000L, defaults.trailerDelayMillis)

        assertTrue(defaults.cardTrailersEnabled)
        assertTrue(defaults.detailBackgroundTrailersEnabled)
        assertFalse(defaults.homeBannerTrailersEnabled)
    }

    @Test
    fun theAutoplaySwitchTurnsEverySurfaceOff() {
        val off = PosterCardStyleUiState(
            trailerAutoplayEnabled = false,
            backgroundTrailersEnabled = true,
            homeHeroTrailerEnabled = true,
        )

        assertFalse(off.cardTrailersEnabled)
        assertFalse(off.detailBackgroundTrailersEnabled)
        assertFalse(off.homeBannerTrailersEnabled)
    }

    @Test
    fun backgroundAndBannerTrailersKeepTheirOwnSwitchUnderAutoplay() {
        val cardsOnly = PosterCardStyleUiState(
            trailerAutoplayEnabled = true,
            backgroundTrailersEnabled = false,
            homeHeroTrailerEnabled = false,
        )
        assertTrue(cardsOnly.cardTrailersEnabled)
        assertFalse(cardsOnly.detailBackgroundTrailersEnabled)
        assertFalse(cardsOnly.homeBannerTrailersEnabled)

        val everywhere = cardsOnly.copy(backgroundTrailersEnabled = true, homeHeroTrailerEnabled = true)
        assertTrue(everywhere.detailBackgroundTrailersEnabled)
        assertTrue(everywhere.homeBannerTrailersEnabled)
    }

    @Test
    fun turningAutoplayOffAndOnAgainKeepsTheBackgroundChoice() {
        val backgroundOff = PosterCardStyleUiState(backgroundTrailersEnabled = false)

        val toggled = backgroundOff.copy(trailerAutoplayEnabled = false).copy(trailerAutoplayEnabled = true)

        assertFalse(toggled.backgroundTrailersEnabled)
        assertFalse(toggled.detailBackgroundTrailersEnabled)
    }

    @Test
    fun delayStaysBetweenZeroAndFifteenSeconds() {
        assertEquals(0, normalizeTrailerDelaySeconds(0))
        assertEquals(0, normalizeTrailerDelaySeconds(-3))
        assertEquals(7, normalizeTrailerDelaySeconds(7))
        assertEquals(15, normalizeTrailerDelaySeconds(15))
        assertEquals(15, normalizeTrailerDelaySeconds(120))
        assertEquals(0L, PosterCardStyleUiState(trailerDelaySeconds = 0).trailerDelayMillis)
    }
}
