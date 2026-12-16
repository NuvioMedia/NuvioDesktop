package com.nuvio.app.features.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.ExternalPlayerPlatform
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_playback_external_player_app
import nuvio.composeapp.generated.resources.settings_playback_player_preference_external
import nuvio.composeapp.generated.resources.settings_playback_player_preference_internal
import org.jetbrains.compose.resources.stringResource
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopExternalPlayerSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun playerChoiceRequiresAnInstalledAppAndSurvivesReload() {
        val store = DesktopStorage.store("nuvio_player_settings")
        val keys = listOf("desktop_external_player_enabled", "desktop_external_player_id").map { ProfileScopedKey.of(it) }
        val original = keys.associateWith(store::getString)
        try {
            PlayerSettingsStorage.saveExternalPlayerEnabled(true)
            PlayerSettingsStorage.saveExternalPlayerId("uninstalled")
            PlayerSettingsRepository.onProfileChanged()
            assertFalse(PlayerSettingsRepository.uiState.value.externalPlayerEnabled)

            lateinit var internal: String
            lateinit var external: String
            lateinit var appLabel: String
            compose.setContent {
                NuvioTheme {
                    internal = stringResource(Res.string.settings_playback_player_preference_internal)
                    external = stringResource(Res.string.settings_playback_player_preference_external)
                    appLabel = stringResource(Res.string.settings_playback_external_player_app)
                    PlaybackPlayerSettings(false, PlayerSettingsRepository.uiState.collectAsState().value)
                }
            }
            compose.onNode(hasText(internal)).performClick()
            val player = ExternalPlayerPlatform.availablePlayers().lastOrNull()
            if (player == null) {
                compose.onNode(hasText(external)).assertIsNotEnabled()
                return
            }
            compose.onNode(hasText(external)).performClick()
            compose.onNode(hasText(appLabel)).performClick()
            compose.onNode(hasText(player.name) and isSelectable()).performClick()
            compose.runOnIdle {
                store.clearInMemory()
                PlayerSettingsRepository.onProfileChanged()
                assertTrue(PlayerSettingsRepository.uiState.value.externalPlayerEnabled)
                assertEquals(player.id, PlayerSettingsRepository.uiState.value.externalPlayerId)
            }
        } finally {
            original.forEach { (key, value) -> store.putString(key, value) }
            PlayerSettingsRepository.onProfileChanged()
        }
    }
}
