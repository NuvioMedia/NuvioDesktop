package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.SubtitleStyleState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmbeddedSubtitleRtlFixTest {
    private val subtitles = EmbeddedSubtitleRtlFix()
    private val lines = "ديان»، خطرت لي مجدداً تلك الفكرة»\n«ماذا حدث حقاً بين «مارلين مونرو\n«العميل الخاص «دايل كوبر"

    private fun update(text: String, sid: String = "1", external: Boolean = false, codec: String = "subrip"): String? {
        subtitles.update { property ->
            when (property) {
                "sid" -> sid
                "current-tracks/sub/external" -> if (external) "yes" else "no"
                "current-tracks/sub/codec" -> codec
                "sub-text" -> text
                else -> error(property)
            }
        }
        return subtitles.replacement
    }

    @Test
    fun onlyChangedVisualCuesUseTheOverlayAndTrackSwitchResetsDetection() {
        assertNull(update("English"))
        val fixed = requireNotNull(update(lines))
        assertTrue("«ديان»،" in fixed)
        assertTrue("العميل الخاص «دايل كوبر»" in fixed)
        assertEquals(fixed, update(lines))
        assertNull(update(""))
        assertEquals("\u202B\u200Fسلام.\u202C", update(".سلام"))
        assertNull(update("«ديان»"))
        assertNull(update(".سلام", sid = "2"))
        assertNull(update("שלום", sid = "2"))
        assertNull(update(lines, sid = "no"))
    }

    @Test
    fun trackMetadataCanArriveAfterTheTrackId() {
        val hebrew = "םולש\nךלמ\nןחבמ"
        assertNull(update(hebrew, codec = ""))
        assertEquals("\u202B\u200Fשלום\u202C\n\u202B\u200Fמלך\u202C\n\u202B\u200Fמבחן\u202C", update(hebrew))
        assertNull(update("שלום", sid = "2"))
    }

    @Test
    fun ignoresExternalStyledAndBitmapSubtitles() {
        assertNull(update(lines, external = true))
        assertNull(update(lines, sid = "2", codec = "ass"))
        assertNull(update(lines, sid = "3", codec = "hdmv_pgs_subtitle"))
        assertTrue(update(lines, sid = "4", codec = "webvtt") != null)
        subtitles.reset()
        assertNull(subtitles.replacement)
    }

    @Test
    fun overlayUsesPlayerStyleAndEscapesLiteralAssCommands() {
        val text = "سلام\n{\\p1}مرحبا\\N"
        val overlay = SubtitleStyleState(fontSizeSp = 21, bold = true).rtlOverlay(text, 1920, 1080, "sans-serif")
        assertTrue("\\pos(640,621)" in overlay)
        assertTrue("\\fs63.0\\b1" in overlay)
        assertTrue("سلام\\N\\{" in overlay)
        assertFalse("{\\p1}" in overlay)
        assertFalse(overlay.endsWith("\\N"))
        assertFalse('\n' in overlay)
    }
}
