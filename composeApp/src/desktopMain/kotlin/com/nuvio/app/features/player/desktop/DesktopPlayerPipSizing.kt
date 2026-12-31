package com.nuvio.app.features.player.desktop

import androidx.compose.ui.unit.IntSize
import com.nuvio.app.features.player.PlayerResizeMode
import java.awt.Rectangle
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal fun desktopMpvVideoSize(property: (String) -> String): IntSize {
    fun dimensions(prefix: String): IntSize? {
        val width = property("$prefix/dw").toIntOrNull() ?: return null
        val height = property("$prefix/dh").toIntOrNull() ?: return null
        return if (width > 0 && height > 0) IntSize(width, height) else null
    }
    return dimensions("video-out-params") ?: dimensions("video-params") ?: IntSize.Zero
}

internal fun desktopEffectiveResizeMode(mode: PlayerResizeMode, inPictureInPicture: Boolean): PlayerResizeMode =
    if (inPictureInPicture) PlayerResizeMode.Fit else mode

internal fun desktopPipBoundsForAspectRatio(bounds: Rectangle, ratio: Float): Rectangle {
    require(ratio.isFinite() && ratio > 0f)
    val width = maxOf(bounds.width, 320, ceil(180.0 * ratio).toInt())
    val height = (width / ratio).roundToInt().coerceAtLeast(180)
    return Rectangle(bounds.x + bounds.width - width, bounds.y, width, height)
}

/**
 * Fits a saved PiP window into the current display's [workArea], keeping the user's last
 * position and scale when they still fit and matching the new video [ratio] otherwise.
 */
internal fun desktopPipBoundsWithinWorkArea(
    bounds: Rectangle,
    workArea: Rectangle,
    ratio: Float,
): Rectangle {
    require(ratio.isFinite() && ratio > 0f)
    require(workArea.width > 0 && workArea.height > 0)
    val fitted = desktopPipBoundsForAspectRatio(bounds, ratio)
    var width = fitted.width
    var height = fitted.height
    if (width > workArea.width || height > workArea.height) {
        val maxWidthForHeight = floor(workArea.height * ratio.toDouble()).toInt().coerceAtLeast(1)
        width = minOf(width, workArea.width, maxWidthForHeight).coerceAtLeast(1)
        height = (width / ratio).roundToInt().coerceIn(1, workArea.height)
    }
    val maxX = workArea.x + workArea.width - width
    val maxY = workArea.y + workArea.height - height
    val x = fitted.x.coerceIn(workArea.x, maxOf(workArea.x, maxX))
    val y = fitted.y.coerceIn(workArea.y, maxOf(workArea.y, maxY))
    return Rectangle(x, y, width, height)
}
