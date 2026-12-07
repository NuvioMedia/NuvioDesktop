package com.nuvio.app.features.player

/**
 * The URL the desktop mpv player loads for a source. When the video and audio come as separate
 * streams (YouTube trailers), both go into one mpv EDL URL as separate tracks, the way mpv's own
 * ytdl hook joins them, so the video plays with its audio. `%<byte length>%` quoting passes each
 * URL verbatim, so its commas and semicolons are never split.
 */
internal fun desktopPlaybackUrl(sourceUrl: String, sourceAudioUrl: String?): String {
    if (sourceAudioUrl.isNullOrBlank() || sourceAudioUrl == sourceUrl) return sourceUrl
    return "edl://${edlStream(sourceUrl)};!new_stream;${edlStream(sourceAudioUrl)}"
}

private fun edlStream(url: String): String =
    "!no_clip;!no_chapters;%${url.toByteArray(Charsets.UTF_8).size}%$url"
