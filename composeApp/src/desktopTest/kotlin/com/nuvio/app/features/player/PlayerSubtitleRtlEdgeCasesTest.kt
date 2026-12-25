package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class PlayerSubtitleRtlEdgeCasesTest {
    private fun wrapped(text: String) = "\u202B\u200F$text\u202C"
    private val timing = "00:00:01,000 --> 00:00:03,000"

    private fun checkTrack(input: String, expected: String) {
        val fixed = DesktopSubtitleRtlFix.repair(input)
        assertEquals(expected, fixed)
        assertSame(fixed, DesktopSubtitleRtlFix.repair(fixed))
    }

    @Test
    fun fullyVisualHebrewKeepsNiqqudOnItsOwnLetter() {
        val source = listOf("!םוֹלשָׁ", "ךְלֶמֶ", "ןחָבְמִ", "ףוֹס", "ץיִקַ")
        val logical = listOf("שָׁלוֹם!", "מֶלֶךְ", "מִבְחָן", "סוֹף", "קַיִץ")
        val head = "1\n$timing\n"
        val expected = head + logical.joinToString("\n", transform = ::wrapped)
        val input = head + source.joinToString("\n")
        checkTrack(input, expected)
        assertEquals(PlayerSubtitleCueParser.parse(expected), fixSubtitleSyncCuesForDisplay(PlayerSubtitleCueParser.parse(input)))
        val pointed = listOf("ךְלֶמֶ", "ךְלֶמֶ", "ךְלֶמֶ")
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.FULLY_VISUAL, PlayerSubtitleRtlFix.analyzeLines(pointed.asSequence()).reorder)
    }

    @Test
    fun visualHebrewPreservesMixedScriptRunsAndGraphemeClusters() {
        val visual = PlayerSubtitleRtlFix.Profile(reorder = PlayerSubtitleRtlFix.ReorderMode.FULLY_VISUAL)
        val tokens = listOf(
            "Café", "Cafe\u0301", "İstanbul", "ABC-12", "test@example.com", "03-555-1234",
            "2026/12/22", "20:45", "1,234.56", "١٢٫٣٤", "١٬٢٣٤", "۱۲۳", "👩‍💻", "👨‍👩‍👧‍👧", "👍🏽", "Ⓜ️", "🇮🇱",
        )
        for (token in tokens) {
            val source = "בוט $token םולש"
            assertEquals(wrapped("שלום $token טוב"), PlayerSubtitleRtlFix.fixLine(source, visual).toString(), token)
        }
    }

    @Test
    fun arabicAndHebrewPreserveCueLayoutAndMetadataAcrossFormats() {
        val cases = listOf(
            "،أهلاً" to "أهلاً،", "؟كيف حالك" to "كيف حالك؟", ".السعر ١٢٫٥٠" to "السعر ١٢٫٥٠.",
            "!مَرْحَبًا" to "مَرْحَبًا!", "...سلام" to "سلام...", "؟لماذا" to "لماذا؟",
            ".ד״ר כהן" to "ד״ר כהן.", "!שָׁלוֹם" to "שָׁלוֹם!", "?למה" to "למה?",
            ".ג׳ון אמר שלום" to "ג׳ון אמר שלום.", "!תודה 👩‍💻" to "תודה 👩‍💻!", ".ביה״ס" to "ביה״ס.",
        )
        val vtt = "WEBVTT\n\nNOTE שלום\n00:00.000 --> 00:02.000\n!مرحبا\n\n" +
            "STYLE\n::cue { font-family: 'שלום' }\n\nREGION\nid:عربي\n\nשם הדובר\n" +
            "00:01.000 --> 00:03.000 align:start position:20%\n"
        for (format in listOf("1\n$timing\n", vtt)) {
            val styles = listOf("" to "", "<i>" to "</i>", "<b><u>" to "</u></b>") +
                if (format == vtt) listOf("<v Dana>" to "</v>", "<c.red>" to "</c>") else listOf("<font color=\"#ffffff\">" to "</font>")
            for ((open, close) in styles) {
                for (eol in listOf("\n", "\r\n", "\r")) {
                    for (bom in listOf("", "\uFEFF")) {
                        fun track(fixed: Boolean): String {
                            val body = cases.joinToString("\n") { (input, output) ->
                                open + (if (fixed) wrapped(output) else input) + close
                            }
                            return bom + (format + body + "\nEnglish\n123\n\n").replace("\n", eol)
                        }
                        checkTrack(track(false), track(true))
                    }
                }
            }
        }
    }

    @Test
    fun tagsSpanningMultipleLinesStayOutsideDirectionalControls() {
        val header = "1\n$timing\n"
        checkTrack(
            header + "<i><b>.שלום\n!תודה</b></i>\n<i>؟لماذا\n!مرحبا</i>",
            header + "<i><b>" + wrapped("שלום.") + "\n" + wrapped("תודה!") + "</b></i>\n<i>" +
                wrapped("لماذا؟") + "\n" + wrapped("مرحبا!") + "</i>",
        )
    }

    @Test
    fun logicalTextWithDigitsAcronymsAndDiacriticsDoesNotMove() {
        val lines = listOf(
            "ד״ר כהן וג׳ון נפגשו ב־12:30.", "שָׁלוֹם עוֹלָם!", "טלפון 03-555-1234", "−12.5 מעלות", "סרט 4K HDR",
            "مَرْحَبًا بِالْعَالَمِ!", "السعر ١٬٢٣٤٫٥٦ ر.س.", "الساعة ۱۲:۴۵", "«أهلاً وسهلاً»", "عام 2026",
            "- السلام عليكم!", "- [موسيقى] -", "Netflix بالعربية", "שלום مرحبا", "שלום (English) 🎬",
        )
        val head = "1\n$timing\n"
        checkTrack(head + lines.joinToString("\n"), head + lines.joinToString("\n", transform = ::wrapped))
    }

    @Test
    fun shortTracksAndFirstStreamingCuesDoNotWaitForEightSamples() {
        val lines = listOf(
            "منى»، أين كنت»" to "«منى»، أين كنت",
            "«اسأل عن «علي" to "اسأل عن «علي»",
            "!انتظر قليلا" to "انتظر قليلا!",
            "?מה שלומך" to "מה שלומך?",
            "؟كيف حالك" to "كيف حالك؟",
        )
        for ((source, expected) in lines) {
            val head = "1\n$timing\n"
            checkTrack(head + source, head + wrapped(expected))
            assertEquals(wrapped(expected), PlayerSubtitleRtlFix.newSession().fixText(source).toString())
        }
        val session = PlayerSubtitleRtlFix.newSession()
        for (line in listOf("שלום", "مرحبا", "תודה", ".سلام")) session.fixText(line)
        assertEquals(wrapped("שלום."), session.fixText(".שלום").toString())
        session.reset()
        for (line in listOf("...שלום", "«نص «داخل» اقتباس»", "!שלום!", "סוף -", "«بداية", "نهاية»")) {
            assertEquals(wrapped(line), session.fixText(line).toString())
        }
    }

    @Test
    fun crlfClearBoundarySwapIsDetectedInShortAndSparseSessions() {
        val shortSession = PlayerSubtitleRtlFix.newSession()
        assertEquals(
            wrapped("مرحبا يا صديقي.") + "\r\n" + wrapped("كيف حالك"),
            shortSession.fixText(".مرحبا يا صديقي\r\nكيف حالك").toString(),
        )
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.MIXED_BOUNDARY, shortSession.profile.reorder)

        val sparseSession = PlayerSubtitleRtlFix.newSession()
        repeat(10) { sparseSession.fixText("مرحبا يا صديقي $it") }
        assertEquals(
            wrapped("مرحبا يا صديقي.") + "\r\n" + wrapped("كيف حالك"),
            sparseSession.fixText(".مرحبا يا صديقي\r\nكيف حالك").toString(),
        )
        assertEquals(
            wrapped("اسأل عن «علي»") + "\r\n" + wrapped("مرحبا"),
            sparseSession.fixText("«اسأل عن «علي\r\nمرحبا").toString(),
        )
    }

    @Test
    fun sparseHebrewTrackKeepsTitleDashesAndRepairsIsolatedPeriods() {
        val session = PlayerSubtitleRtlFix.newSession()
        val title = listOf("- סרט חדש", "מבית האולפן -")
        val source = title + List(10) { "לאן הלכת" } + ".בוקר טוב" + List(10) { "הנה אני" } + ".לילה טוב"
        val expected = source.map { wrapped(if (it.startsWith('.')) it.drop(1) + "." else it) }
        val header = "1\n$timing\n"
        checkTrack(header + source.joinToString("\n"), header + expected.joinToString("\n"))
        assertEquals(expected, source.map { session.fixText(it).toString() })
        assertEquals(PlayerSubtitleRtlFix.ReorderMode.LOGICAL, session.profile.reorder)
    }

    @Test
    fun missingBlankLineDoesNotMergeTimecodesIntoHebrewOrArabicDialogue() {
        val source = "1\n$timing\n.בוקר טוב\n2\n00:00:04,000 --> 00:00:06,000\n؟كيف حالك"
        val expected = listOf(SubtitleSyncCue(1000, 3000, wrapped("בוקר טוב.")), SubtitleSyncCue(4000, 6000, wrapped("كيف حالك؟")))
        assertEquals(expected, fixSubtitleSyncCuesForDisplay(PlayerSubtitleCueParser.parse(source)))
        assertEquals(expected, PlayerSubtitleCueParser.parse(DesktopSubtitleRtlFix.repair(source)))
    }

    @Test
    fun invalidAndZeroLengthCuesStayUntouchedAndDoNotBiasTheTrack() {
        val invalid = "1\n17:08:08,296 --> 00:05:23,600\n!انتظر قليلا\n\n" +
            "2\n00:01:00,000 --> 00:01:00,000\n?מה שלומך\n\n"
        val head = invalid + "3\n$timing\n"
        checkTrack(head + ".שלום", head + wrapped(".שלום"))
    }

    @Test
    fun dialogueDashesAreRecognizedBeforeSamplingSlowsDown() {
        val session = PlayerSubtitleRtlFix.newSession()
        for (line in listOf(".سلام", ".تفضل") + List(8) { "مرحباً" }) session.fixText(line)
        val pair = "كيف حالك؟ -\nبخير -"
        assertEquals(wrapped("- كيف حالك؟") + "\n" + wrapped("- بخير"), session.fixText(pair).toString())
    }

    @Test
    fun completedLogicalSampleDoesNotChangeOnOneAmbiguousLine() {
        val session = PlayerSubtitleRtlFix.newSession()
        repeat(700) { session.fixText("שלום עולם") }
        assertEquals(wrapped(".טקסט מקורי"), session.fixText(".טקסט מקורי").toString())
        assertEquals(700, session.sampleCount)
    }

    @Test
    fun legacyCharsetsLanguageAliasesAndUnicodeBom() {
        val hebrew = "שלום לכולם, ברוכים הבאים לעולם הקולנוע!"
        val arabic = "أهلاً وسهلاً بكم في عالم السينما!"
        for ((line, charset, hints) in listOf(
            Triple(hebrew, "windows-1255", listOf("he", "heb", "iw", "he-IL")),
            Triple(arabic, "windows-1256", listOf("ar", "ara", "ar-SA", "ar_EG")),
        )) {
            val text = "1\n$timing\n$line"
            val bytes = text.toByteArray(Charset.forName(charset))
            for (hint in hints) {
                assertEquals(text, SubtitleCharsetDetector.decode(bytes, languageHint = hint), hint)
                for (unicode in listOf(Charsets.UTF_8, Charsets.UTF_16BE, Charsets.UTF_16LE)) {
                    val marked = ("\uFEFF" + text).toByteArray(unicode)
                    assertEquals(text, SubtitleCharsetDetector.decode(marked, languageHint = hint))
                }
            }
        }
        val mojibake = hebrew.toByteArray(Charset.forName("windows-1255")).toString(Charsets.ISO_8859_1)
        assertEquals(hebrew, SubtitleCharsetDetector.decode(mojibake.encodeToByteArray(), languageHint = "he"))
    }
}
