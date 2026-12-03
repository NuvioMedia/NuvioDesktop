package com.nuvio.app.features.player

import `is`.xyz.mpv.MPV

/** The file, video and audio format mpv had picked, for errors without an HTTP status. */
internal fun mpvCodecContextLine(mpv: MPV, existing: String): String? {
    fun prop(name: String): String? = runCatching {
        mpv.getPropertyString(name)
            ?.trim()
            ?.substringBefore(" (")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) && !it.equals("no", ignoreCase = true) }
    }.getOrNull()
    val width = runCatching { mpv.getPropertyInt("width") }.getOrNull()?.takeIf { it > 0 }
    val height = runCatching { mpv.getPropertyInt("height") }.getOrNull()?.takeIf { it > 0 }
    val resolution = if (width != null && height != null) "${width}x$height" else null
    val rate = runCatching { mpv.getPropertyInt("audio-params/samplerate") }.getOrNull()?.takeIf { it > 0 }
    val channels = runCatching { mpv.getPropertyInt("audio-params/channel-count") }.getOrNull()?.takeIf { it > 0 }
    val parts = listOfNotNull(
        fresh(existing, prop("file-format")),
        fresh(existing, prop("current-vo") ?: prop("vo"), label = "vo"),
        fresh(existing, prop("video-codec"), label = "video"),
        fresh(existing, resolution),
        fresh(existing, mpvFpsLabel(prop("container-fps"))),
        fresh(existing, prop("video-format") ?: prop("video-params/pixelformat")),
        fresh(existing, prop("current-tracks/video/decoder-desc"), label = "decoder"),
        fresh(existing, prop("audio-codec"), label = "audio"),
        fresh(existing, rate?.let { "${it}Hz" }),
        fresh(existing, channels?.let { "${it}ch" }),
        fresh(existing, prop("hwdec-current") ?: prop("hwdec"), label = "hwdec")
    )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

private fun fresh(existing: String, token: String?, label: String = ""): String? {
    val value = token?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (existing.contains(value, ignoreCase = true)) return null
    return if (label.isEmpty()) value else "$label $value"
}

private fun mpvFpsLabel(raw: String?): String? {
    val value = raw?.toDoubleOrNull() ?: return null
    if (value < 1.0) return null
    val rounded = (value * 1000.0).toInt() / 1000.0
    val text = rounded.toString().trimEnd('0').trimEnd('.')
    return "${text}fps"
}
