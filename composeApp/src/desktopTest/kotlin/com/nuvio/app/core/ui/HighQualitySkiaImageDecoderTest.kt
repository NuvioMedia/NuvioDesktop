package com.nuvio.app.core.ui

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.toBitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect

class HighQualitySkiaImageDecoderTest {
    @Test
    fun largeDownscaleAveragesEverySourcePixel() {
        // Each block of 20 columns has two white ones in its middle, exactly where a 20x downscale that only
        // looks at the nearest pixels would sample. Averaging the block gives 10% white instead.
        val decoded = decode(size = 16, png = png(width = 320, height = 320) { canvas, white ->
            for (block in 0 until 16) canvas.drawRect(Rect.makeXYWH(block * 20f + 9f, 0f, 2f, 320f), white)
        })

        assertEquals(16 to 16, decoded.width to decoded.height)
        for (x in 0 until 16) {
            val red = decoded.getColor(x, 8) shr 16 and 0xFF
            assertTrue(red in 15..40, "Column $x should be about 26 (10% white) but was $red")
        }
    }

    @Test
    fun veryWideImageIsAveragedAlongItsLongSide() {
        // Two white columns in the middle of every 40, so 5% white.
        val decoded = decode(size = 16, png = png(width = 640, height = 4) { canvas, white ->
            for (block in 0 until 16) canvas.drawRect(Rect.makeXYWH(block * 40f + 19f, 0f, 2f, 4f), white)
        })

        assertEquals(16 to 1, decoded.width to decoded.height)
        for (x in 0 until 16) {
            val red = decoded.getColor(x, 0) shr 16 and 0xFF
            assertTrue(red in 4..30, "Column $x should be about 13 (5% white) but was $red")
        }
    }

    @Test
    fun veryTallImageIsAveragedAlongItsLongSide() {
        val decoded = decode(size = 16, png = png(width = 4, height = 640) { canvas, white ->
            for (block in 0 until 16) canvas.drawRect(Rect.makeXYWH(0f, block * 40f + 19f, 4f, 2f), white)
        })

        assertEquals(1 to 16, decoded.width to decoded.height)
        for (y in 0 until 16) {
            val red = decoded.getColor(0, y) shr 16 and 0xFF
            assertTrue(red in 4..30, "Row $y should be about 13 (5% white) but was $red")
        }
    }

    private fun decode(size: Int, png: ByteArray): Bitmap = runBlocking {
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .components { add(HighQualitySkiaImageDecoder.Factory()) }
            .build()
        val result = loader.execute(
            ImageRequest.Builder(PlatformContext.INSTANCE)
                .data(png)
                .size(size)
                .precision(Precision.INEXACT)
                .build(),
        )
        assertTrue(result is SuccessResult, result.toString())
        result.image.toBitmap()
    }

    private fun png(width: Int, height: Int, draw: (Canvas, Paint) -> Unit): ByteArray {
        val bitmap = Bitmap().apply { allocPixels(ImageInfo.makeN32Premul(width, height)) }
        Canvas(bitmap).use { canvas ->
            canvas.clear(0xFF000000.toInt())
            draw(canvas, Paint().apply { color = 0xFFFFFFFF.toInt() })
        }
        return Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.PNG)!!.bytes
    }
}
