package com.nuvio.app.core.ui

import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import coil3.size.Precision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.SamplingMode

// Cap concurrent CPU raster decodes + downscales while leaving 2 cores free for UI/GPU rendering.
@OptIn(ExperimentalCoroutinesApi::class)
private val DesktopSkiaDecodeDispatcher = Dispatchers.IO.limitedParallelism(
    (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 8),
)

/**
 * Background-thread Skia raster decoder that averages source pixels when downscaling
 * instead of Coil's default [org.jetbrains.skia.SamplingMode.DEFAULT], keeping posters sharp
 * without doing synchronous CPU rescaling on the UI draw thread.
 */
internal class HighQualitySkiaImageDecoder(
    private val source: ImageSource,
    private val options: Options,
) : Decoder {

    override suspend fun decode(): DecodeResult? = withContext(DesktopSkiaDecodeDispatcher) {
        val bytes = source.source().use { it.readByteArray() }
        if (bytes.isEmpty()) return@withContext null

        val skiaImage = runCatching { SkiaImage.makeFromEncoded(bytes) }.getOrNull()
            ?: return@withContext null
        try {
            val srcWidth = skiaImage.width
            val srcHeight = skiaImage.height
            if (srcWidth <= 0 || srcHeight <= 0) return@withContext null

            val target = DecodeUtils.computeDstSize(
                srcWidth = srcWidth,
                srcHeight = srcHeight,
                targetSize = options.size,
                scale = options.scale,
                maxSize = options.maxBitmapSize,
            )
            var multiplier = DecodeUtils.computeSizeMultiplier(
                srcWidth = srcWidth,
                srcHeight = srcHeight,
                dstWidth = target.first,
                dstHeight = target.second,
                scale = options.scale,
                maxSize = options.maxBitmapSize,
            )
            if (options.precision == Precision.INEXACT) {
                multiplier = multiplier.coerceAtMost(1.0)
            }

            val dstWidth = (multiplier * srcWidth).toInt().coerceAtLeast(1)
            val dstHeight = (multiplier * srcHeight).toInt().coerceAtLeast(1)
            val isDownscaled = dstWidth < srcWidth || dstHeight < srcHeight

            DecodeResult(
                image = skiaImage.scaledTo(dstWidth, dstHeight).asImage(),
                isSampled = isDownscaled,
            )
        } finally {
            skiaImage.close()
        }
    }

    class Factory : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder? {
            if (isSvgSource(result)) return null
            return HighQualitySkiaImageDecoder(result.source, options)
        }
    }
}

/** Largest first step of [scaledTo], about 8 MB. Larger ones cost too much memory and time per decode. */
private const val MaxHalvingPixels = 2_000_000L

/**
 * Bilinear sampling reads at most 2x2 source pixels, so shrinking by more than 2x in one draw skips some.
 * This resizes to a power-of-two multiple of the target and then halves, where each 2x2 read covers every
 * pixel. Skia's mipmaps would also average, but they come out softer and [Canvas.drawImageRect] ignores them
 * when it is strict.
 */
private fun SkiaImage.scaledTo(dstWidth: Int, dstHeight: Int): Bitmap {
    var halvingsX = halvingsBetween(width, dstWidth)
    var halvingsY = halvingsBetween(height, dstHeight)
    if ((dstWidth.toLong() shl halvingsX) * (dstHeight.toLong() shl halvingsY) > MaxHalvingPixels) {
        halvingsX = 0
        halvingsY = 0
    }

    var bitmap = drawnAt(dstWidth shl halvingsX, dstHeight shl halvingsY)
    while (halvingsX > 0 || halvingsY > 0) {
        halvingsX = (halvingsX - 1).coerceAtLeast(0)
        halvingsY = (halvingsY - 1).coerceAtLeast(0)
        val larger = bitmap
        bitmap = try {
            SkiaImage.makeFromBitmap(larger).use { it.drawnAt(dstWidth shl halvingsX, dstHeight shl halvingsY) }
        } finally {
            larger.close()
        }
    }
    return bitmap
}

/** How often [dst] can be doubled before it is within 2x of [src]. An exact 2x shrink needs no extra step. */
private fun halvingsBetween(src: Int, dst: Int): Int {
    var halvings = 0
    while (dst.toLong() shl (halvings + 1) < src) halvings++
    return halvings
}

private fun SkiaImage.drawnAt(dstWidth: Int, dstHeight: Int): Bitmap {
    val bitmap = Bitmap()
    try {
        check(bitmap.allocN32Pixels(dstWidth, dstHeight)) { "Could not allocate ${dstWidth}x$dstHeight pixels" }
        Canvas(bitmap).use { canvas ->
            canvas.drawImageRect(
                image = this,
                src = SkiaRect.makeWH(width.toFloat(), height.toFloat()),
                dst = SkiaRect.makeWH(dstWidth.toFloat(), dstHeight.toFloat()),
                samplingMode = SamplingMode.LINEAR,
                paint = null,
                strict = true,
            )
        }
        bitmap.setImmutable()
    } catch (t: Throwable) {
        bitmap.close()
        throw t
    }
    return bitmap
}

private fun isSvgSource(result: SourceFetchResult): Boolean {
    val mimeType = result.mimeType
    if (mimeType != null) {
        if (mimeType.equals("image/svg+xml", ignoreCase = true)) return true
        if (mimeType.startsWith("image/", ignoreCase = true) && !mimeType.contains("svg", ignoreCase = true)) {
            return false
        }
    }
    val fileName = result.source.fileOrNull()?.name
    if (fileName != null && fileName.endsWith(".svg", ignoreCase = true)) return true
    return runCatching {
        val peek = result.source.source().peek()
        if (!peek.request(1L) || peek.buffer.size <= 0L) return@runCatching false
        val first = peek.buffer[0].toInt() and 0xFF
        // Fast-reject binary raster formats (JPEG 0xFF, PNG 0x89, WebP 'R', GIF 'G', BMP 'B')
        // without allocating a ByteArray or String.
        if (first != '<'.code && first != 0xEF && first != ' '.code &&
            first != '\t'.code && first != '\r'.code && first != '\n'.code
        ) {
            return@runCatching false
        }
        peek.request(64L)
        val probeLen = minOf(64L, peek.buffer.size)
        if (probeLen <= 0L) return@runCatching false
        val probe = peek.readByteArray(probeLen)
            .decodeToString()
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        probe.startsWith("<")
    }.getOrDefault(false)
}
