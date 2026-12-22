package com.nuvio.app.features.player

import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import com.nuvio.app.features.streams.StreamSubtitle
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.Charset
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DesktopSubtitleRtlFixTest {
    private fun wrapped(text: String) = "\u202B\u200F$text\u202C"

    private val timing = "00:03:12,000 --> 00:03:15,000"
    private val visual = listOf(
        "ديان»، خطرت لي مجدداً تلك الفكرة»",
        "«ماذا حدث حقاً بين «مارلين مونرو",
        "«العميل الخاص «دايل كوبر",
        "،دونا» كانت معها بالشريط»...",
        "\"لـ\"دعوة إلى الحب",
        "{\\a6}«العميل الخاص «دايل كوبر",
    )
    private val logical = listOf(
        "«ديان»، خطرت لي مجدداً تلك الفكرة",
        "ماذا حدث حقاً بين «مارلين مونرو»",
        "العميل الخاص «دايل كوبر»",
        "«دونا» كانت معها بالشريط،...",
        "لـ\"دعوة إلى الحب\"",
        "{\\a6}العميل الخاص «دايل كوبر»",
    )

    private fun srt(lines: List<String>) = "1\r\n$timing\r\n" + lines.joinToString("\r\n") + "\r\n\r\n"

    @Test
    fun arabicCuesAndPreviewUseTheSameTrackProfile() {
        val source = srt(visual)
        val expected = srt(logical.map(::wrapped))
        val fixed = DesktopSubtitleRtlFix.repair(source)
        assertEquals(expected, fixed)
        assertSame(fixed, DesktopSubtitleRtlFix.repair(fixed))
        val preview = fixSubtitleSyncCuesForDisplay(PlayerSubtitleCueParser.parse(source))
        assertEquals(PlayerSubtitleCueParser.parse(expected), preview)
        assertSame(preview, fixSubtitleSyncCuesForDisplay(preview))
    }

    @Test
    fun styleTagsStayOnTheSpeakerAndName() {
        val input = srt(visual.take(3) + listOf("«العميل الخاص «<b>دايل كوبر</b>", "<i>ديان</i>»، خطرت لي مجدداً تلك الفكرة»"))
        val styled = listOf("العميل الخاص «<b>دايل كوبر</b>»", "«<i>ديان</i>»، خطرت لي مجدداً تلك الفكرة")
        val expected = srt((logical.take(3) + styled).map(::wrapped))
        assertEquals(expected, DesktopSubtitleRtlFix.repair(input))
        assertSame(expected, DesktopSubtitleRtlFix.repair(expected))
    }

    @Test
    fun webVttOnlyRepairsCueText() {
        val header = "\uFEFFWEBVTT\n\nNOTE مثال\n00:00.000 --> 00:03.000\n.سلام\n\n" +
            "STYLE\n::cue { font-family: 'مثال' }\n\nاسم\n00:03.000 --> 00:04.000 align:start\n"
        val input = header + "<i>םולש</i>\nךלמ\nןחבמ\nEnglish\n"
        val expected = header + "<i>" + wrapped("שלום") + "</i>\n" + wrapped("מלך") + "\n" + wrapped("מבחן") + "\nEnglish\n"
        assertEquals(expected, DesktopSubtitleRtlFix.repair(input))
    }

    @Test
    fun correctlyOrderedDialogueAndLtrTextArePreserved() {
        val ltr = srt(listOf("English", "Türkçe", "123"))
        assertSame(ltr, DesktopSubtitleRtlFix.repair(ltr))
        val lines = listOf("- שלום, מה שלומך?", "وعائلة «كيندي»؟", "Netflix الأصلي")
        assertEquals(srt(lines.map(::wrapped)), DesktopSubtitleRtlFix.repair(srt(lines)))
        val malformed = "عنوان\n\nلا تغير هذا النص"
        assertSame(malformed, DesktopSubtitleRtlFix.repair(malformed))
    }

    @Test
    fun localLegacyFileIsUnchangedAndTemporaryCopyIsReleased() = runBlocking {
        val original = Files.createTempFile("rtl sample", ".srt").toFile()
        val bytes = srt(visual).toByteArray(Charset.forName("windows-1256"))
        original.writeBytes(bytes)
        val loader = DesktopSubtitleLoader(this) { StreamSubtitle(it, "ara") }
        try {
            val loaded = CompletableDeferred<File>()
            loader.load(original.toURI().toASCIIString()) { loaded.complete(File(it)) }
            val copy = withTimeout(5_000) { loaded.await() }
            assertEquals(srt(logical.map(::wrapped)), copy.readText())
            assertTrue(original.readBytes().contentEquals(bytes))
            loader.clear()
            withTimeout(5_000) { while (copy.exists()) kotlinx.coroutines.delay(10) }
            assertFalse(copy.exists())
        } finally {
            loader.clear()
            original.delete()
        }
        Unit
    }

    @Test
    fun addonResponseUsesItsHeadersAndCharsetAndIsNotFetchedTwice() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = java.util.concurrent.atomic.AtomicInteger()
        server.createContext("/track") { exchange ->
            requests.incrementAndGet()
            val bytes = srt(visual).toByteArray(Charset.forName("windows-1256"))
            val status = if (exchange.requestHeaders.getFirst("X-Track") == "demo") 200 else 403
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val loader = DesktopSubtitleLoader(this) { StreamSubtitle(it, "ar", headers = mapOf("X-Track" to "demo")) }
        try {
            val result = CompletableDeferred<String>()
            loader.load("http://127.0.0.1:" + server.address.port + "/track") { result.complete(it) }
            val path = withTimeout(10_000) { result.await() }
            assertTrue(File(path).isFile)
            assertEquals(srt(logical.map(::wrapped)), File(path).readText())
            assertEquals(1, requests.get())
        } finally {
            loader.clear()
            server.stop(0)
        }
    }

    @Test
    fun nestedSameNameTagsKeepWholeLineMarkupOutsideDirectionalControls() {
        val open = "<font face=\"Adobe Arabic\"><font size=\"26\"><b>"
        val close = "</b></font></font>"
        val input = "1\n$timing\n$open.فريرن$close\n\n2\n00:03:16,000 --> 00:03:18,000\n$open!يا للانتهازية$close\n\n3\n00:03:19,000 --> 00:03:21,000\n$open.انتهى كل شيء$close\n"
        val expected = "1\n$timing\n$open${wrapped("فريرن.")}$close\n\n2\n00:03:16,000 --> 00:03:18,000\n$open${wrapped("يا للانتهازية!")}$close\n\n3\n00:03:19,000 --> 00:03:21,000\n$open${wrapped("انتهى كل شيء.")}$close\n"
        assertEquals(expected, DesktopSubtitleRtlFix.repair(input))
        assertSame(expected, DesktopSubtitleRtlFix.repair(expected))
    }

    @Test
    fun doubleEncodedArabicUtf8IncludingC1BytesIsRecovered() {
        val original = "1\n$timing\n<font face=\"Adobe Arabic\"><font size=\"26\"><b>.فريرن، انتهى كل شيء</b></font></font>\n"
        val utf8Bytes = original.encodeToByteArray()
        val mojibake = buildString(utf8Bytes.size) {
            for (b in utf8Bytes) {
                val u = b.toInt() and 0xFF
                append(
                    when (u) {
                        0x81, 0x8D, 0x8F, 0x90, 0x9D -> u.toChar()
                        else -> String(byteArrayOf(b), Charset.forName("windows-1252"))
                    }
                )
            }
        }
        val decoded = SubtitleCharsetDetector.decode(mojibake.encodeToByteArray(), languageHint = "ara")
        assertEquals(original, decoded)
        // Normal UTF-8 Western European text must remain untouched.
        val french = "1\n$timing\nCafé déjà vu — ça va ?"
        assertEquals(french, SubtitleCharsetDetector.decode(french.encodeToByteArray(), languageHint = "fra"))
    }

    @Test
    fun switchingToStyledAssCancelsPreviousRequest() = runBlocking {
        val loader = DesktopSubtitleLoader(this) { null }
        val attached = mutableListOf<String>()
        loader.load("https://example.invalid/subtitles.srt") { attached += it }
        loader.load("show.ass") { attached += it }
        kotlinx.coroutines.yield()
        assertEquals(listOf("show.ass"), attached)
    }
}
