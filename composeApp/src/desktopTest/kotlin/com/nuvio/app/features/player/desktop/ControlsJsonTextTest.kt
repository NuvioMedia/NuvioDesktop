package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.PlayerControlPartyMember
import com.nuvio.app.features.player.PlayerControlPartyState
import com.nuvio.app.features.player.PlayerControlSourceItem
import com.nuvio.app.features.player.PlayerControlsState
import com.nuvio.app.features.player.initial
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.CharBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ControlsJsonTextTest {
    @Test
    fun streamTextCutInsideAnEmojiKeepsTheControlsState() {
        val json = PlayerControlsState(
            title = "Movie",
            sourceItems = listOf(
                PlayerControlSourceItem(
                    index = 0,
                    filterId = "addon",
                    label = "1080p \uD83C",
                    subtitle = "\uDFAC 2 GB",
                    addonName = "Addon 🎬",
                    isCurrent = false,
                ),
            ),
        ).toControlsJson(isFullscreen = false, onImageReady = {})

        val state = decodeAsBridge(json)
        val source = state.getValue("sourceItems").jsonArray.single().jsonObject
        assertEquals("Movie", state.getValue("title").jsonPrimitive.content)
        assertEquals("1080p �", source.getValue("label").jsonPrimitive.content)
        assertEquals("� 2 GB", source.getValue("subtitle").jsonPrimitive.content)
        assertEquals("Addon 🎬", source.getValue("addonName").jsonPrimitive.content)
    }

    @Test
    fun partyTextCutInsideAnEmojiKeepsTheControlsState() {
        val json = PlayerControlsState(
            party = PlayerControlPartyState(profile = PlayerControlPartyMember(initial = "\uD83C")),
        ).toControlsJson(isFullscreen = false, onImageReady = {})

        val profile = decodeAsBridge(json).getValue("party").jsonObject.getValue("profile").jsonObject
        assertEquals("�", profile.getValue("initial").jsonPrimitive.content)
    }

    @Test
    fun validTextIsNotChanged() {
        val text = "Ação 🎬 🇵🇹"
        assertSame(text, text.replaceLoneSurrogates())
    }

    @Test
    fun profileInitialKeepsAWholeEmoji() {
        assertEquals("🎬", " 🎬 Movies".initial())
        assertEquals("A", " ana".initial())
        assertEquals("", " ".initial())
    }

    // Strict like the macOS and Linux bridges: throws when the text is not valid UTF-16.
    private fun decodeAsBridge(json: String) =
        Json.parseToJsonElement(
            Charsets.UTF_8.decode(Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(json))).toString(),
        ).jsonObject
}
