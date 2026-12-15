package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.build.TrailerPlaybackMode
import com.nuvio.app.core.ui.HoverPreviewOpenDelayStepMillis
import com.nuvio.app.core.ui.HoverPreviewTrailerStartStepSeconds
import com.nuvio.app.core.ui.MaxHoverPreviewOpenDelayMillis
import com.nuvio.app.core.ui.MaxHoverPreviewTrailerStartSeconds
import com.nuvio.app.core.ui.MinHoverPreviewOpenDelayMillis
import com.nuvio.app.core.ui.MinHoverPreviewTrailerStartSeconds
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.ui.PosterCardStyleUiState
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_hover_preview_delay
import nuvio.composeapp.generated.resources.settings_hover_preview_delay_description
import nuvio.composeapp.generated.resources.settings_hover_preview_delay_value
import nuvio.composeapp.generated.resources.settings_hover_preview_enabled
import nuvio.composeapp.generated.resources.settings_hover_preview_enabled_description
import nuvio.composeapp.generated.resources.settings_hover_preview_section_behavior
import nuvio.composeapp.generated.resources.settings_hover_preview_section_trailer
import nuvio.composeapp.generated.resources.settings_home_hero_trailer_enabled
import nuvio.composeapp.generated.resources.settings_home_hero_trailer_enabled_description
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_enabled
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_enabled_description
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_sound_enabled
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_sound_enabled_description
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_start_time
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_start_time_description
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_start_time_value
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

internal fun LazyListScope.hoverPreviewSettingsContent(
    isTablet: Boolean,
    uiState: PosterCardStyleUiState,
) {
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_hover_preview_section_behavior),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_hover_preview_enabled),
                    description = stringResource(Res.string.settings_hover_preview_enabled_description),
                    checked = uiState.hoverPreviewEnabled,
                    isTablet = isTablet,
                    onCheckedChange = PosterCardStyleRepository::setHoverPreviewEnabled,
                )
                SettingsGroupDivider(isTablet = isTablet)
                HoverPreviewDelaySlider(
                    isTablet = isTablet,
                    enabled = uiState.hoverPreviewEnabled,
                    delayMillis = uiState.hoverPreviewOpenDelayMillis,
                )
            }
        }
    }
    if (AppFeaturePolicy.trailerPlaybackMode == TrailerPlaybackMode.IN_APP) {
        item {
            SettingsSection(
                title = stringResource(Res.string.settings_hover_preview_section_trailer),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_hover_preview_trailer_enabled),
                        description = stringResource(Res.string.settings_hover_preview_trailer_enabled_description),
                        checked = uiState.hoverPreviewTrailerEnabled,
                        enabled = uiState.hoverPreviewEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PosterCardStyleRepository::setHoverPreviewTrailerEnabled,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_hover_preview_trailer_sound_enabled),
                        description = stringResource(
                            Res.string.settings_hover_preview_trailer_sound_enabled_description,
                        ),
                        checked = uiState.hoverPreviewTrailerSoundEnabled,
                        enabled = uiState.hoverPreviewEnabled && uiState.hoverPreviewTrailerEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PosterCardStyleRepository::setHoverPreviewTrailerSoundEnabled,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    HoverPreviewTrailerStartSlider(
                        isTablet = isTablet,
                        enabled = uiState.hoverPreviewEnabled && uiState.hoverPreviewTrailerEnabled,
                        startSeconds = uiState.hoverPreviewTrailerStartSeconds,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_home_hero_trailer_enabled),
                        description = stringResource(Res.string.settings_home_hero_trailer_enabled_description),
                        checked = uiState.homeHeroTrailerEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PosterCardStyleRepository::setHomeHeroTrailerEnabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun HoverPreviewDelaySlider(
    isTablet: Boolean,
    enabled: Boolean,
    delayMillis: Int,
) {
    val horizontalPadding = if (isTablet) 20.dp else 16.dp
    var sliderValue by remember(delayMillis) { mutableFloatStateOf(delayMillis.toFloat()) }
    val snappedDelayMillis = sliderValue.roundToInt()
    val delaySeconds = if (snappedDelayMillis % 1_000 == 0) {
        (snappedDelayMillis / 1_000).toString()
    } else {
        "${snappedDelayMillis / 1_000}.${(snappedDelayMillis % 1_000) / 100}"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 14.dp)
            .alpha(if (enabled) 1f else 0.55f),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.settings_hover_preview_delay),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            ValueBox(
                text = stringResource(
                    Res.string.settings_hover_preview_delay_value,
                    delaySeconds,
                ),
            )
        }
        Text(
            text = stringResource(Res.string.settings_hover_preview_delay_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val delaySliderState = remember(delayMillis) {
            SliderState(
                value = delayMillis.toFloat(),
                steps = calculateSteps(
                    MinHoverPreviewOpenDelayMillis.toFloat(),
                    MaxHoverPreviewOpenDelayMillis.toFloat(),
                    HoverPreviewOpenDelayStepMillis.toFloat(),
                ),
                trackRange = MinHoverPreviewOpenDelayMillis.toFloat()..MaxHoverPreviewOpenDelayMillis.toFloat(),
            )
        }
        @OptIn(ExperimentalMaterial3Api::class)
        Slider(
            state = delaySliderState,
            onValueChange = {
                if (enabled) {
                    val snapped = snapToStep(it, HoverPreviewOpenDelayStepMillis.toFloat())
                    sliderValue = snapped
                    delaySliderState.value = snapped
                }
            },
            onValueChangeFinished = {
                if (enabled) {
                    PosterCardStyleRepository.setHoverPreviewOpenDelayMillis(sliderValue.roundToInt())
                }
            },
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun HoverPreviewTrailerStartSlider(
    isTablet: Boolean,
    enabled: Boolean,
    startSeconds: Int,
) {
    val horizontalPadding = if (isTablet) 20.dp else 16.dp
    var sliderValue by remember(startSeconds) { mutableFloatStateOf(startSeconds.toFloat()) }
    val snappedStartSeconds = sliderValue.roundToInt()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 14.dp)
            .alpha(if (enabled) 1f else 0.55f),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.settings_hover_preview_trailer_start_time),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            ValueBox(
                text = stringResource(
                    Res.string.settings_hover_preview_trailer_start_time_value,
                    snappedStartSeconds,
                ),
            )
        }
        Text(
            text = stringResource(Res.string.settings_hover_preview_trailer_start_time_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val trailerStartSliderState = remember(startSeconds) {
            SliderState(
                value = startSeconds.toFloat(),
                steps = calculateSteps(
                    MinHoverPreviewTrailerStartSeconds.toFloat(),
                    MaxHoverPreviewTrailerStartSeconds.toFloat(),
                    HoverPreviewTrailerStartStepSeconds.toFloat(),
                ),
                trackRange = MinHoverPreviewTrailerStartSeconds.toFloat()..MaxHoverPreviewTrailerStartSeconds.toFloat(),
            )
        }
        @OptIn(ExperimentalMaterial3Api::class)
        Slider(
            state = trailerStartSliderState,
            onValueChange = {
                if (enabled) {
                    val snapped = snapToStep(it, HoverPreviewTrailerStartStepSeconds.toFloat())
                    sliderValue = snapped
                    trailerStartSliderState.value = snapped
                }
            },
            onValueChangeFinished = {
                if (enabled) {
                    PosterCardStyleRepository.setHoverPreviewTrailerStartSeconds(sliderValue.roundToInt())
                }
            },
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
