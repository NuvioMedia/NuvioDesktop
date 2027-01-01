package com.nuvio.app.core.ui

import com.nuvio.app.features.player.desktop.DesktopHostOs
import kotlin.test.Test
import kotlin.test.assertEquals

class FlagTextTest {
    private val spain = "\uD83C\uDDEA\uD83C\uDDF8"
    private val france = "\uD83C\uDDEB\uD83C\uDDF7"

    @Test
    fun stylesEachFlagOnWindowsOnly() {
        val styled = withFlagGlyphs("A $spain$france B")
        val expected = if (DesktopHostOs.current == DesktopHostOs.WINDOWS) listOf(2 to 6, 6 to 10) else emptyList()

        assertEquals("A $spain$france B", styled.text)
        assertEquals(expected, styled.spanStyles.map { it.start to it.end })
    }

    @Test
    fun leavesTextWithoutFlagsUnstyled() {
        assertEquals(emptyList(), withFlagGlyphs("ES GB \uD83C\uDF10").spanStyles)
    }
}
