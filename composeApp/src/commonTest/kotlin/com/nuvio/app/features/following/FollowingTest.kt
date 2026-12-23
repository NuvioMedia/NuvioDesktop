package com.nuvio.app.features.following

import com.nuvio.app.features.home.MetaPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FollowingTest {
    private fun person(id: Int, knownFor: String? = "Acting") = FollowedPerson(tmdbId = id, name = "P$id", knownFor = knownFor)

    private fun title(id: String, date: String?, type: String = "movie") =
        MetaPreview(id = id, type = type, name = id, rawReleaseDate = date)

    @Test
    fun followingPutsThePersonFirstAndOnlyOnce() {
        val start = listOf(person(1), person(2), person(3))
        assertEquals(listOf(3, 1, 2), followsWith(start, person(3), following = true).map { it.tmdbId })
        assertEquals(listOf(4, 1, 2, 3), followsWith(start, person(4), following = true).map { it.tmdbId })
    }

    @Test
    fun unfollowingRemovesOnlyThatPerson() {
        val start = listOf(person(1), person(2), person(3))
        assertEquals(listOf(1, 3), followsWith(start, person(2), following = false).map { it.tmdbId })
        assertEquals(listOf(1, 2, 3), followsWith(start, person(9), following = false).map { it.tmdbId })
    }

    @Test
    fun newTitlesAreMergedNewestFirstWithoutDuplicates() {
        val merged = mergeNewTitles(
            listOf(
                listOf(title("a", "2026-03-01"), title("b", "2026-11-20")),
                listOf(title("b", "2026-11-20"), title("c", "2026-06-15"), title("a", "2026-03-01", type = "series")),
            ),
            max = 10,
        )
        assertEquals(listOf("movie:b", "movie:c", "movie:a", "series:a"), merged.map { "${it.type}:${it.id}" })
        assertEquals(2, mergeNewTitles(listOf(merged), max = 2).size)
    }

    @Test
    fun onlyTitlesReleasedInTheWindowCount() {
        assertTrue(isReleasedBetween("2026-06-01", "2025-12-23", "2026-12-23"))
        assertTrue(isReleasedBetween("2026-12-23T00:00:00Z", "2025-12-23", "2026-12-23"))
        assertFalse(isReleasedBetween("2027-01-05", "2025-12-23", "2026-12-23"))
        assertFalse(isReleasedBetween("2024-01-01", "2025-12-23", "2026-12-23"))
        assertFalse(isReleasedBetween("2026", "2025-12-23", "2026-12-23"))
        assertFalse(isReleasedBetween(null, "2025-12-23", "2026-12-23"))
    }

    @Test
    fun isoDateFormatsUtcDates() {
        assertEquals("1970-01-01", isoDate(0L))
        assertEquals("2000-02-29", isoDate(951_782_400_000L))
        assertEquals("2026-12-23", isoDate(1_797_984_000_000L))
    }

    @Test
    fun crewCreditsArePreferredForAnyoneNotKnownForActing() {
        assertFalse(person(1, "Acting").prefersCrewCredits)
        assertTrue(person(1, "Directing").prefersCrewCredits)
        assertFalse(person(1, null).prefersCrewCredits)
    }

    @Test
    fun syncKeepsLocalFollowsWhenTheSyncedSettingsHaveNone() {
        val local = listOf(person(1), person(2))
        // From an app version without Following People: no follows field at all.
        assertEquals(local, followsAfterSync(local, synced = null))
        // Unfollowed everyone on another device.
        assertEquals(emptyList(), followsAfterSync(local, synced = emptyList()))
        assertEquals(listOf(person(3)), followsAfterSync(local, synced = listOf(person(3))))
    }
}
