package com.nuvio.app.features.streams

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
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

        compose.waitUntil(WAIT_MS) { decodedSizes(badge).isNotEmpty() }
        assertEquals(setOf(IntSize(64, 16)), decodedSizes(badge))
    }

    @Test
    fun badgeIsDecodedAgainForEveryDisplayScale() {
        val badge = badge(width = 1280, height = 320)
        var density by mutableStateOf(1f)
        compose.setContent { Chip(badge, density) }

        // Down as well as up: a larger decode left in the cache must not be reused and shrunk while drawing.
        // At 125% the padding rounds up, which leaves the image one pixel less than its nominal height.
        for ((scale, height) in listOf(2f to 32, 1f to 16, 1.25f to 19, 1.5f to 24)) {
            density = scale
            compose.waitUntil(WAIT_MS) { IntSize(height * 4, height) in decodedSizes(badge) }
            compose.waitForIdle()
            val drawn = compose.onNodeWithContentDescription(NAME).fetchSemanticsNode().size
            assertEquals(IntSize(height * 4, height), drawn, "Drawn size at scale $scale")
        }
    }

    @Test
    fun eachChipSizeGetsItsOwnDecode() {
        val badge = badge(width = 1280, height = 320)
        var size by mutableStateOf(StreamBadgeChipSize.PREVIEW)
        compose.setContent { Chip(badge, density = 1f, size = size) }
        compose.waitUntil(WAIT_MS) { decodedSizes(badge).isNotEmpty() }

        size = StreamBadgeChipSize.STREAM

        compose.waitUntil(WAIT_MS) { IntSize(64, 16) in decodedSizes(badge) }
    }

    @Test
    fun smallBadgeIsNotDecodedAboveItsOwnSize() {
        val badge = badge(width = 40, height = 10)
        compose.setContent { Chip(badge, density = 1f) }

        compose.waitUntil(WAIT_MS) { decodedSizes(badge).isNotEmpty() }
        assertEquals(setOf(IntSize(40, 10)), decodedSizes(badge))
    }

    @Composable
    private fun Chip(badge: File, density: Float, size: StreamBadgeChipSize = StreamBadgeChipSize.STREAM) {
        CompositionLocalProvider(LocalDensity provides Density(density)) {
            StreamBadgeChip(
                imageURL = "file:///${badge.invariantSeparatorsPath.removePrefix("/")}",
                name = NAME,
                tagColor = "",
                tagStyle = "",
                borderColor = "",
                size = size,
            )
        }
    }

    private fun decodedSizes(badge: File): Set<IntSize> {
        val cache = BadgeImageLoader.get(PlatformContext.INSTANCE).memoryCache ?: return emptySet()
        return cache.keys.filter { badge.name in it.key }
            .mapNotNull { key -> cache[key]?.image?.let { IntSize(it.width, it.height) } }
            .toSet()
    }

    private fun badge(width: Int, height: Int): File {
        val bitmap = Bitmap().apply { allocPixels(ImageInfo.makeN32Premul(width, height)) }
        val png = Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.PNG)!!.bytes
        return File.createTempFile("badge", ".png").also {
            it.writeBytes(png)
            files += it
        }
    }

    private companion object {
        const val NAME = "badge"
        const val WAIT_MS = 10_000L
    }
}
