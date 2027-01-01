package com.nuvio.app.features.player.desktop

import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val previewTestSource = SeekThumbnailSource(
    sourceUrl = "https://example.invalid/video.mp4",
    headerLines = listOf("User-Agent: test"),
    lavfOptions = "",
    decoderPriority = 1,
)

private val sampleJpeg = byteArrayOf(1, 2, 3)

private data class PreviewResult(val bucketMs: Long, val timeMs: Long, val image: String)

private class RecordingPreviewCache : SeekPreviewCache {
    data class Entry(val cacheKey: String, val bucketMs: Long, val bytes: ByteArray)

    val writes = CopyOnWriteArrayList<Entry>()
    private val store = ConcurrentHashMap<String, ByteArray>()

    private fun mapKey(cacheKey: String, bucketMs: Long) = "$cacheKey|$bucketMs"

    override fun read(cacheKey: String, bucketMs: Long): ByteArray? = store[mapKey(cacheKey, bucketMs)]

    override fun write(cacheKey: String, bucketMs: Long, jpeg: ByteArray) {
        val copy = jpeg.copyOf()
        writes += Entry(cacheKey, bucketMs, copy)
        store[mapKey(cacheKey, bucketMs)] = copy
    }
}

class DesktopSeekPreviewTest {
    @Test
    fun bucketRoundsDownToWholeSeconds() {
        assertEquals(0L, seekPreviewBucketMs(0L))
        assertEquals(0L, seekPreviewBucketMs(999L))
        assertEquals(1_000L, seekPreviewBucketMs(1_000L))
        assertEquals(1_000L, seekPreviewBucketMs(1_999L))
        assertEquals(5_000L, seekPreviewBucketMs(5_999L))
    }

    @Test
    fun cacheKeyIgnoresSignedQueryTokens() {
        assertEquals(
            seekPreviewCacheKey("https://cdn.example/movie.mp4?token=one"),
            seekPreviewCacheKey("https://cdn.example/movie.mp4?token=two"),
        )
        assertTrue(
            seekPreviewCacheKey("https://cdn.example/one.mp4") !=
                seekPreviewCacheKey("https://cdn.example/two.mp4"),
        )
    }

    @Test
    fun encodesBgraPixelsAsJpegDataUrl() {
        val width = 8
        val height = 4
        val pixels = ByteArray(width * height * 4)
        for (index in 0 until width * height) {
            pixels[index * 4] = 0x20
            pixels[index * 4 + 1] = 0x80.toByte()
            pixels[index * 4 + 2] = 0xE0.toByte()
            pixels[index * 4 + 3] = 0xFF.toByte()
        }
        val dataUrl = encodeBgraToJpegDataUrl(pixels, width, height)
        assertNotNull(dataUrl)
        val prefix = "data:image/jpeg;base64,"
        assertTrue(dataUrl.startsWith(prefix))
        val jpeg = Base64.getDecoder().decode(dataUrl.removePrefix(prefix))
        assertTrue(jpeg.size > 100)
        assertEquals(0xFF.toByte(), jpeg[0])
        assertEquals(0xD8.toByte(), jpeg[1])
    }

    @Test
    fun rejectsUndersizedPixelBuffers() {
        assertEquals(null, encodeBgraToJpeg(ByteArray(10), width = 4, height = 4))
        assertEquals(null, encodeBgraToJpeg(ByteArray(64), width = 0, height = 4))
    }

    @Test
    fun diskCacheRoundTripsFramesPerMedia() {
        val directory = Files.createTempDirectory("seek-preview-cache").toFile()
        try {
            val cache = SeekPreviewDiskCache(rootDir = directory)
            cache.write("abc123", 2_000L, byteArrayOf(1, 2, 3))
            val cached = cache.read("abc123", 2_000L)
            assertNotNull(cached)
            assertTrue(cached.contentEquals(byteArrayOf(1, 2, 3)))
            assertEquals(null, cache.read("abc123", 3_000L))
            assertEquals(null, cache.read("other", 2_000L))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun deliversPreviewForRequestedPosition() {
        val results = CopyOnWriteArrayList<PreviewResult>()
        val latch = CountDownLatch(1)
        val generator = DesktopSeekPreviewGenerator(
            onPreviewReady = { _, bucket, time, image ->
                results += PreviewResult(bucket, time, image)
                latch.countDown()
            },
            createThumbnailer = { 7L },
            grabThumbnail = { _, _, _, _, _ -> ByteArray(16) },
            disposeThumbnailer = {},
            encodeThumbnail = { _, _, _ -> sampleJpeg },
            cache = NoOpSeekPreviewCache,
            refineDelayMs = 10_000L,
        )
        try {
            generator.invalidate(1L)
            generator.submit(1L, previewTestSource, 2_500L)
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            val result = results.single()
            assertEquals(2_000L, result.bucketMs)
            assertEquals(2_500L, result.timeMs)
            assertEquals(jpegBytesToDataUrl(sampleJpeg), result.image)
        } finally {
            generator.close()
        }
    }

    @Test
    fun fastPreviewRefinesToExactFrameAndPersistsOnlyExact() {
        val results = CopyOnWriteArrayList<PreviewResult>()
        val deliveries = CountDownLatch(2)
        val exactFlags = CopyOnWriteArrayList<Boolean>()
        val cache = RecordingPreviewCache()
        val fastPixels = byteArrayOf(1)
        val exactPixels = byteArrayOf(2)
        val fastJpeg = byteArrayOf(10, 11)
        val exactJpeg = byteArrayOf(20, 21)
        val generator = DesktopSeekPreviewGenerator(
            onPreviewReady = { _, bucket, time, image ->
                results += PreviewResult(bucket, time, image)
                deliveries.countDown()
            },
            createThumbnailer = { 11L },
            grabThumbnail = { _, _, _, _, exact ->
                exactFlags += exact
                if (exact) exactPixels else fastPixels
            },
            disposeThumbnailer = {},
            encodeThumbnail = { pixels, _, _ ->
                if (pixels[0] == fastPixels[0]) fastJpeg else exactJpeg
            },
            cache = cache,
            refineDelayMs = 30L,
        )
        try {
            generator.invalidate(1L)
            generator.submit(1L, previewTestSource, 4_200L)
            assertTrue(deliveries.await(2, TimeUnit.SECONDS))
            assertEquals(listOf(false, true), exactFlags.toList())
            assertEquals(2, results.size)
            assertEquals(4_000L, results[0].bucketMs)
            assertEquals(jpegBytesToDataUrl(fastJpeg), results[0].image)
            assertEquals(jpegBytesToDataUrl(exactJpeg), results[1].image)
            val write = cache.writes.single()
            assertEquals(previewTestSource.cacheKey, write.cacheKey)
            assertEquals(4_000L, write.bucketMs)
            assertTrue(write.bytes.contentEquals(exactJpeg))
        } finally {
            generator.close()
        }
    }

    @Test
    fun cachedExactFrameSkipsThumbnailer() {
        val cache = RecordingPreviewCache()
        cache.write(previewTestSource.cacheKey, 2_000L, byteArrayOf(9, 8, 7))
        val results = CopyOnWriteArrayList<PreviewResult>()
        val latch = CountDownLatch(1)
        val creations = AtomicInteger(0)
        val grabs = AtomicInteger(0)
        val generator = DesktopSeekPreviewGenerator(
            onPreviewReady = { _, bucket, time, image ->
                results += PreviewResult(bucket, time, image)
                latch.countDown()
            },
            createThumbnailer = {
                creations.incrementAndGet()
                3L
            },
            grabThumbnail = { _, _, _, _, _ ->
                grabs.incrementAndGet()
                null
            },
            disposeThumbnailer = {},
            encodeThumbnail = { _, _, _ -> null },
            cache = cache,
        )
        try {
            generator.invalidate(1L)
            generator.submit(1L, previewTestSource, 2_500L)
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(0, creations.get())
            assertEquals(0, grabs.get())
            assertEquals(jpegBytesToDataUrl(byteArrayOf(9, 8, 7)), results.single().image)
        } finally {
            generator.close()
        }
    }

    @Test
    fun prewarmLoadsThumbnailerAtPlaybackPosition() {
        val results = CopyOnWriteArrayList<PreviewResult>()
        val latch = CountDownLatch(1)
        val exactFlags = CopyOnWriteArrayList<Boolean>()
        val generator = DesktopSeekPreviewGenerator(
            onPreviewReady = { _, bucket, time, image ->
                results += PreviewResult(bucket, time, image)
                latch.countDown()
            },
            createThumbnailer = { 13L },
            grabThumbnail = { _, _, _, _, exact ->
                exactFlags += exact
                ByteArray(16)
            },
            disposeThumbnailer = {},
            encodeThumbnail = { _, _, _ -> sampleJpeg },
            cache = NoOpSeekPreviewCache,
            refineDelayMs = 10_000L,
        )
        try {
            generator.invalidate(1L)
            generator.prewarm(1L, previewTestSource, 30_000L)
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(30_000L, results.single().timeMs)
            assertEquals(listOf(false), exactFlags.toList())
        } finally {
            generator.close()
        }
    }

    @Test
    fun disposesIdleThumbnailerBetweenHovers() {
        val delivered = CountDownLatch(1)
        val disposed = CountDownLatch(1)
        val generator = DesktopSeekPreviewGenerator(
            onPreviewReady = { _, _, _, _ -> delivered.countDown() },
            createThumbnailer = { 21L },
            grabThumbnail = { _, _, _, _, _ -> ByteArray(16) },
            disposeThumbnailer = { handle ->
                if (handle == 21L) disposed.countDown()
            },
            encodeThumbnail = { _, _, _ -> sampleJpeg },
            cache = NoOpSeekPreviewCache,
            idleDisposeMs = 40L,
            refineDelayMs = 10L,
        )
        try {
            generator.invalidate(1L)
            generator.submit(1L, previewTestSource, 1_500L)
            assertTrue(delivered.await(2, TimeUnit.SECONDS))
            assertTrue(disposed.await(2, TimeUnit.SECONDS))
        } finally {
            generator.close()
        }
    }

    @Test
    fun ignoresRequestsForStaleEpochs() {
        val grabs = AtomicInteger(0)
        val latch = CountDownLatch(1)
        val callbackCount = AtomicInteger(0)
        val generator = DesktopSeekPreviewGenerator(
            onPreviewReady = { _, _, _, _ ->
                callbackCount.incrementAndGet()
                latch.countDown()
            },
            createThumbnailer = { 9L },
            grabThumbnail = { _, _, _, _, _ ->
                grabs.incrementAndGet()
                ByteArray(16)
            },
            disposeThumbnailer = {},
            encodeThumbnail = { _, _, _ -> sampleJpeg },
            cache = NoOpSeekPreviewCache,
            refineDelayMs = 10_000L,
        )
        try {
            generator.invalidate(2L)
            generator.submit(1L, previewTestSource, 1_000L)
            Thread.sleep(100)
            assertEquals(0, grabs.get())
            assertEquals(0, callbackCount.get())
            generator.submit(2L, previewTestSource, 3_000L)
            assertTrue(latch.await(2, TimeUnit.SECONDS))
            assertEquals(1, grabs.get())
        } finally {
            generator.close()
        }
    }

    @Test
    fun stopsGrabbingAfterRepeatedFailures() {
        val grabs = AtomicInteger(0)
        val deliveries = AtomicInteger(0)
        val generator = DesktopSeekPreviewGenerator(
            onPreviewReady = { _, _, _, _ -> deliveries.incrementAndGet() },
            createThumbnailer = { 5L },
            grabThumbnail = { _, _, _, _, _ ->
                grabs.incrementAndGet()
                null
            },
            disposeThumbnailer = {},
            encodeThumbnail = { _, _, _ -> sampleJpeg },
            cache = NoOpSeekPreviewCache,
        )
        try {
            generator.invalidate(1L)
            val total = SEEK_PREVIEW_MAX_CONSECUTIVE_FAILURES + 2
            for (bucket in 1..total) {
                val deliveredBefore = deliveries.get()
                generator.submit(1L, previewTestSource, bucket * 1_000L)
                val deadline = System.currentTimeMillis() + 2_000L
                while (deliveries.get() <= deliveredBefore && System.currentTimeMillis() < deadline) {
                    Thread.sleep(5)
                }
                assertEquals(bucket, deliveries.get())
            }
            assertEquals(SEEK_PREVIEW_MAX_CONSECUTIVE_FAILURES, grabs.get())
        } finally {
            generator.close()
        }
    }
}
