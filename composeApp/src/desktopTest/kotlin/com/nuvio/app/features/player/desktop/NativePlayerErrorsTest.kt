package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.MpvErrorLog
import com.nuvio.app.features.player.mpvHttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativePlayerErrorsTest {
    @Test
    fun namesLoadingFailedForErrorThirteen() {
        assertEquals("loading failed", mpvErrorText(-13))
        assertEquals("mpv error -99", mpvErrorText(-99))
    }

    @Test
    fun diagnosticLogKeepsWarningsAndErrorsWithoutUrls() {
        assertEquals(
            "mpv_log level=20 prefix=ffmpeg message=https: HTTP error 502 Bad Gateway <url>",
            mpvDiagnosticLogLine("ffmpeg", 20, "https: HTTP error 502 Bad Gateway https://cdn.example.com/v.mkv?psig=secret\n"),
        )
        assertNull(mpvDiagnosticLogLine("cplayer", 40, "VO: [gpu-next] 3840x2160 yuv420p10\n"))
        assertNull(mpvDiagnosticLogLine("stream", 30, "\n"))
    }

    @Test
    fun endFileErrorShowsHttpStatusFromMpvLog() {
        val log = MpvErrorLog()
        log.onLog("ffmpeg", 20, "https: HTTP error 403 Forbidden\n")
        log.onLog("stream", 20, "Failed to open https://cdn.example.com/video.m3u8.\n")

        val message = mpvEndFileErrorMessage(-13, log.logLine())

        assertEquals(403, mpvHttpStatusCode(log.logLine()))
        assertTrue(message.contains("HTTP 403 Forbidden"), message)
        assertTrue(!message.contains("cdn.example.com"), message)
    }

    @Test
    fun endFileErrorIgnoresDeprecationWarningAndYtdlHttpLine() {
        val log = MpvErrorLog()
        log.onLog("cplayer", 30, "Warning: option --vd-lavc-software-fallback was replaced with --hwdec-software-fallback and might be removed in the future.\n")
        log.onLog("ffmpeg", 30, "https: HTTP error 502 Bad Gateway\n")
        log.onLog("stream", 20, "Failed to open https://pengu.example/direct/abc.\n")
        log.onLog("ytdl_hook", 20, "ERROR: [generic] Unable to download webpage: HTTP Error 502: Bad Gateway (caused by <HTTPError 502: Bad Gateway>)\n")
        log.onLog("ytdl_hook", 20, "youtube-dl failed: unexpected error occurred\n")

        val message = mpvEndFileErrorMessage(-13, log.logLine())

        assertTrue(message.contains("HTTP 502 Bad Gateway [loading failed]"), message)
        assertTrue(!message.contains("software-fallback"), message)
        assertTrue(!message.contains("ytdl", ignoreCase = true), message)
    }
}
