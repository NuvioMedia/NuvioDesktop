package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import java.text.NumberFormat

internal fun windowsBufferTargetSteps(safeMb: Int, stepMb: Int): List<Int> {
    require(stepMb > 0)
    if (safeMb <= 0) return emptyList()
    return (stepMb..safeMb step stepMb).toList()
}

internal fun wholeWindowsBufferSize(mb: Int): String =
    "${NumberFormat.getIntegerInstance().format(mb)} MB"

/** One memory snapshot when entering settings. A separate native check limits actual allocation on each video. */
@Composable
internal fun WindowsBufferCapacityRows(
    isTablet: Boolean,
    safeMb: Int?,
    requestedMb: Int,
    automatic: Boolean,
    rewindNominalMb: Int,
    requestedApproximate: Boolean = false,
    rewindApproximate: Boolean = false,
    rewindChoices: List<Int>,
    stepMb: Int,
    onAutomatic: (Boolean) -> Unit,
    onManualTarget: (Int) -> Unit,
    onRewindTarget: (Int) -> Unit,
) {
    var rewindOpen by remember { mutableStateOf(false) }
    val cap = safeMb?.takeIf { it > 0 }
    val suggested = cap?.let(::wholeWindowsBufferSize)
    val rail = remember(cap, stepMb) { windowsBufferTargetSteps(cap ?: 0, stepMb) }
    val requestedLabel = if (requestedApproximate)
        stringResource(Res.string.settings_desktop_buffers_approx, wholeWindowsBufferSize(requestedMb))
        else wholeWindowsBufferSize(requestedMb)
    val safeDescription = when {
        suggested != null -> stringResource(Res.string.settings_desktop_buffers_safe_limit, suggested)
        safeMb == 0 -> stringResource(Res.string.settings_desktop_buffers_safe_pressure)
        else -> stringResource(Res.string.settings_desktop_buffers_safe_unknown)
    }
    val manualLabel = stringResource(Res.string.settings_desktop_buffers_manual)
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = if (isTablet) 18.dp else 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = stringResource(Res.string.settings_playback_buffer_target),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = safeDescription,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val automaticLabel = stringResource(Res.string.settings_desktop_buffers_auto)
    // Keep the stock Nuvio switch UI. Its parent click needs an explicit
    // accessible label and toggle state rather than a second anonymous node.
    Box(Modifier.fillMaxWidth().clearAndSetSemantics {
        contentDescription = automaticLabel
        role = Role.Switch
        toggleableState = if (automatic) ToggleableState.On else ToggleableState.Off
        onClick { onAutomatic(!automatic); true }
    }) {
        SettingsSwitchRow(
            title = automaticLabel,
            checked = automatic,
            isTablet = isTablet,
            onCheckedChange = onAutomatic,
        )
    }
    if (!automatic && cap != null) {
        if (requestedMb > cap) {
            Text(
                text = stringResource(Res.string.settings_desktop_buffers_over_safe, requestedLabel, suggested.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 4.dp),
            )
        }
        if (rail.size >= 2) {
            val selectedIndex = rail.indices.minBy { kotlin.math.abs(rail[it] - requestedMb) }
            WindowsLinkedSettingsSliderRow(
                title = manualLabel,
                value = selectedIndex,
                valueText = {
                    if (it == selectedIndex && requestedMb <= cap && (requestedApproximate || rail[it] != requestedMb))
                        requestedLabel else wholeWindowsBufferSize(rail[it])
                },
                valueRange = rail.indices,
                step = 1,
                isTablet = isTablet,
                onValueChange = { onManualTarget(rail[it]) },
            )
        } else if (rail.size == 1) {
            SettingsNavigationRow(
                title = manualLabel,
                description = stringResource(Res.string.settings_desktop_buffers_set_safe_limit),
                isTablet = isTablet,
                trailingContent = { ValueBox(suggested.orEmpty()) },
                onClick = { onManualTarget(rail.single()) },
            )
        }
    }
    SettingsGroupDivider(isTablet = isTablet)
    val backLabel = stringResource(Res.string.settings_playback_buffer_back)
    SettingsNavigationRow(
        title = backLabel,
        description = stringResource(Res.string.settings_desktop_buffers_rewind_variable),
        isTablet = isTablet,
        trailingContent = {
            ValueBox(
                if (rewindApproximate) stringResource(Res.string.settings_desktop_buffers_approx, wholeWindowsBufferSize(rewindNominalMb))
                else wholeWindowsBufferSize(rewindNominalMb),
            )
        },
        onClick = { rewindOpen = true },
    )
    if (rewindOpen) SettingsChoiceDialog(
        title = backLabel,
        options = rewindChoices,
        selected = if (rewindApproximate) -1 else rewindNominalMb,
        label = { wholeWindowsBufferSize(it) },
        onSelect = { onRewindTarget(it); rewindOpen = false },
        onDismiss = { rewindOpen = false },
    )
}
