package com.nuvio.app.features.trailer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.time.TimeMark

private const val TrailerLookupDebounceMinMillis = 300L
private const val TrailerLookupDebounceMaxMillis = 1_000L
private const val TrailerLookupLeadMillis = 4_000L

/**
 * The shortest wait before a title's trailer is looked up. It is never zero, so a title that is
 * only passed over looks nothing up, and never more than a second.
 */
internal fun trailerLookupDebounceMillis(autoplayDelayMillis: Long): Long =
    autoplayDelayMillis.coerceIn(TrailerLookupDebounceMinMillis, TrailerLookupDebounceMaxMillis)

/**
 * When a title's trailer lookup starts, counted from the pointer landing on it or its page opening.
 *
 * The lookup runs while the autoplay delay counts down, so the trailer is ready when the delay ends.
 * With a long delay it starts a few seconds before the end rather than at once: most titles lose
 * the pointer well before their delay is over, and their trailers are then never looked up.
 */
internal fun trailerLookupStartMillis(autoplayDelayMillis: Long): Long =
    maxOf(
        trailerLookupDebounceMillis(autoplayDelayMillis),
        autoplayDelayMillis - TrailerLookupLeadMillis,
    )

/** What is left of a wait of [waitMillis] once [elapsedMillis] of it have passed. */
internal fun remainingTrailerAutoplayDelayMillis(elapsedMillis: Long, waitMillis: Long): Long =
    (waitMillis - elapsedMillis.coerceAtLeast(0L)).coerceAtLeast(0L)

/**
 * Waits until [waitMillis] have passed since [startedAt], and returns at once when they already have.
 * Measuring from a fixed moment means a wait that is restarted picks up where it was.
 */
internal suspend fun awaitTrailerAutoplayDelay(startedAt: TimeMark, waitMillis: Long) {
    val remaining = remainingTrailerAutoplayDelayMillis(
        elapsedMillis = startedAt.elapsedNow().inWholeMilliseconds,
        waitMillis = waitMillis,
    )
    if (remaining > 0L) delay(remaining)
}

/**
 * Looks a trailer up while the autoplay delay counts down, and returns it once [autoplayDelayMillis]
 * have passed since [startedAt]. Returns null as soon as [lookup] finds nothing.
 */
internal suspend fun <T : Any> awaitTrailerAfterAutoplayDelay(
    startedAt: TimeMark,
    autoplayDelayMillis: Long,
    lookup: suspend () -> T?,
): T? {
    delay(trailerLookupStartMillis(autoplayDelayMillis))
    val trailer = lookup()
    // A lookup that swallowed its own cancellation comes back empty; that is not "no trailer".
    currentCoroutineContext().ensureActive()
    if (trailer == null) return null
    awaitTrailerAutoplayDelay(startedAt, autoplayDelayMillis)
    return trailer
}
