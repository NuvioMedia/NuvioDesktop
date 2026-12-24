package com.nuvio.app.features.player.skip

enum class AutoSkipSegmentType(val storedValue: String) {
    INTRO("intro"),
    RECAP("recap"),
    OUTRO("outro"),
    MOVIE_CREDITS("movie-credits");

    companion object {
        fun fromStoredValue(value: String): AutoSkipSegmentType? =
            entries.firstOrNull { it.storedValue == value }

        fun fromSkipIntervalType(type: String): AutoSkipSegmentType? = when (type.trim().lowercase()) {
            "op", "opening", "mixed-op", "intro" -> INTRO
            "recap" -> RECAP
            "ed", "ending", "mixed-ed", "outro", "credits" -> OUTRO
            "movie-credits" -> MOVIE_CREDITS
            else -> null
        }
    }
}

internal fun SkipInterval.autoSkipKey(): String =
    "$provider:$type:$startTime:$endTime"

internal fun List<SkipInterval>.autoSkipKeysCompletedBy(positionMs: Long): Set<String> {
    if (positionMs <= 0L) return emptySet()
    return asSequence()
        .filter { interval -> interval.endTime * 1000.0 <= positionMs.toDouble() }
        .mapTo(linkedSetOf()) { interval -> interval.autoSkipKey() }
}

internal fun SkipInterval.shouldAutoSkip(selectedTypes: Set<AutoSkipSegmentType>): Boolean =
    startTime.isFinite() && endTime.isFinite() && startTime >= 0 && endTime > startTime &&
        AutoSkipSegmentType.fromSkipIntervalType(type) in selectedTypes

/** One successful skip per visit. A rewind into a segment is a request to watch it. */
internal class AutoSkipHistory {
    private val consumed = mutableSetOf<String>()
    private var lastSeek: Pair<Long, Long>? = null

    fun clear() {
        consumed.clear()
        lastSeek = null
    }

    fun recordSkip(interval: SkipInterval) {
        consumed += interval.autoSkipKey()
    }

    fun hasConsumed(interval: SkipInterval): Boolean = interval.autoSkipKey() in consumed

    fun update(
        intervals: List<SkipInterval>,
        initialPositionMs: Long,
        manualSeek: Pair<Long, Long>?,
        positionMs: Long,
    ) {
        if (manualSeek == null) {
            consumed += intervals.autoSkipKeysCompletedBy(initialPositionMs)
            return
        }

        val (fromMs, toMs) = manualSeek
        val from = fromMs / 1000.0
        val to = toMs / 1000.0
        val position = positionMs / 1000.0
        val newSeek = manualSeek != lastSeek
        for (interval in intervals) {
            val start = interval.startTime
            val end = interval.endTime
            when {
                to >= end -> recordSkip(interval)
                to < start -> {
                    // Don't fight a seek out of this segment while the old snapshot is still visible.
                    if (position < start) consumed.remove(interval.autoSkipKey())
                    else if (newSeek && from >= start && from < end) recordSkip(interval)
                }
                // The destination is inside the segment. Honor a rewind even for late timestamps.
                to < from -> recordSkip(interval)
                // A forward seek from before the segment is a new visit, not a completed skip.
                newSeek && from < start -> consumed.remove(interval.autoSkipKey())
            }
        }
        lastSeek = manualSeek
    }
}
