package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopSeparateAudioSourceTest {
    @Test
    fun sourceWithoutSeparateAudioLoadsUnchanged() {
        val video = "https://example.com/video.mp4"
        assertEquals(video, desktopPlaybackUrl(video, null))
        assertEquals(video, desktopPlaybackUrl(video, ""))
        assertEquals(video, desktopPlaybackUrl(video, "  "))
        assertEquals(video, desktopPlaybackUrl(video, video))
    }

    @Test
    fun separateAudioIsJoinedAsSecondEdlStream() {
        val video = "https://v.example/videoplayback?itag=137"
        val audio = "https://a.example/videoplayback?itag=140"
        assertEquals(
            "edl://!no_clip;!no_chapters;%${video.length}%$video;!new_stream;" +
                "!no_clip;!no_chapters;%${audio.length}%$audio",
            desktopPlaybackUrl(video, audio),
        )
    }

    @Test
    fun urlLengthsCountUtf8BytesSoSeparatorsStayInsideTheUrl() {
        val video = "https://v.example/a;b,c?t=é"
        val audio = "https://a.example/x;y,z"
        val url = desktopPlaybackUrl(video, audio)
        assertEquals(true, url.contains("%${video.toByteArray(Charsets.UTF_8).size}%$video;!new_stream;"))
        assertEquals(true, url.endsWith("%${audio.length}%$audio"))
    }
}
