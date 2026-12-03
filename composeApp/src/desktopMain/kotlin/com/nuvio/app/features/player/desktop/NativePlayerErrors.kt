package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.httpStatusExplanationText
import com.nuvio.app.features.player.mpvErrorMessage
import com.nuvio.app.features.player.mpvHttpStatusCode
import com.nuvio.app.features.player.mpvNonHttpExplanationText
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_unable_to_play_stream
import org.jetbrains.compose.resources.getString

internal fun mpvErrorText(code: Int): String = when (code) {
    -13 -> "loading failed"
    -14 -> "audio output initialization failed"
    -15 -> "video output initialization failed"
    -16 -> "no audio or video data played"
    -17 -> "unrecognized file format"
    -18 -> "not supported"
    -19 -> "operation not implemented"
    -20 -> "something happened"
    else -> "mpv error $code"
}

internal fun mpvEndFileErrorMessage(errorCode: Int, logLine: String?): String {
    val fileError = mpvErrorText(errorCode)
    return runCatching {
        runBlocking {
            val httpCode = mpvHttpStatusCode(logLine)
            mpvErrorMessage(
                fileError = fileError,
                logLine = logLine,
                codecContext = null,
                fallback = getString(Res.string.player_unable_to_play_stream),
                httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                statusExplanation = if (httpCode == null) mpvNonHttpExplanationText(fileError, logLine) else "",
            )
        }
    }.getOrElse { "Playback failed (mpv error $errorCode)." }
}

private const val MPV_LOG_LEVEL_WARN = 30
private val MPV_LOG_URL_REGEX = Regex("https?://\\S+")

internal fun mpvDiagnosticLogLine(prefix: String, level: Int, text: String): String? {
    if (level > MPV_LOG_LEVEL_WARN) return null
    val message = text.replace(MPV_LOG_URL_REGEX, "<url>").replace('\n', ' ').replace('\r', ' ').trim().take(300)
    if (message.isEmpty()) return null
    return "mpv_log level=$level prefix=${prefix.trim()} message=$message"
}
