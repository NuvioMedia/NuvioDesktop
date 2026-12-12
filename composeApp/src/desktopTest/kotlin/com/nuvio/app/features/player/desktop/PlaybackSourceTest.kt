package com.nuvio.app.features.player.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackSourceTest {
    @Test
    fun singleStreamKeepsItsOriginalUrl() {
        val url = "https://example.com/trailer.mp4?token=abc%3D"
        for (audio in listOf(null, " ", url)) {
            assertEquals(url, mpvPlaybackSource(url, audio))
        }
    }

    @Test
    fun separateStreamsDisableClippingAndQuoteUrlsByUtf8Length() {
        val video = "https://example.com/é;1"
        val audio = "https://example.com/a,b"
        assertEquals("edl://!no_clip;%24%$video;!new_stream;!no_clip;%23%$audio", mpvPlaybackSource(video, audio))
    }

    @Test
    fun localFileUrlsStillResolveToPaths() {
        val file = File("media/My Clip.mp4").absoluteFile
        assertEquals(file.path, mpvPlaybackSource(file.toURI().toString(), null))
    }
}
