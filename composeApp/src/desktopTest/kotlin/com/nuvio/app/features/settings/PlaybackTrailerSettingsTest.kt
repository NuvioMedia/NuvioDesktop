package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.LocalPosterCardStyleUiState
import com.nuvio.app.core.ui.PosterCardStyleUiState
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_home_hero_trailer_enabled
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_start_time
import nuvio.composeapp.generated.resources.settings_meta_hero_trailer_playback
import nuvio.composeapp.generated.resources.settings_trailers_autoplay
import nuvio.composeapp.generated.resources.settings_trailers_card_sound
import nuvio.composeapp.generated.resources.settings_trailers_delay
import nuvio.composeapp.generated.resources.settings_trailers_delay_value
import nuvio.composeapp.generated.resources.settings_trailers_sound
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.junit.Rule
import kotlin.test.Test

class PlaybackTrailerSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private val autoplay = Res.string.settings_trailers_autoplay
    private val dependentSwitches = listOf(
        Res.string.settings_meta_hero_trailer_playback,
        Res.string.settings_home_hero_trailer_enabled,
        Res.string.settings_trailers_card_sound,
        Res.string.settings_trailers_sound,
    )

    @Test
    fun desktopOffersEveryTrailerOptionWithTheStoredDelay() {
        setContent(PosterCardStyleUiState(trailerDelaySeconds = 4))

        (dependentSwitches + autoplay).forEach { compose.onNodeWithText(text(it)).assertExists() }
        compose.onNodeWithText(text(Res.string.settings_trailers_delay)).assertExists()
        compose.onNodeWithText(text(Res.string.settings_hover_preview_trailer_start_time)).assertExists()
        compose.onNodeWithText(runBlocking { getString(Res.string.settings_trailers_delay_value, 4) }).assertExists()
    }

    @Test
    fun everyOptionCanBeChangedWhileAutoplayIsOn() {
        setContent(PosterCardStyleUiState(trailerAutoplayEnabled = true))

        compose.onNodeWithText(text(autoplay)).assertIsEnabled()
        dependentSwitches.forEach { compose.onNodeWithText(text(it)).assertIsEnabled() }
    }

    @Test
    fun turningAutoplayOffLocksTheOptionsThatDependOnIt() {
        setContent(PosterCardStyleUiState(trailerAutoplayEnabled = false))

        compose.onNodeWithText(text(autoplay)).assertIsEnabled()
        dependentSwitches.forEach { compose.onNodeWithText(text(it)).assertIsNotEnabled() }
    }

    private fun text(resource: StringResource): String = runBlocking { getString(resource) }

    private fun setContent(state: PosterCardStyleUiState) {
        compose.setContent {
            MaterialTheme {
                // Reading the state from here keeps the page off the stored settings.
                CompositionLocalProvider(LocalPosterCardStyleUiState provides state) {
                    Column(modifier = Modifier.width(720.dp).verticalScroll(rememberScrollState())) {
                        PlaybackTrailerSettings(isTablet = true)
                    }
                }
            }
        }
    }
}
