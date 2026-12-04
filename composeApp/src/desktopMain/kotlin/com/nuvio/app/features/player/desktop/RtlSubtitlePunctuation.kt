package com.nuvio.app.features.player.desktop

/**
 * Repairs right-to-left (Hebrew, Arabic, Persian, ...) SRT/VTT files whose sentence punctuation was
 * moved to the wrong end of each line.
 *
 * Many RTL subtitle files are authored for players that lay out every line left-to-right. To make
 * them look right there, the translator stores `?היי, מה נשמע` instead of `היי, מה נשמע?` and
 * `?מי זה -` instead of `- מי זה?`. libmpv lays out RTL lines right-to-left, so those files show
 * the question mark, period and dialogue dash on the wrong side.
 *
 * Correctly written files must stay untouched, so the whole file is classified first: it is only
 * rewritten when most of its RTL lines start with sentence punctuation instead of ending with it.
 * In such a file each line has its leading and trailing punctuation runs swapped, the same
 * transformation the Android player applies to addon subtitles.
 */
internal object RtlSubtitlePunctuation {

    private const val MIN_REVERSED_LINES = 2

    private enum class LineKind { Reversed, Normal, Neutral }

    private class LineParts(val prefix: String, val core: String, val suffix: String)

    /** Returns the corrected file text, or null when the file needs no correction. */
    fun fixReversedPunctuation(text: String): String? {
        if (text.none(::isRtlLetter)) return null
        if (looksLikeAss(text)) return null

        val lines = text.split('\n')
        val parts = lines.map(::splitLine)
        var reversed = 0
        var normal = 0
        for (part in parts) {
            when (part?.let { classify(it.core) }) {
                LineKind.Reversed -> reversed++
                LineKind.Normal -> normal++
                else -> Unit
            }
        }
        if (reversed < MIN_REVERSED_LINES || reversed <= normal) return null

        var changed = false
        val fixed = lines.mapIndexed { index, line ->
            val part = parts[index] ?: return@mapIndexed line
            when (classify(part.core)) {
                LineKind.Normal -> return@mapIndexed line
                // An ambiguous line is only trusted to follow the file when it carries punctuation;
                // a lone dash glued to a word ("אמרתי ש-") is a cut-off word, not a reversed dash.
                LineKind.Neutral -> if (!hasAnyPunctuationRun(part.core)) return@mapIndexed line
                LineKind.Reversed -> Unit
            }
            val core = swapPunctuationRuns(part.core) ?: return@mapIndexed line
            changed = true
            part.prefix + core + part.suffix
        }
        return if (changed) fixed.joinToString("\n") else null
    }

    /**
     * Splits a subtitle line into leading markup/whitespace, the text itself and trailing
     * markup/whitespace (including a `\r`). Returns null for lines that are not RTL text or that
     * already carry explicit direction marks.
     */
    private fun splitLine(line: String): LineParts? {
        var start = 0
        var end = line.length
        while (start < end) {
            val skipped = skipMarkupForward(line, start, end)
            if (skipped == start) break
            start = skipped
        }
        while (end > start) {
            val skipped = skipMarkupBackward(line, start, end)
            if (skipped == end) break
            end = skipped
        }
        if (start >= end) return null
        val core = line.substring(start, end)
        if (core.none(::isRtlLetter) || core.any(::isDirectionMark)) return null
        return LineParts(line.substring(0, start), core, line.substring(end))
    }

    private fun skipMarkupForward(line: String, from: Int, end: Int): Int {
        val c = line[from]
        if (c.isWhitespace()) return from + 1
        val close = when (c) {
            '<' -> '>'
            '{' -> '}'
            else -> return from
        }
        val closeIndex = line.indexOf(close, from + 1)
        return if (closeIndex in from + 1 until end) closeIndex + 1 else from
    }

    private fun skipMarkupBackward(line: String, start: Int, to: Int): Int {
        val c = line[to - 1]
        if (c.isWhitespace()) return to - 1
        val open = when (c) {
            '>' -> '<'
            '}' -> '{'
            else -> return to
        }
        val openIndex = line.lastIndexOf(open, to - 2)
        return if (openIndex >= start) openIndex else to
    }

    private fun classify(core: String): LineKind {
        val lead = leadingRunLength(core)
        val trail = trailingRunLength(core, lead)
        val leadRun = core.substring(0, lead)
        val trailRun = core.substring(core.length - trail)

        val leadPunct = hasSentencePunctuation(leadRun)
        val trailPunct = hasSentencePunctuation(trailRun)
        val leadDash = leadRun.startsWith('-')
        // A dash glued to the last word ("אמרתי ש-") is a cut-off word, not a dialogue dash.
        val trailDash = trailRun.endsWith('-') && trailRun.trimEnd('-').endsWith(' ')

        var reversedScore = 0
        var normalScore = 0
        if (leadPunct && !trailPunct) reversedScore++
        if (trailPunct && !leadPunct) normalScore++
        if (trailDash && !leadDash) reversedScore++
        if (leadDash && !trailDash) normalScore++
        return when {
            reversedScore > normalScore -> LineKind.Reversed
            normalScore > reversedScore -> LineKind.Normal
            else -> LineKind.Neutral
        }
    }

    /** Moves the trailing punctuation run to the front and the leading one to the end. */
    private fun swapPunctuationRuns(core: String): String? {
        val lead = leadingRunLength(core)
        val trail = trailingRunLength(core, lead)
        if (lead == 0 && trail == 0) return null
        val middle = core.substring(lead, core.length - trail)
        if (middle.none(::isRtlLetter)) return null
        val leadRun = core.substring(0, lead)
        val trailRun = core.substring(core.length - trail)
        val swapped = trailRun.reversed() + middle + leadRun.reversed()
        return swapped.takeIf { it != core }
    }

    private fun hasAnyPunctuationRun(core: String): Boolean {
        val lead = leadingRunLength(core)
        val trail = trailingRunLength(core, lead)
        return (core.substring(0, lead) + core.substring(core.length - trail)).any { it in SENTENCE_PUNCTUATION }
    }

    private fun leadingRunLength(core: String): Int {
        var i = 0
        while (i < core.length && isRunChar(core[i])) i++
        return i
    }

    private fun trailingRunLength(core: String, leadLength: Int): Int {
        var i = core.length
        while (i > leadLength && isRunChar(core[i - 1])) i--
        return core.length - i
    }

    /**
     * True when the run holds a sentence mark. An ellipsis on its own is ambiguous (a correct line may
     * open with one to continue the previous cue), so it does not count as evidence either way.
     */
    private fun hasSentencePunctuation(run: String): Boolean {
        val marks = run.filter { it in SENTENCE_PUNCTUATION }
        if (marks.isEmpty()) return false
        val isEllipsis = marks.all { it == '.' || it == '\u2026' } && (marks.length >= 2 || marks == "\u2026")
        return !isEllipsis
    }

    private fun isRunChar(c: Char): Boolean = c in SENTENCE_PUNCTUATION || c == '-' || c == ' '

    private fun isRtlLetter(c: Char): Boolean {
        if (!c.isLetter()) return false
        val direction = Character.getDirectionality(c)
        return direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            direction == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
    }

    private fun isDirectionMark(c: Char): Boolean =
        c == '\u061C' || c == '\u200E' || c == '\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    private fun looksLikeAss(text: String): Boolean =
        text.contains("[Script Info]", ignoreCase = true) || text.contains("\nDialogue:")

    // Arabic ؟ ؛ ۔ are strong RTL characters that bidi already places correctly; the Arabic comma is not.
    private val SENTENCE_PUNCTUATION = setOf('.', ',', '?', '!', ':', ';', '\u2026', '\u060C')
}
