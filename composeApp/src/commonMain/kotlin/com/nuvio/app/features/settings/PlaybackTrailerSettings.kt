package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.ui.HoverPreviewTrailerStartStepSeconds
import com.nuvio.app.core.ui.MaxHoverPreviewTrailerStartSeconds
import com.nuvio.app.core.ui.MaxTrailerDelaySeconds
import com.nuvio.app.core.ui.MinHoverPreviewTrailerStartSeconds
import com.nuvio.app.core.ui.MinTrailerDelaySeconds
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.ui.TrailerDelayStepSeconds
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.isDesktop
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_home_hero_trailer_enabled
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_start_time
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_start_time_description
import nuvio.composeapp.generated.resources.settings_hover_preview_trailer_start_time_value
import nuvio.composeapp.generated.resources.settings_meta_hero_trailer_playback
import nuvio.composeapp.generated.resources.settings_meta_hero_trailer_playback_description
import nuvio.composeapp.generated.resources.settings_trailers_autoplay
import nuvio.composeapp.generated.resources.settings_trailers_autoplay_description
import nuvio.composeapp.generated.resources.settings_trailers_card_sound
import nuvio.composeapp.generated.resources.settings_trailers_card_sound_description
import nuvio.composeapp.generated.resources.settings_trailers_delay
import nuvio.composeapp.generated.resources.settings_trailers_delay_description
import nuvio.composeapp.generated.resources.settings_trailers_delay_value
import nuvio.composeapp.generated.resources.settings_trailers_home_banner_description
import nuvio.composeapp.generated.resources.settings_trailers_section_autoplay
import nuvio.composeapp.generated.resources.settings_trailers_section_cards
import nuvio.composeapp.generated.resources.settings_trailers_section_sound
import nuvio.composeapp.generated.resources.settings_trailers_sound
import nuvio.composeapp.generated.resources.settings_trailers_sound_description
import nuvio.composeapp.generated.resources.settings_trailers_sound_description_desktop
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The Home banner only plays trailers on desktop, so only desktop mentions it. */
internal val trailerSoundDescriptionRes: StringResource
    get() = if (isDesktop) {
        Res.string.settings_trailers_sound_description_desktop
    } else {
        Res.string.settings_trailers_sound_description
    }

/**
 * Trailers that start on their own: on a hovered card or its preview, behind a detail page,
 * and behind the Home banner. Every row but the first follows the autoplay switch.
 */
@Composable
internal fun PlaybackTrailerSettings(isTablet: Boolean) {
    val uiState = rememberPosterCardStyleUiState()
    val autoplayEnabled = uiState.trailerAutoplayEnabled

    Column(verticalArrangement = Arrangement.spacedBy(if (isTablet) 18.dp else 12.dp)) {
        SettingsSection(
            title = stringResource(Res.string.settings_trailers_section_autoplay),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_trailers_autoplay),
                    description = stringResource(Res.string.settings_trailers_autoplay_description),
                    checked = autoplayEnabled,
                    isTablet = isTablet,
                    onCheckedChange = PosterCardStyleRepository::setTrailerAutoplayEnabled,
                )
                if (AppFeaturePolicy.heroTrailerPlaybackSupported) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_meta_hero_trailer_playback),
                        description = stringResource(Res.string.settings_meta_hero_trailer_playback_description),
                        checked = uiState.backgroundTrailersEnabled,
                        enabled = autoplayEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PosterCardStyleRepository::setBackgroundTrailersEnabled,
                    )
                }
                if (isDesktop) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_home_hero_trailer_enabled),
                        description = stringResource(Res.string.settings_trailers_home_banner_description),
                        checked = uiState.homeHeroTrailerEnabled,
                        enabled = autoplayEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PosterCardStyleRepository::setHomeHeroTrailerEnabled,
                    )
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSliderRow(
                    title = stringResource(Res.string.settings_trailers_delay),
                    description = stringResource(Res.string.settings_trailers_delay_description),
                    value = uiState.trailerDelaySeconds,
                    valueText = { seconds -> stringResource(Res.string.settings_trailers_delay_value, seconds) },
                    valueRange = MinTrailerDelaySeconds..MaxTrailerDelaySeconds,
                    step = TrailerDelayStepSeconds,
                    isTablet = isTablet,
                    enabled = autoplayEnabled,
                    onValueChange = PosterCardStyleRepository::setTrailerDelaySeconds,
                )
            }
        }

        SettingsSection(
            title = stringResource(Res.string.settings_trailers_section_sound),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                if (isDesktop) {
                    SettingsSwitchRow(
                        title = stringResource(Res.string.settings_trailers_card_sound),
                        description = stringResource(Res.string.settings_trailers_card_sound_description),
                        checked = uiState.hoverPreviewTrailerSoundEnabled,
                        enabled = autoplayEnabled,
                        isTablet = isTablet,
                        onCheckedChange = PosterCardStyleRepository::setHoverPreviewTrailerSoundEnabled,
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                }
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_trailers_sound),
                    description = stringResource(trailerSoundDescriptionRes),
                    checked = uiState.trailerSoundEnabled,
                    enabled = autoplayEnabled,
                    isTablet = isTablet,
                    onCheckedChange = PosterCardStyleRepository::setTrailerSoundEnabled,
                )
            }
        }

        if (isDesktop) {
            SettingsSection(
                title = stringResource(Res.string.settings_trailers_section_cards),
                isTablet = isTablet,
            ) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsSliderRow(
                        title = stringResource(Res.string.settings_hover_preview_trailer_start_time),
                        description = stringResource(
                            Res.string.settings_hover_preview_trailer_start_time_description,
                        ),
                        value = uiState.hoverPreviewTrailerStartSeconds,
                        valueText = { seconds ->
                            stringResource(Res.string.settings_hover_preview_trailer_start_time_value, seconds)
                        },
                        valueRange = MinHoverPreviewTrailerStartSeconds..MaxHoverPreviewTrailerStartSeconds,
                        step = HoverPreviewTrailerStartStepSeconds,
                        isTablet = isTablet,
                        enabled = autoplayEnabled,
                        onValueChange = PosterCardStyleRepository::setHoverPreviewTrailerStartSeconds,
                    )
                }
            }
        }
    }
}
