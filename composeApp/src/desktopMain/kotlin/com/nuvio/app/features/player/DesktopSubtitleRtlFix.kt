package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.AutoSyncSubtitleCueParser

/**
 * mpv loads a file, not parsed cues. Only splice the repaired text into the original
 * SRT/WebVTT so timestamps, cue identifiers, layout, comments and line endings survive.
 */
internal object DesktopSubtitleRtlFix {
    fun repair(text: String): String {
        if (!PlayerSubtitleRtlFix.containsStrongRtl(text)) return text
        val lines = cueLines(text)
        if (lines.isEmpty()) return text
        val profile = PlayerSubtitleRtlFix.analyzeLines(lines.asSequence().map { it.body })
        var copied = 0
        var out: StringBuilder? = null
        for (line in lines) {
            val fixed = PlayerSubtitleRtlFix.fixLine(line.body, profile)
            if (fixed === line.body) continue
            val restored = line.restoreFormatting(fixed) ?: continue
            val target = out ?: StringBuilder(text.length).also { out = it }
            target.append(text, copied, line.start)
            target.append(restored)
            copied = line.end
        }
        return out?.append(text, copied, text.length)?.toString() ?: text
    }

    private data class CueLine(
        val start: Int,
        val end: Int,
        val body: String,
        val styles: List<Pair<String, String>> = emptyList(),
    ) {
        // Keep the original line if an inline style can no longer be placed unambiguously.
        fun restoreFormatting(fixed: CharSequence): CharSequence? {
            if (styles.isEmpty()) return fixed
            val out = StringBuilder(fixed.length)
            var cursor = 0
            for ((plain, styled) in styles) {
                val index = fixed.indexOf(plain, cursor)
                if (index < 0 || index != fixed.lastIndexOf(plain)) return null
                out.append(fixed, cursor, index).append(styled)
                cursor = index + plain.length
            }
            return out.append(fixed, cursor, fixed.length)
        }
    }

    private fun parseLine(start: Int, line: String): CueLine? {
        if ('<' !in line) return CueLine(start, start + line.length, line)
        var from = 0
        var to = line.length
        // Keep whole-line tags outside the controls. Tag names and attributes must not
        // enter the mixed Latin/RTL run classifier.
        while (from < to) {
            val open = openingTag.matchAt(line, from) ?: break
            val close = "</" + open.groupValues[1] + ">"
            val closing = line.indexOf(close, from, ignoreCase = true)
            if (closing >= 0) {
                if (closing + close.length != to) break
                to = closing
            }
            from = open.range.last + 1
        }
        // A style can start on a previous cue line. Leave its closing tags outside the
        // directional wrapper without consuming a style that starts inside this line.
        val firstTag = line.indexOf('<', from)
        if (firstTag in from until to && closingTags.matches(line.substring(firstTag, to))) {
            to = firstTag
        }
        if (from >= to) return null
        val styles = mutableListOf<Pair<String, String>>()
        val body = inlineStyle.replace(line.substring(from, to)) { match ->
            val value = match.groupValues[2]
            styles += value to match.value
            value
        }
        if ('<' in body || '>' in body) return null
        return CueLine(start + from, start + to, body, styles)
    }

    private fun cueLines(text: String): List<CueLine> {
        val lines = ArrayList<CueLine>()
        val webVtt = text.removePrefix("\uFEFF").startsWith("WEBVTT")
        var inCue = false
        var metadata = false
        var first = true
        var pos = if (text.startsWith('\uFEFF')) 1 else 0
        while (pos < text.length) {
            val start = pos
            while (pos < text.length && text[pos] != '\r' && text[pos] != '\n') pos++
            val end = pos
            if (text.getOrNull(pos) == '\r') pos++
            if (text.getOrNull(pos) == '\n') pos++
            val line = text.substring(start, end)
            if (line.isBlank()) {
                first = true
                metadata = false
                inCue = false
                continue
            }
            if (first && webVtt) {
                metadata = line.substringBefore(' ').substringBefore('\t') in metadataHeaders
            }
            first = false
            if (metadata) continue
            val timing = AutoSyncSubtitleCueParser.parseStartEndTimeMsRange(text, start, end)
            if (timing != null) {
                inCue = timing.second > timing.first
            } else if (inCue && PlayerSubtitleRtlFix.containsStrongRtl(line)) {
                parseLine(start, line)?.let(lines::add)
            }
        }
        return lines
    }

    private val metadataHeaders = setOf("WEBVTT", "STYLE", "REGION", "NOTE")
    private val openingTag = Regex("""<([a-zA-Z]+)(?:[.\s][^<>]*)?>""")
    private val closingTags = Regex("""(?:</[a-zA-Z]+>)+""")
    private val inlineStyle = Regex("""<([a-zA-Z]+)(?:[.\s][^<>]*)?>([^<>]+)</\1>""", RegexOption.IGNORE_CASE)
}

// mpv receives serialized subtitle markup, without Media3 styling spans.
internal fun newStyledRtlBuilder(source: CharSequence): PlayerSubtitleRtlFix.ReplaceableAppendable? = null
