package com.nuvio.app.features.watchprogress

import androidx.compose.runtime.Composable
import com.nuvio.app.core.format.formatShortReleaseDate
import com.nuvio.app.core.time.daysUntilEpisodeRelease
import com.nuvio.app.core.time.parseEpisodeReleaseEpochMs
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun computeAirDateBadgeText(
    releasedIso: String?,
    todayIsoDate: String,
    short: Boolean = false,
): String? {
    if (releasedIso.isNullOrBlank() || todayIsoDate.isBlank()) {
        return null
    }

    val releaseEpoch = parseEpisodeReleaseEpochMs(releasedIso)
    if (releaseEpoch != null && WatchProgressClock.nowEpochMs() >= releaseEpoch) {
        return null
    }

    val daysUntil = daysUntilEpisodeRelease(
        todayIsoDate = todayIsoDate,
        releasedDate = releasedIso,
    ) ?: return null

    return when {
        daysUntil < 0 -> null
        daysUntil == 0 -> stringResource(if (short) Res.string.cw_airs_today_short else Res.string.cw_airs_today)
        daysUntil == 1 -> stringResource(if (short) Res.string.cw_airs_tomorrow_short else Res.string.cw_airs_tomorrow)
        daysUntil in 2..7 -> pluralStringResource(
            if (short) Res.plurals.cw_airs_in_days_short else Res.plurals.cw_airs_in_days,
            daysUntil,
            daysUntil,
        )
        else -> {
            val formattedDate = formatShortReleaseDate(releasedIso, todayIsoDate)
            stringResource(if (short) Res.string.cw_airs_date_short else Res.string.cw_airs_date, formattedDate)
        }
    }
}

@Composable
fun computePremiereBadgeText(
    releasedIso: String?,
    todayIsoDate: String,
): String? {
    if (releasedIso.isNullOrBlank() || todayIsoDate.isBlank()) {
        return null
    }

    val releaseEpoch = parseEpisodeReleaseEpochMs(releasedIso)
    if (releaseEpoch != null && WatchProgressClock.nowEpochMs() >= releaseEpoch) {
        return stringResource(Res.string.cw_premiere)
    }

    val daysUntil = daysUntilEpisodeRelease(
        todayIsoDate = todayIsoDate,
        releasedDate = releasedIso,
    ) ?: return null

    return when {
        daysUntil < 0 -> stringResource(Res.string.cw_premiere)
        daysUntil == 0 -> stringResource(Res.string.cw_premiere_today)
        daysUntil == 1 -> stringResource(Res.string.cw_premiere_tomorrow)
        daysUntil in 2..7 -> pluralStringResource(Res.plurals.cw_premiere_in_days, daysUntil, daysUntil)
        else -> {
            val formattedDate = formatShortReleaseDate(releasedIso, todayIsoDate)
            stringResource(Res.string.cw_premiere_date, formattedDate)
        }
    }
}

fun parseReleaseDateToEpochMs(raw: String?): Long? {
    return parseEpisodeReleaseEpochMs(raw)
}

class ReleaseAlertState(
    val isReleaseAlert: Boolean,
    val isNewSeasonRelease: Boolean,
)

private const val ReleaseAlertWindowMs = 60L * 24 * 60 * 60 * 1000
private val NoReleaseAlertState = ReleaseAlertState(false, false)

fun calculateReleaseAlertState(
    seedLastUpdatedEpochMs: Long,
    seedSeasonNumber: Int?,
    nextSeasonNumber: Int?,
    releasedIso: String?,
    releaseEpochMs: Long? = parseReleaseDateToEpochMs(releasedIso),
    nowEpochMs: Long = WatchProgressClock.nowEpochMs(),
): ReleaseAlertState {
    val releaseEpoch = releaseEpochMs
        ?: return NoReleaseAlertState

    val nowMs = nowEpochMs
    if (nowMs < releaseEpoch) return NoReleaseAlertState
    if (releaseEpoch <= seedLastUpdatedEpochMs) return NoReleaseAlertState
    if (nowMs - releaseEpoch >= ReleaseAlertWindowMs) return NoReleaseAlertState

    val isNewSeasonRelease =
        seedSeasonNumber != null &&
        nextSeasonNumber != null &&
        nextSeasonNumber != seedSeasonNumber

    return ReleaseAlertState(
        isReleaseAlert = true,
        isNewSeasonRelease = isNewSeasonRelease
    )
}
