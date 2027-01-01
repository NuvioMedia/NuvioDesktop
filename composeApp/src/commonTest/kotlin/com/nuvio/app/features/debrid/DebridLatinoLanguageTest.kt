package com.nuvio.app.features.debrid

import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals

class DebridLatinoLanguageTest {
    private fun languages(name: String) = DebridStreamMetadata.facts(
        StreamItem(name = name, addonName = "addon", addonId = "addon"),
        DebridStreamPreferences(),
    ).languages

    @Test
    fun `latin american spanish is not reported as spanish from spain`() {
        listOf("Latino", "Español Latino", "Spanish Latino", "es-419", "LATAM", "LAT", "Latinoamericano")
            .forEach { tag ->
                assertEquals(listOf(DebridStreamLanguage.LA), languages("Movie 2024 1080p $tag"), tag)
            }
    }

    @Test
    fun `spain is kept when the name asks for it`() {
        listOf("Latino Castellano", "Latino ESP", "es-ES es-419").forEach { tag ->
            assertEquals(
                setOf(DebridStreamLanguage.ES, DebridStreamLanguage.LA),
                languages("Movie 2024 1080p $tag").toSet(),
                tag,
            )
        }
        listOf("Spanish", "Castellano").forEach { tag ->
            assertEquals(listOf(DebridStreamLanguage.ES), languages("Movie 2024 1080p $tag"), tag)
        }
    }

    @Test
    fun `latin american spanish is labelled LAT`() {
        assertEquals("LAT", DebridStreamFormatter().languageEmoji("la"))
    }
}
