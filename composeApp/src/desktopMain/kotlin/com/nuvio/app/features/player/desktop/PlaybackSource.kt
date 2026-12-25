package com.nuvio.app.features.player.desktop

import java.io.File
import java.net.URI
import java.net.URLDecoder

internal fun mpvPlaybackSource(videoUrl: String, audioUrl: String?): String {
    val video = videoUrl.toMpvPath()
    if (audioUrl.isNullOrBlank() || audioUrl == videoUrl) return video
    val audio = audioUrl.toMpvPath()
    return "edl://${video.edlEntry()};!new_stream;${audio.edlEntry()}"
}

private fun String.edlEntry() = "!no_clip;%${encodeToByteArray().size}%$this"

/** mpv does not open the `file:/C:/...` form that [File.toURI] produces. */
internal fun String.toMpvPath(): String {
    if (!startsWith("file:", ignoreCase = true)) return this
    return runCatching { File(URI(this)).absolutePath }.getOrElse {
        val stripped = replaceFirst(Regex("^file:/{1,3}", RegexOption.IGNORE_CASE), "")
        runCatching { URLDecoder.decode(stripped, "UTF-8") }.getOrDefault(stripped)
    }
}
