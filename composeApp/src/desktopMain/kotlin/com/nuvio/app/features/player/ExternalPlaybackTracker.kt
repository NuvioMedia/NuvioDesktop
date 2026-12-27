package com.nuvio.app.features.player

import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import com.nuvio.app.features.watching.domain.shouldStoreProgress
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ExternalPlaybackTracker(
    private val session: WatchProgressPlaybackSession,
    private val scope: CoroutineScope,
    private val startPositionMs: Long = 0L,
    private val contentEndSeconds: Double? = null,
) {
    private val playbackId = nextScrobblePlaybackId()
    private var last: ExternalPlaybackSample? = null
    private var sampledAt = 0L
    private var savedAt: Long? = null
    private var seekJob: Job? = null
    private var pendingEvent: Job? = null

    fun update(sample: ExternalPlaybackSample, nowMs: Long = System.nanoTime() / 1_000_000L) {
        if (sample.durationMs <= 0 || isShortPlaceholderDuration(sample.durationMs)) return
        val previous = last
        if (previous?.ended == true || sample.positionMs < 0L) return
        if (previous == null && !sample.ended && (!sample.playing || sample.positionMs == 0L)) return
        val elapsed = (nowMs - sampledAt).coerceAtLeast(0L)
        val position = if (sample.ended) sample.durationMs else sample.positionMs.coerceAtMost(sample.durationMs)
        val current = sample.copy(positionMs = position)
        last = current
        sampledAt = nowMs
        if (current.ended) {
            seekJob?.cancel()
            return
        }
        val transition = previous?.playing != current.playing
        val jump = current.positionMs - (previous?.positionMs ?: current.positionMs)
        val sought = if (current.playing) {
            jump < -2_000L || jump > elapsed * 2 + 2_000L
        } else {
            jump != 0L
        }
        if (transition) {
            seekJob?.cancel()
            enqueue(current, if (current.playing) TrackingScrobbleAction.START else TrackingScrobbleAction.PAUSE)
        } else if (sought) {
            seekJob?.cancel()
            seekJob = scope.launch {
                delay(PlayerSeekProgressSyncDebounceMs)
                val latest = last ?: return@launch
                save(latest, syncRemote = true)
                val percent = latest.positionMs.toFloat() / latest.durationMs * 100
                if (shouldUpdateTrackingScrobbleAfterSeek(latest.playing, percent)) {
                    enqueue(latest, TrackingScrobbleAction.STOP, seek = true)
                    enqueue(latest, TrackingScrobbleAction.START, seek = true)
                }
            }
        }
        val due = savedAt?.let { nowMs - it >= 10_000L } ?: true
        if (transition || (current.playing && due && seekJob?.isActive != true)) {
            save(current, syncRemote = !current.playing)
        }
    }

    private fun save(sample: ExternalPlaybackSample, syncRemote: Boolean) {
        if (!shouldStoreProgress(sample.positionMs, sample.durationMs)) return
        savedAt = sampledAt
        WatchProgressRepository.upsertPlaybackProgress(
            session = session,
            snapshot = PlayerPlaybackSnapshot(
                positionMs = sample.positionMs,
                durationMs = sample.durationMs,
                isPlaying = sample.playing,
                isLoading = false,
            ),
            syncRemote = syncRemote,
            contentEndPercent = externalContentEndPercent(contentEndSeconds, sample.durationMs),
        )
    }

    private fun enqueue(sample: ExternalPlaybackSample, action: TrackingScrobbleAction, seek: Boolean = false) {
        val previous = pendingEvent
        pendingEvent = scope.launch {
            previous?.join()
            send(sample, action, seek)
        }
    }

    private suspend fun send(sample: ExternalPlaybackSample, action: TrackingScrobbleAction, seek: Boolean = false) {
        sendExternalPlaybackEvent(
            session = session,
            action = action,
            positionMs = sample.positionMs,
            durationMs = sample.durationMs,
            playbackId = playbackId,
            startPositionMs = startPositionMs,
            contentEndPercent = externalContentEndPercent(contentEndSeconds, sample.durationMs),
            seek = seek,
        )
    }

    suspend fun finish(): ExternalPlaybackResult? {
        seekJob?.cancel()
        val sample = last ?: return null
        if (pendingEvent?.isActive == true) save(sample, syncRemote = false)
        pendingEvent?.join()
        last = null
        if (sample.positionMs == 0L) {
            send(sample, TrackingScrobbleAction.STOP)
        }
        return ExternalPlaybackResult(
            positionMs = sample.positionMs,
            durationMs = sample.durationMs,
            endedByUser = !sample.ended,
            playbackSession = session,
            startPositionMs = startPositionMs,
            contentEndSeconds = contentEndSeconds,
            playbackId = playbackId,
        )
    }
}
