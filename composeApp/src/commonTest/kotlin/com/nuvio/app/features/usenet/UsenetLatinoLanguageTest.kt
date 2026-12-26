package com.nuvio.app.features.usenet

import kotlin.test.Test
import kotlin.test.assertEquals

class UsenetLatinoLanguageTest {
    private fun shown(tag: String) = StreamRankingFacts.languagesOf("2024.1080p.WEB-DL.$tag")

    @Test
    fun `latin american spanish is shown as lat`() {
        listOf("Latino", "Spanish.Latino", "es-419", "LATAM", "LAT").forEach { tag ->
            assertEquals(setOf("lat"), shown(tag), tag)
        }
    }

    @Test
    fun `spain is shown when the name asks for it`() {
        assertEquals(setOf("es", "lat"), shown("Latino.Castellano"))
        assertEquals(setOf("es"), shown("Spanish"))
    }

    @Test
    fun `ranking still counts latin american releases as spanish`() {
        assertEquals(setOf("es"), StreamRankingFacts.parse("Movie.2024.1080p.Spanish.Latino").languages)
    }
}
