package com.nuvio.app.core.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import coil3.BitmapImage
import coil3.Image
import coil3.asImage
import coil3.toBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.SamplingMode
import kotlin.math.ceil
import kotlin.math.sqrt

internal actual fun sampleArtwork(image: Image): ArtworkSample? {
    if (image.width <= 0 || image.height <= 0) return null
    val scale = sqrt(12_544.0 / image.width / image.height).coerceAtMost(1.0)
    val width = ceil(image.width * scale).toInt()
    val height = ceil(image.height * scale).toInt()
    val bitmap = Bitmap()
    if (!bitmap.allocPixels(ImageInfo.makeN32Premul(width, height))) return null
    val source = when (image) {
        is BitmapImage -> image.bitmap.peekPixels()
        is AnimatedSkiaImage -> image.firstFrame.peekPixels()
        else -> null
    } ?: return null
    source.use { pixels ->
        bitmap.peekPixels()?.use { target ->
            if (!pixels.scalePixels(target, SamplingMode.DEFAULT)) return null
        } ?: return null
    }
    return ArtworkSample(bitmap.asComposeImageBitmap(), bitmap.asImage())
}

internal actual fun prepareArtworkBackdrop(image: Image): ImageBitmap {
    val source = image.toBitmap()
    val info = ImageInfo(source.width, source.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
    val bytes = requireNotNull(source.readPixels(info, source.width * 4))
    val pixels = IntArray(source.width * source.height) { index ->
        val offset = index * 4
        ((bytes[offset + 3].toInt() and 255) shl 24) or
            ((bytes[offset].toInt() and 255) shl 16) or
            ((bytes[offset + 1].toInt() and 255) shl 8) or
            (bytes[offset + 2].toInt() and 255)
    }
    blurBackdropPixels(pixels, source.width, source.height)
    pixels.forEachIndexed { index, pixel ->
        val offset = index * 4
        bytes[offset] = (pixel ushr 16).toByte()
        bytes[offset + 1] = (pixel ushr 8).toByte()
        bytes[offset + 2] = pixel.toByte()
        bytes[offset + 3] = (pixel ushr 24).toByte()
    }
    return Bitmap().apply {
        check(installPixels(info, bytes, source.width * 4))
    }.asComposeImageBitmap()
}
