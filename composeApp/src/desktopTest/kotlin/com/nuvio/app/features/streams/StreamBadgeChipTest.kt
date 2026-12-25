package com.nuvio.app.features.streams

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import coil3.PlatformContext
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.junit.Rule

/**
 * Only the decoder averages source pixels. A badge decoded larger than it is drawn is shrunk again while
 * drawing, which skips pixels and makes its text jagged.
 */
class StreamBadgeChipTest {
    @get:Rule
    val compose = createComposeRule()

    private val files = mutableListOf<File>()

    @AfterTest
    fun deleteBadges() = files.forEach { it.delete() }

    @Test
    fun largeBadgeIsDecodedAtTheSizeItIsDrawn() {
        val badge = badge(width = 1280, height = 320)
        compose.setContent { Chip(badge, density = 1f) }

        compose.waitUntil(5_000) { decodedSize(badge) != null }
        assertEquals(64 to 16, decodedSize(badge))
    }

    @Test
    fun badgeIsDecodedAgainWhenTheDisplayScaleChanges() {
        val badge = badge(width = 1280, height = 320)
        var density by mutableStateOf(1f)
        compose.setContent { Chip(badge, density) }
        compose.waitUntil(5_000) { decodedSize(badge) != null }

        density = 2f

        compose.waitUntil(5_000) { decodedSize(badge) == 128 to 32 }
    }

    @Test
    fun smallBadgeIsNotDecodedAboveItsOwnSize() {
        val badge = badge(width = 40, height = 10)
        compose.setContent { Chip(badge, density = 1f) }

        compose.waitUntil(5_000) { decodedSize(badge) != null }
        assertEquals(40 to 10, decodedSize(badge))
    }

    @Composable
    private fun Chip(badge: File, density: Float) {
        CompositionLocalProvider(LocalDensity provides Density(density)) {
            StreamBadgeChip(
                imageURL = "file:///${badge.invariantSeparatorsPath.removePrefix("/")}",
                name = "badge",
                tagColor = "",
                tagStyle = "",
                borderColor = "",
                size = StreamBadgeChipSize.STREAM,
            )
        }
    }

    private fun decodedSize(badge: File): Pair<Int, Int>? {
        val cache = BadgeImageLoader.get(PlatformContext.INSTANCE).memoryCache ?: return null
        val key = cache.keys.firstOrNull { badge.name in it.key } ?: return null
        return cache[key]?.image?.let { it.width to it.height }
    }

    private fun badge(width: Int, height: Int): File {
        val bitmap = Bitmap().apply { allocPixels(ImageInfo.makeN32Premul(width, height)) }
        val png = Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.PNG)!!.bytes
        return File.createTempFile("badge", ".png").also {
            it.writeBytes(png)
            files += it
        }
    }
}
