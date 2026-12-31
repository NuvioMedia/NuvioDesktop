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
    fun loadErrorNamesTheMissingSystemLibrary() {
        val bridge = "/home/user/.cache/nuvio/native-player-bridge/linux/1a2b/libplayer_bridge.so"

        val message = nativePlayerLoadErrorMessage(
            UnsatisfiedLinkError("$bridge: libmpv.so.2: cannot open shared object file: No such file or directory"),
        )

        assertTrue(message.contains("libmpv.so.2"), message)
        assertTrue(!message.contains("UnsatisfiedLinkError"), message)
        assertTrue(!message.contains(bridge), message)
        assertEquals(
            "libwebkit2gtk-4.1.so.0",
            missingSystemLibrary("$bridge: libwebkit2gtk-4.1.so.0: não é possível abrir o ficheiro: Ficheiro inexistente"),
        )
    }

    @Test
    fun otherLoadErrorsKeepTheirDetails() {
        val glibc = "/tmp/libplayer_bridge.so: /lib/x86_64-linux-gnu/libc.so.6: version `GLIBC_2.38' not found (required by /tmp/libplayer_bridge.so)"
        val windows = "C:\\nuvio\\player_bridge.dll: Can't find dependent libraries"

        assertNull(missingSystemLibrary(glibc))
        assertNull(missingSystemLibrary("/tmp/libplayer_bridge.so: undefined symbol: mpv_create"))
        assertNull(missingSystemLibrary(windows))
        assertNull(missingSystemLibrary(null))
        assertEquals(
            "Native player failed to load: UnsatisfiedLinkError: $windows",
            nativePlayerLoadErrorMessage(UnsatisfiedLinkError(windows)),
        )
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
