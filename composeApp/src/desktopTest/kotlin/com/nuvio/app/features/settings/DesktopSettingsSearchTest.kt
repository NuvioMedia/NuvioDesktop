package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.nuvio.app.controller.controllerInputEnabled
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.ui.DesktopEscapeShortcut
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.automaticPosterResolution
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_advanced_controller_input
import nuvio.composeapp.generated.resources.settings_playback_decoder_priority
import nuvio.composeapp.generated.resources.settings_poster_resolution
import nuvio.composeapp.generated.resources.settings_poster_resolution_auto
import nuvio.composeapp.generated.resources.settings_poster_resolution_original
import org.jetbrains.compose.resources.stringResource
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DesktopSettingsSearchTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun searchFindsPosterResolutionAndSavesTheDevicePreference() {
        val original = automaticPosterResolution
        lateinit var title: String
        lateinit var automatic: String
        lateinit var full: String
        compose.setContent {
            NuvioTheme {
                title = stringResource(Res.string.settings_poster_resolution)
                automatic = stringResource(Res.string.settings_poster_resolution_auto)
                full = stringResource(Res.string.settings_poster_resolution_original)
                SettingsScreen()
            }
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(title)
            compose.onNode(hasText(title) and !hasSetTextAction()).performClick()
            for (enabled in listOf(!original, original)) {
                compose.onNode(hasText(if (enabled) automatic else full)).performScrollTo().performClick()
                compose.runOnIdle {
                    assertEquals(enabled, automaticPosterResolution)
                    assertEquals(enabled, DesktopStorage.store("nuvio_desktop_posters").getBoolean("automatic_resolution"))
                }
            }
        } finally {
            automaticPosterResolution = original
        }
    }

    @Test
    fun searchFindsTheControllerSwitchAndSavesChanges() {
        val original = controllerInputEnabled
        lateinit var title: String
        compose.setContent {
            NuvioTheme {
                title = stringResource(Res.string.settings_advanced_controller_input)
                SettingsScreen()
            }
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(title)
            val row = compose.onNode(hasText(title) and !hasSetTextAction())
            row.performClick()
            row.performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(!original, controllerInputEnabled)
                assertEquals(!original, DesktopStorage.store("nuvio_controller_input").getBoolean("enabled"))
            }
        } finally {
            controllerInputEnabled = original
        }
    }

    @Test
    fun searchSurvivesResizeAndBackReturnsToResultsBeforeClearingThem() {
        var width by mutableStateOf(650.dp)
        lateinit var query: String
        compose.setContent {
            NuvioTheme {
                query = stringResource(Res.string.settings_playback_decoder_priority)
                Box(Modifier.width(width)) {
                    SettingsScreen()
                }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput(query)
        compose.runOnIdle { width = 1000.dp }
        field.assertTextContains(query)
        compose.onNode(hasText(query) and !hasSetTextAction()).performClick()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.runOnIdle { assertNotNull(DesktopEscapeShortcut.onBack).invoke() }
        field.assertTextContains(query)
        compose.runOnIdle { assertNotNull(DesktopEscapeShortcut.onBack).invoke() }
        field.assertTextContains("")
        compose.runOnIdle { assertNull(DesktopEscapeShortcut.onBack) }
    }
}
