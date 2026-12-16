package com.nuvio.app.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_exit_fullscreen
import nuvio.composeapp.generated.resources.action_fullscreen
import org.jetbrains.compose.resources.stringResource

internal expect val isFullscreenActionSupported: Boolean

@Composable
internal expect fun isFullscreenActionActive(): Boolean

internal expect fun toggleFullscreenAction()

internal fun fullscreenActionHorizontalInsetForWidth(maxWidthDp: Float): Dp =
    desktopPageHorizontalPaddingForWidth(maxWidthDp)

@Composable
internal fun FullscreenActionButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    buttonSize: Dp = 40.dp,
    iconSize: Dp = 24.dp,
    containerColor: Color = Color.Transparent,
    contentColor: Color = MaterialTheme.colorScheme.onBackground,
) {
    if (!isFullscreenActionSupported) return

    val isActive = isFullscreenActionActive()
    val label = stringResource(
        if (isActive) {
            Res.string.action_exit_fullscreen
        } else {
            Res.string.action_fullscreen
        },
    )

    Box(
        modifier = modifier
            .size(buttonSize)
            .nuvioFocusBorder(CircleShape)
            .clip(CircleShape)
            .background(containerColor)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = ::toggleFullscreenAction,
            )
            .semantics {
                contentDescription = label
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isActive) SolarIcons.FullScreenMinimize else SolarIcons.FullScreenMaximize,
            contentDescription = null,
            tint = contentColor.copy(alpha = if (enabled) 1f else 0.38f),
            modifier = Modifier.size(iconSize),
        )
    }
}
