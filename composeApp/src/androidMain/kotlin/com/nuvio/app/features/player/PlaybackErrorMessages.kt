package com.nuvio.app.features.player

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import com.nuvio.app.core.auth.findCause
import com.nuvio.app.features.usenet.UsenetPlayback
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_error_source_invalid_content
import org.jetbrains.compose.resources.getString

// Ported from NuvioTV (PlayerRuntimeControllerErrorRecovery.kt and
// PlayerRuntimeControllerMpvEvents.kt) so both apps word playback errors the same way.

internal fun PlaybackException.findInvalidResponseCodeException(): HttpDataSource.InvalidResponseCodeException? =
    findCause<HttpDataSource.InvalidResponseCodeException>()

/** The error screen text for an ExoPlayer failure. */
@OptIn(UnstableApi::class)
internal suspend fun PlaybackException.toDisplayMessage(): String {
    val responseException = findInvalidResponseCodeException()
    if (responseException != null) {
        val code = responseException.responseCode
        val statusText = responseException.responseMessage?.takeIf { it.isNotBlank() }
        // The Usenet engine answers a stream it gave up on with 410 Gone and names why; that is
        // no expired link, and a release that lost its articles is remembered as unplayable.
        val usenetFailure = UsenetPlayback.failureKind(responseException.headerFields)
        if (usenetFailure != null) UsenetPlayback.onPlaybackFailure(responseException.dataSpec.uri.toString(), usenetFailure)
        val providerHint = UsenetPlayback.failureExplanationText(usenetFailure) ?: httpStatusExplanationText(code)
        return buildString {
            append("HTTP $code")
            statusText?.let { append(" $it") }
            append(" [$errorCodeName]")
            if (providerHint.isNotEmpty()) append("\n\n").append(providerHint)
        }
    }

    // The provider returned something that is not video, such as an error page.
    if (findCause<UnrecognizedInputFormatException>() != null) {
        return getString(Res.string.player_error_source_invalid_content, errorCodeName)
    }

    val decoderInit = findCause<MediaCodecRenderer.DecoderInitializationException>()
    if (decoderInit != null) {
        val decoderMessage = decoderInit.message?.trim()?.takeIf { it.isNotBlank() }
            ?: decoderInit.diagnosticInfo?.trim()?.takeIf { it.isNotBlank() }
        return if (decoderMessage != null) "$decoderMessage [$errorCodeName]" else errorCodeName
    }

    val meaningfulMessage = findMostRelevantCauseMessage() ?: cause?.message ?: message
    return if (meaningfulMessage != null) "$meaningfulMessage [$errorCodeName]" else errorCodeName
}

private fun Throwable.findMostRelevantCauseMessage(): String? {
    val candidates = buildList {
        var current: Throwable? = this@findMostRelevantCauseMessage
        while (current != null) {
            current.message
                ?.trim()
                ?.takeIf {
                    it.isNotBlank() &&
                        !it.equals("Playback error", ignoreCase = true) &&
                        !it.equals("Source error", ignoreCase = true) &&
                        !it.equals("Unexpected runtime error", ignoreCase = true)
                }
                ?.let(::add)
            current = current.cause
        }
    }
    return candidates.firstOrNull()
}
