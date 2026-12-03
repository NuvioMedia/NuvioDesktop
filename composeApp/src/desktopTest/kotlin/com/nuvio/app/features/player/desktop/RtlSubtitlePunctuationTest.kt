package com.nuvio.app.features.player.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RtlSubtitlePunctuationTest {

    private fun srt(vararg cues: String): String =
        cues.mapIndexed { index, text ->
            "${index + 1}\n00:00:0$index,000 --> 00:00:0${index + 1},000\n$text\n"
        }.joinToString("\n")

    @Test
    fun movesPunctuationBackToTheEndOfReversedLines() {
        val input = srt("?היי, מה נשמע", ".יופי. נראה לי שזה טוב", "!?באמת")
        val expected = srt("היי, מה נשמע?", "יופי. נראה לי שזה טוב.", "באמת?!")

        assertEquals(expected, RtlSubtitlePunctuation.fixReversedPunctuation(input))
    }

    @Test
    fun movesDialogueDashesBackToTheStart() {
        val input = srt("?מי זה -\n!אני -", ".בסדר")
        val expected = srt("- מי זה?\n- אני!", "בסדר.")

        assertEquals(expected, RtlSubtitlePunctuation.fixReversedPunctuation(input))
    }

    @Test
    fun leavesCorrectlyWrittenFilesUntouched() {
        val input = srt("היי, מה נשמע?", "- מי זה?\n- אני!", "...ואז הוא הלך", "יופי.", "אמרתי ש-")

        assertNull(RtlSubtitlePunctuation.fixReversedPunctuation(input))
    }

    @Test
    fun leavesCorrectLinesInsideAReversedFileUntouched() {
        val input = srt("?היי, מה נשמע", ".יופי", ".נראה לי", "זה בסדר.")
        val expected = srt("היי, מה נשמע?", "יופי.", "נראה לי.", "זה בסדר.")

        assertEquals(expected, RtlSubtitlePunctuation.fixReversedPunctuation(input))
    }

    @Test
    fun keepsMarkupLineBreaksAndNumbers() {
        val input = srt("<i>?היי, מה נשמע</i>\r", "{\\an8}.יש לי 3 תפוחים (ירוקים)\r")
        val expected = srt("<i>היי, מה נשמע?</i>\r", "{\\an8}יש לי 3 תפוחים (ירוקים).\r")

        assertEquals(expected, RtlSubtitlePunctuation.fixReversedPunctuation(input))
    }

    @Test
    fun fixesArabicAndPersianLines() {
        val input = srt(".مرحبا بك", "!شكرا -", ".سلام دوست من", "?حالت چطوره")
        val expected = srt("مرحبا بك.", "- شكرا!", "سلام دوست من.", "حالت چطوره?")

        assertEquals(expected, RtlSubtitlePunctuation.fixReversedPunctuation(input))
    }

    @Test
    fun leavesCorrectlyWrittenArabicUntouched() {
        val input = srt("كيف حالك؟", "مرحبا بك.", "- شكرا!")

        assertNull(RtlSubtitlePunctuation.fixReversedPunctuation(input))
    }

    @Test
    fun ignoresNonRtlAssAndDirectionMarkedText() {
        assertNull(RtlSubtitlePunctuation.fixReversedPunctuation(srt("?Hello", ".World")))
        assertNull(
            RtlSubtitlePunctuation.fixReversedPunctuation(
                "[Script Info]\n\n[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,?היי\nDialogue: 0,0:00:02.00,0:00:03.00,Default,,0,0,0,,.יופי\n",
            ),
        )
        assertNull(RtlSubtitlePunctuation.fixReversedPunctuation(srt("\u200F?היי", "\u200F.יופי")))
    }
}
