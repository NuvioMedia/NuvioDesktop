package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import java.text.NumberFormat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.player.desktop.WindowsBufferMode
import com.nuvio.app.features.player.desktop.WindowsPlaybackBufferPreferences
import com.nuvio.app.features.player.desktop.WindowsPlaybackBuffers
import com.nuvio.app.features.player.desktop.windowsAheadSecondsRange
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal val windowsPlaybackBufferPage: @Composable (Boolean) -> Unit = { isTablet ->
    val preferences = remember { WindowsPlaybackBufferPreferences.local() }
    WindowsPlaybackBufferPreferencePage(isTablet, preferences)
}

@Composable
internal fun WindowsPlaybackBufferPreferencePage(
    isTablet: Boolean,
    preferences: WindowsPlaybackBufferPreferences,
) {
    var buffers by remember(preferences) { mutableStateOf(preferences.load()) }
    WindowsPlaybackBufferSettings(isTablet, buffers) { updated ->
        preferences.save(updated)
        buffers = updated
    }
}

internal val LocalWindowsBufferMemoryReader = staticCompositionLocalOf<(Long) -> LongArray> {
    NativePlayerBridge::windowsBufferMemoryBudget
}

@Composable
internal fun WindowsPlaybackBufferSettings(
    isTablet: Boolean,
    buffers: WindowsPlaybackBuffers,
    onChange: (WindowsPlaybackBuffers) -> Unit,
) {
    val readMemory = LocalWindowsBufferMemoryReader.current
    val mode = buffers.mode
    var modeOpen by remember { mutableStateOf(false) }
    val mem by produceState<LongArray?>(null, mode, buffers.requestedBackBytes, readMemory) {
        value = null
        if (mode != WindowsBufferMode.DEFAULT) {
            value = withContext(Dispatchers.IO) { readMemory(buffers.requestedBackBytes) }
        }
    }
    val totals = mem?.takeIf { it.size == 3 && it[0] > 0 && it[1] in 0..it[0] }
    SettingsSection(
        title = stringResource(Res.string.settings_desktop_buffers_section),
        isTablet = isTablet,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(Res.string.settings_desktop_buffers_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingsGroup(isTablet = isTablet) {
                val modeTitle = stringResource(Res.string.settings_desktop_buffer_mode)
                SettingsNavigationRow(
                    title = modeTitle,
                    description = windowsBufferModeLabel(mode),
                    isTablet = isTablet,
                    onClick = { modeOpen = true },
                )
                if (modeOpen) {
                    SettingsChoiceDialog(
                        title = modeTitle,
                        options = WindowsBufferMode.entries,
                        selected = mode,
                        label = { windowsBufferModeLabel(it) },
                        description = { windowsBufferModeDescription(it) },
                        onSelect = { onChange(buffers.withMode(it)); modeOpen = false },
                        onDismiss = { modeOpen = false },
                    )
                }
                if (mode != WindowsBufferMode.DEFAULT) {
                    SettingsGroupDivider(isTablet = isTablet)
                    val automatic = stringResource(Res.string.settings_desktop_buffers_auto)
                    val defaultReserve = stringResource(Res.string.settings_desktop_buffers_standard)
                    val minimum = stringResource(Res.string.settings_playback_buffer_min)
                    val maximum = stringResource(Res.string.settings_playback_buffer_max)
                    val scale = windowsAheadSecondsRange
                    WindowsLinkedSettingsSliderRow(
                        title = maximum,
                        description = stringResource(Res.string.settings_desktop_buffers_max_description),
                        value = buffers.maxAheadSeconds,
                        valueText = { if (it == 0) automatic else stringResource(Res.string.settings_desktop_buffers_seconds, it) },
                        valueRange = scale, step = 1, isTablet = isTablet,
                        constrainValue = { buffers.withMaxAheadSeconds(it).maxAheadSeconds },
                        onValueChange = { onChange(buffers.withMaxAheadSeconds(it)) },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    WindowsLinkedSettingsSliderRow(
                        title = minimum,
                        description = stringResource(Res.string.settings_desktop_buffers_min_description),
                        value = buffers.minAheadSeconds,
                        valueText = { if (it == 0) defaultReserve else stringResource(Res.string.settings_desktop_buffers_seconds, it) },
                        valueRange = scale, step = 1, isTablet = isTablet,
                        onValueChange = { onChange(buffers.withMinAheadSeconds(it)) },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                    WindowsBufferCapacityRows(
                        isTablet = isTablet,
                        safeMb = totals?.let { (it[2] / 1_000_000L).toInt() },
                        requestedMb = ((buffers.requestedForwardBytes + 500_000L) / 1_000_000L).toInt(),
                        automatic = mode == WindowsBufferMode.AUTOMATIC,
                        rewindNominalMb = ((buffers.requestedBackBytes + 500_000L) / 1_000_000L).toInt(),
                        requestedApproximate = buffers.requestedForwardBytes % 1_000_000L != 0L,
                        rewindApproximate = buffers.requestedBackBytes % 1_000_000L != 0L,
                        rewindChoices = WindowsPlaybackBuffers.BACK_BYTES_PRESETS.map { (it / 1_000_000L).toInt() },
                        stepMb = (WindowsPlaybackBuffers.FORWARD_BYTE_STEP / 1_000_000L).toInt(),
                        onManualTarget = { onChange(buffers.copy(manualForwardBytes = it * 1_000_000L)) },
                        onRewindTarget = { onChange(buffers.copy(manualBackBytes = it * 1_000_000L)) },
                    )
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.settings_desktop_buffers_reset),
                    description = stringResource(Res.string.settings_desktop_buffers_reset_description),
                    enabled = buffers != WindowsPlaybackBuffers.defaults,
                    isTablet = isTablet,
                    onClick = { onChange(WindowsPlaybackBuffers.defaults) },
                )
            }
        }
    }

}

@Composable
private fun windowsBufferModeLabel(mode: WindowsBufferMode): String = stringResource(when (mode) {
    WindowsBufferMode.DEFAULT -> Res.string.settings_desktop_buffers_standard
    WindowsBufferMode.AUTOMATIC -> Res.string.settings_desktop_buffers_auto
    WindowsBufferMode.CUSTOM -> Res.string.settings_desktop_buffer_mode_custom
})

@Composable
private fun windowsBufferModeDescription(mode: WindowsBufferMode): String = stringResource(when (mode) {
    WindowsBufferMode.DEFAULT -> Res.string.settings_desktop_buffer_mode_default_description
    WindowsBufferMode.AUTOMATIC -> Res.string.settings_desktop_buffer_mode_auto_description
    WindowsBufferMode.CUSTOM -> Res.string.settings_desktop_buffer_mode_custom_description
})

internal fun windowsBufferSizeLabel(mib: Int): String {
    val mb = mib.toLong() * 1_048_576 / 1_000_000.0
    val fmt = NumberFormat.getNumberInstance().apply {
        isGroupingUsed = false
        maximumFractionDigits = if (mb >= 1000) 2 else 1
    }
    return if (mb >= 1000) "${fmt.format(mb / 1000)} GB" else "${fmt.format(mb)} MB"
}
