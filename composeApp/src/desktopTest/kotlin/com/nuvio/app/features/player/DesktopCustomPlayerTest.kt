package com.nuvio.app.features.player

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class DesktopCustomPlayerTest {
    private val request = ExternalPlayerPlaybackRequest(
        sourceUrl = "https://example.invalid/video%20clip?quality=hd&name=two",
        title = "A series",
        resumePositionMs = 12_500,
    )

    @Test
    fun customPlayerSurvivesReloadAndStaysOnThisDevice() = withPlayerFolder { folder ->
        val player = folder.binary("My player")
        val app = assertNotNull(ExternalPlayerPlatform.selectCustomPlayer(player))
        assertEquals("My player", app.name)
        assertFalse(app.supportsPlaybackOptions)
        PlayerSettingsRepository.setExternalPlayerId(app.id)
        PlayerSettingsRepository.setExternalPlayerEnabled(true)
        PlayerSettingsRepository.setExternalPlayerForwardSubtitles(true)
        val payload = PlayerSettingsStorage.exportToSyncPayload()
        assertTrue(payload.keys.none { it.startsWith("desktop_external_player") || it == "desktop_custom_player_path" })
        assertFalse(payload.toString().contains(player.path))
        PlayerSettingsStorage.replaceFromSyncPayload(JsonObject(payload + mapOf(
            "desktop_custom_player_path" to JsonPrimitive(folder.resolve("other").path),
            "desktop_external_player_id" to JsonPrimitive("other"),
            "desktop_external_player_enabled" to JsonPrimitive(false),
        )))
        DesktopStorage.store("nuvio_player_settings").clearInMemory()
        PlayerSettingsRepository.onProfileChanged()
        val state = PlayerSettingsRepository.uiState.value
        assertTrue(state.externalPlayerEnabled)
        assertFalse(state.externalPlayerForwardSubtitles)
        assertTrue(state.canOpenExternally(emptyMap()))
        assertTrue(state.canOpenExternally(mapOf("Range" to "bytes=0-")))
        assertFalse(state.canOpenExternally(mapOf("Referer" to "https://example.invalid/")))
        assertEquals(app.id, state.externalPlayerId)
        assertEquals(player.path, PlayerSettingsStorage.loadCustomPlayerPath())
        assertEquals(listOf(player.path, request.sourceUrl), command(app.id))
        assertEquals(app, ExternalPlayerPlatform.selectCustomPlayer(player))
        assertEquals(1, ExternalPlayerPlatform.availablePlayers(refresh = true).count { it.id == app.id })

        player.delete()
        assertEquals(ExternalPlayerIntentResult.NotConfigured, ExternalPlayerPlatform.buildIntent(request, app.id))
        PlayerSettingsRepository.onProfileChanged()
        assertFalse(PlayerSettingsRepository.uiState.value.externalPlayerEnabled)
    }

    @Test
    fun choosingABinaryOutsideSearchPathsKeepsItsOwnPlayerOptions() = withPlayerFolder { folder ->
        val mpv = folder.binary("mpv")
        val app = assertNotNull(ExternalPlayerPlatform.selectCustomPlayer(mpv))
        assertTrue(app.supportsPlaybackOptions)
        assertTrue(folder.name in app.name)
        assertEquals(mpv.path, command(app.id).first())
        assertTrue("--start=12.5" in command(app.id))
        assertNull(ExternalPlayerPlatform.selectCustomPlayer(folder))
        assertNull(ExternalPlayerPlatform.selectCustomPlayer(folder.resolve("missing")))
        assertNull(ExternalPlayerPlatform.selectCustomPlayer(File("relative")))
        assertEquals(mpv.path, PlayerSettingsStorage.loadCustomPlayerPath())

        val other = folder.binary("Other & viewer")
        val replacement = assertNotNull(ExternalPlayerPlatform.selectCustomPlayer(other))
        assertEquals(listOf(other.path, request.sourceUrl), command(replacement.id))
        assertEquals(ExternalPlayerIntentResult.NotConfigured, ExternalPlayerPlatform.buildIntent(request, app.id))
    }

    private fun command(id: String): List<String> {
        val result = assertIs<ExternalPlayerIntentResult.Success>(ExternalPlayerPlatform.buildIntent(request, id))
        return assertIs<DesktopPlayerIntent>(result.intent).command
    }

    private fun File.binary(name: String): File {
        val file = resolve(if (DesktopHostOs.current == DesktopHostOs.WINDOWS) "$name.exe" else name)
        file.createNewFile()
        file.setExecutable(true)
        return file
    }

    private fun withPlayerFolder(test: (File) -> Unit) {
        val folder = createTempDirectory("Player path ").toFile()
        val store = DesktopStorage.store("nuvio_player_settings")
        val keys = listOf(
            "desktop_external_player_enabled",
            "desktop_external_player_id",
            "desktop_custom_player_path",
            "external_player_forward_subtitles",
        ).map { ProfileScopedKey.of(it) }
        val original = keys.associateWith(store::getString)
        try {
            PlayerSettingsRepository.onProfileChanged()
            test(folder)
        } finally {
            original.forEach { (key, value) -> store.putString(key, value) }
            PlayerSettingsRepository.onProfileChanged()
            folder.deleteRecursively()
        }
    }
}
