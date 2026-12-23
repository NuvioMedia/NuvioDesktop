package com.nuvio.app.features.following

import com.nuvio.app.features.home.MetaPreview
import kotlinx.serialization.Serializable

/** Someone followed: their TMDB person id, and what to show for them without asking TMDB again. */
@Serializable
data class FollowedPerson(
    val tmdbId: Int,
    val name: String,
    val photo: String? = null,
    /** TMDB's known-for department (Acting, Directing, Writing…). */
    val knownFor: String? = null,
    /** When they were followed (epoch ms). */
    val followedAt: Long = 0L,
) {
    /** Their page should list crew credits first: they're known for something other than acting. */
    val prefersCrewCredits: Boolean
        get() = knownFor?.takeIf { it.isNotBlank() }?.equals("Acting", ignoreCase = true) == false
}

/** [current] with [person] followed (moved to the front, newest first) or no longer followed. */
internal fun followsWith(
    current: List<FollowedPerson>,
    person: FollowedPerson,
    following: Boolean,
): List<FollowedPerson> {
    val rest = current.filter { it.tmdbId != person.tmdbId }
    return if (following) listOf(person) + rest else rest
}

/**
 * Who you follow after a settings sync. [synced] is null when the synced settings came from a version of the app
 * without Following People: those know nothing about follows, so [local] is kept instead of being wiped. An empty
 * [synced] list means you unfollowed everyone and is applied.
 */
internal fun followsAfterSync(local: List<FollowedPerson>, synced: List<FollowedPerson>?): List<FollowedPerson> =
    synced ?: local

/** Each person's recent titles as one list: newest first, each title once, at most [max]. */
internal fun mergeNewTitles(lists: List<List<MetaPreview>>, max: Int): List<MetaPreview> =
    lists.flatten()
        .distinctBy { "${it.type}:${it.id}" }
        .sortedByDescending { it.rawReleaseDate.orEmpty() }
        .take(max)

/** Whether a TMDB release date (yyyy-MM-dd…) falls between [since] and [today], both yyyy-MM-dd. */
internal fun isReleasedBetween(rawReleaseDate: String?, since: String, today: String): Boolean {
    val date = rawReleaseDate?.take(10)?.takeIf { it.length == 10 } ?: return false
    return date in since..today
}

/** An epoch time's date (UTC) as yyyy-MM-dd, for comparing with TMDB's release dates. */
internal fun isoDate(epochMs: Long): String {
    // Days to a civil date (Howard Hinnant's algorithm).
    val z = epochMs.floorDiv(86_400_000L) + 719_468
    val era = z.floorDiv(146_097L)
    val doe = z - era * 146_097
    val yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = doy - (153 * mp + 2) / 5 + 1
    val m = if (mp < 10) mp + 3 else mp - 9
    val y = yoe + era * 400 + if (m <= 2) 1 else 0
    return "${y.toString().padStart(4, '0')}-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
}
