package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.features.player.desktop.network.DesktopNetworkSettings
import com.nuvio.app.features.player.desktop.network.DesktopSpeedTests
import com.nuvio.app.features.player.desktop.network.NetworkOptions
import com.nuvio.app.features.profiles.ProfileRepository
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal val windowsNetworkPage = DesktopNetworkPage(
    searchLabels = mapOf(
        "custom" to Res.string.settings_desktop_network_custom,
        "parallel" to Res.string.settings_desktop_network_parallel,
        "count" to Res.string.settings_desktop_network_count,
        "chunk" to Res.string.settings_desktop_network_chunk,
        "general" to Res.string.settings_desktop_network_general,
        "last-stream" to Res.string.settings_desktop_network_last,
    ),
    content = { isTablet, externalPlayerEnabled ->
        val profile by ProfileRepository.state.collectAsStateWithLifecycle()
        // Discard results and cancel any measurement when the active profile changes.
        key(profile.activeProfile?.id, profile.activeProfile?.profileIndex) {
            Column(verticalArrangement = Arrangement.spacedBy(if (isTablet) 18.dp else 12.dp)) {
                PlaybackNetworkOptions(isTablet, externalPlayerEnabled)
                DesktopNetworkTests(
                    isTablet = isTablet,
                    streamAvailable = remember { DesktopSpeedTests.canTestStream() },
                    general = DesktopSpeedTests::general,
                    lastStream = DesktopSpeedTests::lastStream,
                )
            }
        }
    },
)

@Composable
private fun PlaybackNetworkOptions(isTablet: Boolean, externalPlayerEnabled: Boolean) {
    val profileId = remember { ProfileRepository.activeProfileId }
    var options by remember { mutableStateOf(DesktopNetworkSettings.load()) }
    fun save(next: NetworkOptions) {
        if (externalPlayerEnabled || ProfileRepository.activeProfileId != profileId) return
        val normalized = next.normalized()
        if (normalized == options) return
        DesktopNetworkSettings.save(normalized)
        options = normalized
    }

    SettingsSection(
        title = stringResource(Res.string.compose_settings_page_playback),
        isTablet = isTablet,
        actions = {
            if (options.custom && !externalPlayerEnabled) {
                NuvioActionLabel(
                    text = stringResource(Res.string.settings_desktop_network_reset),
                    // TV resets the parallel choices, not the master switch.
                    onClick = { save(NetworkOptions(custom = true)) },
                )
            }
        },
    ) {
        SettingsGroup(isTablet = isTablet) {
            SettingsSwitchRow(
                title = stringResource(Res.string.settings_desktop_network_custom),
                description = stringResource(
                    if (externalPlayerEnabled) Res.string.settings_desktop_network_external
                    else Res.string.settings_desktop_network_custom_description,
                ),
                checked = options.custom,
                enabled = !externalPlayerEnabled,
                isTablet = isTablet,
                onCheckedChange = { save(options.copy(custom = it)) },
            )
            if (options.custom) {
                SettingsGroupDivider(isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_desktop_network_parallel),
                    description = stringResource(Res.string.settings_desktop_network_parallel_description),
                    checked = options.parallel,
                    enabled = !externalPlayerEnabled,
                    isTablet = isTablet,
                    onCheckedChange = { save(options.copy(parallel = it)) },
                )
                if (options.parallel) {
                    SettingsGroupDivider(isTablet)
                    WindowsLinkedSettingsSliderRow(
                        title = stringResource(Res.string.settings_desktop_network_count),
                        description = if (options.connections > 4)
                            stringResource(Res.string.settings_desktop_network_high_count_warning) else null,
                        value = options.connections,
                        valueText = { it.toString() },
                        valueRange = 2..16,
                        step = 1,
                        isTablet = isTablet,
                        enabled = !externalPlayerEnabled,
                        // Keep the persisted legacy flag for the existing runtime normalization:
                        // a former hidden >4 value remains effectively 4 unless the user moves this slider.
                        onValueChange = { count ->
                            val chosen = count.coerceIn(2, 16)
                            save(options.copy(connections = chosen, extended = chosen > 4))
                        },
                    )
                    val chunks = NetworkOptions.chunksKiB
                    WindowsLinkedSettingsSliderRow(
                        title = stringResource(Res.string.settings_desktop_network_chunk),
                        description = stringResource(Res.string.settings_desktop_network_block_decimal_description),
                        value = chunks.indexOf(options.chunkKiB),
                        valueText = { networkChunkLabel(chunks[it]) },
                        valueRange = chunks.indices,
                        step = 1,
                        isTablet = isTablet,
                        enabled = !externalPlayerEnabled,
                        onValueChange = { save(options.copy(chunkKiB = chunks[it])) },
                    )
                }
            }
        }
    }
}

/** Restore Nuvio's nominal block labels without changing any requested byte count. */
internal fun networkChunkLabel(kiB: Int): String =
    if (kiB < 1024) "$kiB KB" else "${kiB / 1024} MB"
