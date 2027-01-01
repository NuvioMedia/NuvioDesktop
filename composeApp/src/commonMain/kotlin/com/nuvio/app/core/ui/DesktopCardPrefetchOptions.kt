package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import coil3.request.ImageRequest

internal expect var automaticPosterResolution: Boolean

@Composable
internal expect fun desktopPosterScaling(baseWidthDp: Int, shape: NuvioPosterShape): NuvioDesktopImageScaling

internal expect fun ImageRequest.Builder.applyDesktopImageOptions(
    scaling: NuvioDesktopImageScaling,
    animated: Boolean = false,
): ImageRequest.Builder
