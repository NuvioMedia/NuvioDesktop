package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import coil3.request.ImageRequest

internal actual var automaticPosterResolution: Boolean = false

@Composable
internal actual fun desktopPosterScaling(baseWidthDp: Int, shape: NuvioPosterShape): NuvioDesktopImageScaling =
    NuvioDesktopImageScaling.Card

internal actual fun ImageRequest.Builder.applyDesktopImageOptions(
    scaling: NuvioDesktopImageScaling,
    animated: Boolean,
): ImageRequest.Builder = this
