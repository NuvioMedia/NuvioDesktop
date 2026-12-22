package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.PlayerSubtitleRtlFix
import com.nuvio.app.features.player.SubtitleStyleState
import kotlin.math.roundToInt

/** mpv exposes embedded cues after decoding. Let libass render the original unless its text needs repair. */
internal class EmbeddedSubtitleRtlFix {
    private val session = PlayerSubtitleRtlFix.newSession()
    private var trackId: String? = null
    private var supported = false
    private var previous = ""
    var replacement: String? = null
        private set

    fun reset() {
        session.reset()
        trackId = null
        supported = false
        previous = ""
        replacement = null
    }

    fun update(read: (String) -> String) {
        val id = read("sid")
        if (trackId != id) {
            reset()
            if (id.toIntOrNull() == null) return
            // mpv can publish sid before the selected track's metadata becomes available.
            val external = read("current-tracks/sub/external")
            val codec = read("current-tracks/sub/codec")
            if (external.isEmpty() || codec.isEmpty()) return
            trackId = id
            supported = external == "no" && codec in textCodecs
        }
        if (!supported) return
        val text = read("sub-text")
        if (previous == text) return
        previous = text
        val fixed = session.fixText(text)
        // Native libass already handles logical BiDi. Wrapping alone needs no overlay.
        replacement = fixed?.toString()?.takeUnless { it == PlayerSubtitleRtlFix.fixText(text)?.toString() }
    }

    private companion object {
        val textCodecs = setOf("subrip", "srt", "webvtt", "mov_text", "text")
    }
}

/** mpv's ass-events overlay uses a 720-unit canvas. Never interpret cue text as ASS commands. */
internal fun SubtitleStyleState.rtlOverlay(text: String, width: Int, height: Int, fontName: String): String {
    val shadow = toMpvSubtitleShadow()
    val font = fontName.filterNot { it in "{}\\\n\r" }
    return buildString {
        append("{\\an2")
        if (width > 0 && height > 0) {
            val x = (360f * width / height).roundToInt()
            // The native subtitle area has a 34-unit top and bottom margin.
            val y = (34 + (720 - 2 * 34) * toMpvSubtitlePosition() / 100f).roundToInt().coerceIn(1, 720)
            append("\\pos($x,$y)")
        }
        append("\\fn").append(font)
        append("\\fs").append(toMpvSubtitleFontSize())
        append(if (bold) "\\b1" else "\\b0")
        append("\\bord").append(shadow.outlineSize)
        append("\\shad").append(shadow.offset)
        append("\\blur").append(shadow.blur)
        appendAssColor(1, textColor.toMpvColorString())
        appendAssColor(3, shadow.outlineColor)
        appendAssColor(4, shadow.color)
        append('}')
        for (ch in text) {
            when (ch) {
                '\r' -> Unit
                '\n' -> append("\\N")
                '\\' -> append("\\\uFEFF")
                '{' -> append("\\{")
                else -> append(ch)
            }
        }
    }
}

// mpv #AARRGGBB -> ASS &HBBGGRR& with inverted alpha.
private fun StringBuilder.appendAssColor(index: Int, argb: String) {
    append("\\").append(index).append("c&H")
    append(argb, 7, 9).append(argb, 5, 7).append(argb, 3, 5).append('&')
    append("\\").append(index).append("a&H")
    append((255 - argb.substring(1, 3).toInt(16)).toString(16).padStart(2, '0')).append('&')
}
