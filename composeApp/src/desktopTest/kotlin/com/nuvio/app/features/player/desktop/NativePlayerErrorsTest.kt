package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.MpvErrorLog
import com.nuvio.app.features.player.mpvHttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativePlayerErrorsTest {
    @Test
    fun namesLoadingFailedForErrorThirteen() {
        assertEquals("loading failed", mpvErrorText(-13))
        assertEquals("mpv error -99", mpvErrorText(-99))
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
}
