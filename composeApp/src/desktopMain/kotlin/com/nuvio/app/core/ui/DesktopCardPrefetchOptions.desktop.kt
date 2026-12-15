package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import coil3.Extras
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import com.nuvio.app.core.storage.DesktopStorage
import kotlin.math.ceil

internal val DesktopPosterCropKey = Extras.Key(default = false)
private val posterSettings = DesktopStorage.store("nuvio_desktop_posters")
private var automatic by mutableStateOf(posterSettings.getBoolean("automatic_resolution") ?: true)

internal actual var automaticPosterResolution: Boolean
    get() = automatic
    set(value) {
        if (value == automatic) return
        automatic = value
        posterSettings.putBoolean("automatic_resolution", value)
    }

@Composable
internal actual fun desktopPosterScaling(baseWidthDp: Int, shape: NuvioPosterShape): NuvioDesktopImageScaling {
    if (!automaticPosterResolution) return NuvioDesktopImageScaling.Card
    val widthPx = shape.cardWidth(baseWidthDp).value * LocalDensity.current.density
    return posterScalingForSize(widthPx, shape.aspectRatio)
}

internal fun posterScalingForSize(widthPx: Float, aspectRatio: Float): NuvioDesktopImageScaling {
    val longEdge = maxOf(widthPx, widthPx / aspectRatio) * DesktopPosterHoverScale
    val edge = when {
        longEdge <= 0f -> return NuvioDesktopImageScaling.Card
        longEdge <= 384f -> 384
        longEdge <= 512f -> 512
        else -> return NuvioDesktopImageScaling.Card
    }
    return if (aspectRatio < 1f) {
        NuvioDesktopImageScaling.Poster(ceil(edge * aspectRatio).toInt(), edge)
    } else {
        NuvioDesktopImageScaling.Poster(edge, ceil(edge / aspectRatio).toInt())
    }
}

internal actual fun ImageRequest.Builder.applyDesktopImageOptions(
    scaling: NuvioDesktopImageScaling,
    animated: Boolean,
): ImageRequest.Builder = apply {
    when (scaling) {
        NuvioDesktopImageScaling.Disabled -> Unit
        NuvioDesktopImageScaling.Auto, NuvioDesktopImageScaling.Card -> {
            size(if (scaling == NuvioDesktopImageScaling.Card) 640 else 2048)
            scale(Scale.FIT)
            precision(Precision.INEXACT)
        }
        is NuvioDesktopImageScaling.Poster -> {
            size(scaling.widthPx, scaling.heightPx)
            scale(Scale.FILL)
            precision(Precision.INEXACT)
            extras[DesktopPosterCropKey] = true
            memoryCacheKeyExtra("nuvio.poster.size", "${scaling.widthPx}x${scaling.heightPx}")
        }
    }
    if (animated) {
        extras[NuvioAnimatedImageKey] = true
        memoryCacheKeyExtra("nuvio.animated", "true")
    }
}
