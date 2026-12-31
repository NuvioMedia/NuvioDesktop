package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.nuvio.app.features.autosync.AutomaticSubtitleSync
import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import java.io.File
import java.net.URI

/**
 * Produces a corrected local copy of an external right-to-left subtitle whose punctuation was written for
 * left-to-right players (see [RtlSubtitlePunctuation]).
 */
internal object RtlSubtitleCorrection {
    private val log = Logger.withTag("RtlSubtitleCorrection")

    private val outputDir: File by lazy {
        File(System.getProperty("java.io.tmpdir"), "nuvio-subtitles").apply { mkdirs() }
    }

    /**
     * Returns the path of a corrected copy of the subtitle at [url], or null when the subtitle does
     * not need one or cannot be read (the caller then keeps the original).
     */
    suspend fun correctedCopyPath(url: String, headers: Map<String, String> = emptyMap()): String? {
        val text = runCatching { loadText(url, headers) }
            .onFailure { log.d { "could not read subtitle for RTL punctuation check: ${it.message}" } }
            .getOrNull()
            ?: return null
        // Only SRT and VTT are rewritten; other text formats are left for mpv to parse as they are.
        val extension = textSubtitleExtension(text) ?: return null
        val fixed = RtlSubtitlePunctuation.fixReversedPunctuation(text) ?: return null
        val file = File.createTempFile("rtl-", ".$extension", outputDir)
        file.deleteOnExit()
        file.writeText(fixed, Charsets.UTF_8)
        log.i { "loaded RTL subtitle with corrected punctuation" }
        return file.absolutePath
    }

    private suspend fun loadText(url: String, headers: Map<String, String>): String? {
        val lower = url.lowercase()
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") ->
                AutomaticSubtitleSync.downloadSubtitleBody(url = url, headers = headers)
            lower.startsWith("file:") -> readLocal(File(URI(url)))
            else -> File(url).takeIf { it.isAbsolute }?.let(::readLocal)
        }
    }

    /** Returns "vtt" or "srt" for WebVTT and SubRip text, or null for any other format. */
    internal fun textSubtitleExtension(text: String): String? {
        val trimmed = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return when {
            trimmed.startsWith("WEBVTT") -> "vtt"
            SRT_TIMING.containsMatchIn(text) -> "srt"
            else -> null
        }
    }

    private val SRT_TIMING = Regex("""\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}[ \t]*-->[ \t]*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}""")

    private fun readLocal(file: File): String? =
        file.takeIf { it.isFile }?.readBytes()?.let { SubtitleCharsetDetector.decode(it) }
}
