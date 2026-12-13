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
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DesktopEscapeShortcut
import com.nuvio.app.core.ui.NuvioTheme
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_playback_decoder_priority
import org.jetbrains.compose.resources.stringResource
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DesktopSettingsSearchTest {
    @get:Rule
    val compose = createComposeRule()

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
