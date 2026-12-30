package com.nuvio.app.features.player

import com.nuvio.app.features.addons.AddonEventDispatcher
import com.nuvio.app.features.addons.AddonPlayerAction
import com.nuvio.app.features.addons.AddonPlayerEventTarget
import com.nuvio.app.features.player.skip.contentEndPercentAt
import com.nuvio.app.features.player.skip.contentEndWithTolerance
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TRACKING_COMPLETION_BAR_PERCENT
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleCoordinator
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import com.nuvio.app.features.watchprogress.WatchProgressRepository

internal fun PlayerLaunch.externalPlaybackSession(): WatchProgressPlaybackSession = WatchProgressPlaybackSession(
    profileId = profileId,
    contentType = contentType ?: parentMetaType,
    parentMetaId = parentMetaId,
    parentMetaType = parentMetaType,
    videoId = videoId ?: parentMetaId,
    title = title,
    logo = logo,
    poster = poster,
    background = background,
    seasonNumber = seasonNumber,
    episodeNumber = episodeNumber,
    episodeTitle = episodeTitle,
    episodeThumbnail = episodeThumbnail,
    providerName = providerName,
    providerAddonId = providerAddonId,
    lastStreamTitle = streamTitle,
    lastStreamSubtitle = streamSubtitle,
    pauseDescription = pauseDescription,
    lastSourceUrl = sourceUrl,
)

internal fun externalContentEndPercent(contentEndSeconds: Double?, durationMs: Long): Double? =
    contentEndPercentAt(contentEndSeconds, durationMs).contentEndWithTolerance(durationMs)

internal suspend fun recordExternalPlaybackProgress(
    result: ExternalPlaybackResult,
    fallbackSession: WatchProgressPlaybackSession?,
    startPositionMs: Long = result.startPositionMs,
    contentEndSeconds: Double? = result.contentEndSeconds,
) {
    val session = result.playbackSession ?: fallbackSession ?: return
    // A completed playback may carry no position at all (MX Player), so only drop position-less
    // results that were not reported as played to the end.
    if (result.positionMs <= 0L && result.endedByUser) return
    val durationMs = result.durationMs ?: 0L
    if (isShortPlaceholderDuration(durationMs)) return
    // The credits start the launch resolved says where the content really ends, read the same
    // seconds early as the internal player reads it, so the tracker and the local row agree on it.
    val contentEndPercent = externalContentEndPercent(contentEndSeconds, durationMs)
    WatchProgressRepository.upsertPlaybackProgress(
        session = session,
        snapshot = PlayerPlaybackSnapshot(
            isLoading = false,
            isPlaying = false,
            isEnded = !result.endedByUser,
            durationMs = durationMs,
            positionMs = result.positionMs,
        ),
        contentEndPercent = contentEndPercent,
    )
    if (durationMs > 0L || !result.endedByUser) {
        sendExternalPlaybackEvent(
            session = session,
            action = TrackingScrobbleAction.STOP,
            positionMs = if (result.endedByUser) result.positionMs else durationMs,
            durationMs = durationMs,
            startPositionMs = startPositionMs,
            contentEndPercent = contentEndPercent,
            playbackId = result.playbackId,
        )
    }
}

internal suspend fun sendExternalPlaybackEvent(
    session: WatchProgressPlaybackSession,
    action: TrackingScrobbleAction,
    positionMs: Long,
    durationMs: Long,
    playbackId: Long,
    startPositionMs: Long,
    contentEndPercent: Double?,
    seek: Boolean = false,
) {
    if (session.profileId != ProfileRepository.activeProfileId) return
    if (!seek && durationMs > 0L) {
        AddonEventDispatcher.player(
            target = AddonPlayerEventTarget(type = session.contentType, videoId = session.videoId),
            action = when (action) {
                TrackingScrobbleAction.START -> AddonPlayerAction.START
                TrackingScrobbleAction.PAUSE -> AddonPlayerAction.PAUSE
                TrackingScrobbleAction.STOP -> AddonPlayerAction.STOP
            },
            currentTimeMs = positionMs,
            durationMs = durationMs,
        )
    }
    val media = buildTrackingMediaReference(
        contentType = session.parentMetaType,
        parentMetaId = session.parentMetaId,
        videoId = session.videoId,
        title = session.title,
        seasonNumber = session.seasonNumber,
        episodeNumber = session.episodeNumber,
        episodeTitle = session.episodeTitle,
    )
    if (!media.hasResolvableIdentity) return
    val startProgressPercent = if (durationMs > 0L && startPositionMs > 0L) {
        startPositionMs.toDouble() / durationMs * 100.0
    } else {
        null
    }
    val startedAboveCompletionBar = (startProgressPercent ?: 0.0) >= TRACKING_COMPLETION_BAR_PERCENT
    val event = TrackingScrobbleEvent(
        media = media,
        progressPercent = if (durationMs > 0L) (positionMs.toDouble() / durationMs * 100).coerceIn(0.0, 100.0) else 100.0,
        contentEndPercent = contentEndPercent,
        sessionless = startedAboveCompletionBar,
        hasPlaybackSession = !startedAboveCompletionBar,
        startProgressPercent = startProgressPercent,
        playbackId = playbackId,
    )
    if (seek) {
        TrackingScrobbleCoordinator.scrobbleSeek(session.profileId, action, event)
    } else {
        TrackingScrobbleCoordinator.scrobble(session.profileId, action, event)
    }
}
