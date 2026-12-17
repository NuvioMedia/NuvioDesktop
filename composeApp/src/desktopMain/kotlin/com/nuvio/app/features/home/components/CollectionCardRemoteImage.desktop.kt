package com.nuvio.app.features.home.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.ui.NuvioAsyncImage as AsyncImage
import com.nuvio.app.core.ui.NuvioDesktopImageScaling
import com.nuvio.app.core.ui.NuvioPosterShape
import com.nuvio.app.core.ui.aspectRatio
import com.nuvio.app.core.ui.automaticPosterResolution
import com.nuvio.app.core.ui.posterScalingForSize
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.isSuccess
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode

private const val MAX_FRAME_DIMENSION = 512

// How many decoded gif bytes we're willing to keep on disk between app runs.
private const val MAX_DISK_CACHE_FILES = 200

private val desktopGifHttpClient by lazy {
    HttpClient(CIO) {
        followRedirects = true
        engine {
            requestTimeout = 15_000
        }
    }
}

private val downloadSemaphore = Semaphore(4)

// Disk-persisted cache of raw gif bytes, so a gif that was ever hovered doesn't need to hit
// the network again on the next app launch - only the very first hover ever pays network cost.
private val gifDiskCacheDir: Path by lazy {
    DesktopStorage.cacheDir.resolve("gif-cache").also {
        runCatching { Files.createDirectories(it) }
    }
}

private fun gifDiskCacheFile(url: String): Path {
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(url.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return gifDiskCacheDir.resolve("$hash.gif")
}

private fun readGifDiskCache(url: String): ByteArray? = runCatching {
    val file = gifDiskCacheFile(url)
    if (Files.exists(file)) Files.readAllBytes(file) else null
}.getOrNull()

private fun writeGifDiskCache(url: String, bytes: ByteArray) {
    runCatching {
        val target = gifDiskCacheFile(url)
        Files.createDirectories(target.parent)
        val pending = Files.createTempFile(target.parent, target.fileName.toString(), ".part")
        try {
            Files.write(pending, bytes)
            runCatching {
                Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }.getOrElse {
                Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(pending)
        }
        trimGifDiskCache()
    }
}

// Best-effort LRU trim so the cache folder doesn't grow unbounded over many app sessions.
private fun trimGifDiskCache() {
    runCatching {
        val files = Files.list(gifDiskCacheDir).use { it.toList() }
        if (files.size <= MAX_DISK_CACHE_FILES) return
        files
            .sortedBy { runCatching { Files.getLastModifiedTime(it) }.getOrNull() }
            .take(files.size - MAX_DISK_CACHE_FILES)
            .forEach { runCatching { Files.deleteIfExists(it) } }
    }
}

internal class GifCodecHolder(
    val codec: Codec,
    val frameDelaysMs: List<Long>,
    val width: Int,
    val height: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    val needsScale: Boolean,
)

private fun GifCodecHolder.decodeFrame(index: Int, target: Bitmap, fullBitmap: Bitmap?) {
    if (fullBitmap == null) {
        synchronized(codec) { codec.readPixels(target, index) }
        return
    }
    synchronized(codec) { codec.readPixels(fullBitmap, index) }
    val image = Image.makeFromBitmap(fullBitmap)
    try {
        Canvas(target).use { canvas ->
            canvas.drawImageRect(
                image,
                Rect.makeWH(width.toFloat(), height.toFloat()),
                Rect.makeWH(targetWidth.toFloat(), targetHeight.toFloat()),
                SamplingMode.LINEAR,
                null,
                true,
            )
        }
    } finally {
        image.close()
    }
}

// LRU Cache holding raw GIF Codecs (max 15 items in memory, tiny compressed bytes ~10-20MB total)
private val gifCodecCache = object : LinkedHashMap<String, GifCodecHolder?>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GifCodecHolder?>?): Boolean {
        // A visible/hovered card can retain this holder after cache eviction.
        // Codec is a Skia Managed object: let its cleaner release native memory
        // after the last user drops it. Explicit close here invalidates a live
        // card's codec and makes its next readPixels call crash in native code.
        return size > 15
    }
}

// URLs confirmed to decode as a single still frame. Tracked separately from gifCodecCache
// (capped at 15 heavy native codecs) so scrolling past 15 static hover cards does not evict
// them and repeatedly re-fetch/re-decode the same still images.
private const val MAX_STATIC_IMAGE_URLS = 2_048
private val staticImageUrls = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean =
        size > MAX_STATIC_IMAGE_URLS
}

// Long-lived scope for background prefetch/decode work that should survive a single card's
// composition (e.g. the card scrolls off-screen right after a prefetch was kicked off).
private val gifLoaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

// Tracks in-flight loads so two composables hovering/prefetching the same url concurrently
// share one download+decode instead of racing two network requests.
private val inFlightGifLoads = mutableMapOf<String, Deferred<GifCodecHolder?>>()

// A decoded still image can be remembered without an animation. A failed load is retryable.
private class DecodedGif(val holder: GifCodecHolder?)

private fun isGifLoadResolved(url: String): Boolean = synchronized(gifCodecCache) {
    gifCodecCache.containsKey(url) || staticImageUrls.containsKey(url)
}

internal suspend fun loadDesktopGifCodec(url: String): GifCodecHolder? {
    val deferred = synchronized(gifCodecCache) {
        if (staticImageUrls.containsKey(url)) return null
        if (gifCodecCache.containsKey(url)) return gifCodecCache[url]

        inFlightGifLoads[url] ?: gifLoaderScope.async(start = CoroutineStart.LAZY) {
            val decoded = downloadSemaphore.withPermit { loadGifContent(url) }
            if (decoded != null) {
                synchronized(gifCodecCache) {
                    if (decoded.holder != null) {
                        staticImageUrls.remove(url)
                        gifCodecCache[url] = decoded.holder
                    } else {
                        gifCodecCache.remove(url)
                        staticImageUrls[url] = Unit
                    }
                }
            }
            decoded?.holder
        }.also { load ->
            inFlightGifLoads[url] = load
            load.invokeOnCompletion {
                synchronized(gifCodecCache) {
                    if (inFlightGifLoads[url] === load) inFlightGifLoads.remove(url)
                }
            }
        }
    }
    return deferred.await()
}

private suspend fun loadGifContent(url: String): DecodedGif? {
    val cachedBytes = readGifDiskCache(url)
    if (cachedBytes != null) {
        decodeGifBytes(cachedBytes)?.let { decoded ->
            if (decoded.holder == null) {
                runCatching { Files.deleteIfExists(gifDiskCacheFile(url)) }
            }
            return decoded
        }
        runCatching { Files.deleteIfExists(gifDiskCacheFile(url)) }
    }

    return try {
        val response = desktopGifHttpClient.get(url) {
            header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            )
        }
        if (!response.status.isSuccess()) return null

        val bytes = response.body<ByteArray>()
        val decoded = decodeGifBytes(bytes) ?: return null
        if (decoded.holder != null) {
            writeGifDiskCache(url, bytes)
        }
        decoded
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
}

private fun decodeGifBytes(bytes: ByteArray): DecodedGif? {
    val codec = try {
        Codec.makeFromData(Data.makeFromBytes(bytes))
    } catch (_: Exception) {
        return null
    }

    var retained = false
    try {
        val count = codec.frameCount
        val w = codec.width
        val h = codec.height
        if (count < 1 || w <= 0 || h <= 0) return null
        if (count == 1) return DecodedGif(null)

        val scale = if (w > MAX_FRAME_DIMENSION || h > MAX_FRAME_DIMENSION) {
            minOf(MAX_FRAME_DIMENSION.toFloat() / w, MAX_FRAME_DIMENSION.toFloat() / h)
        } else 1f

        val tw = (w * scale).toInt().coerceAtLeast(1)
        val th = (h * scale).toInt().coerceAtLeast(1)
        val needsScale = tw != w || th != h

        val delays = List(count) { i ->
            val duration = codec.getFrameInfo(i).duration
            if (duration > 0) duration.toLong() else 100L
        }
        val decoded = DecodedGif(GifCodecHolder(codec, delays, w, h, tw, th, needsScale))
        retained = true
        return decoded
    } catch (_: Exception) {
        return null
    } finally {
        if (!retained) codec.close()
    }
}

@Composable
internal actual fun CollectionCardRemoteImage(
    imageUrl: String,
    staticImageUrl: String?,
    contentDescription: String,
    modifier: Modifier,
    contentScale: ContentScale,
    animateIfPossible: Boolean,
) {
    val hoverInteractionSource = remember { MutableInteractionSource() }
    val isHovered by hoverInteractionSource.collectIsHoveredAsState()

    val shouldAnimate = animateIfPossible && (isHovered || staticImageUrl.isNullOrBlank())

    var composeBitmap by remember(imageUrl) { mutableStateOf<ImageBitmap?>(null) }

    // Prefetch as soon as the card becomes visible (not on hover) so the codec is already
    // downloaded/decoded and cached by the time the user actually hovers - hover then reads
    // straight from gifCodecCache with zero network/decode delay.
    if (animateIfPossible) {
        LaunchedEffect(imageUrl) {
            if (!isGifLoadResolved(imageUrl)) {
                loadDesktopGifCodec(imageUrl)
            }
        }
    }

    if (shouldAnimate) {
        var codecHolder by remember(imageUrl) {
            mutableStateOf(synchronized(gifCodecCache) { gifCodecCache[imageUrl] })
        }

        LaunchedEffect(imageUrl) {
            if (codecHolder == null && !isGifLoadResolved(imageUrl)) {
                codecHolder = loadDesktopGifCodec(imageUrl)
            }
        }

        val currentHolder = codecHolder
        if (currentHolder != null && currentHolder.frameDelaysMs.isNotEmpty()) {
            LaunchedEffect(imageUrl, currentHolder) {
                val buffers = listOf(Bitmap(), Bitmap())
                val fullBitmap = if (currentHolder.needsScale) Bitmap() else null
                try {
                    val target = ImageInfo.makeN32Premul(currentHolder.targetWidth, currentHolder.targetHeight)
                    if (!buffers.all { it.allocPixels(target) }) return@LaunchedEffect
                    val source = ImageInfo.makeN32Premul(currentHolder.width, currentHolder.height)
                    if (fullBitmap?.allocPixels(source) == false) return@LaunchedEffect

                    var frameIndex = 0
                    var back = 0
                    while (true) {
                        val decodedFrame = withContext(Dispatchers.Default) {
                            runCatching {
                                currentHolder.decodeFrame(frameIndex, buffers[back], fullBitmap)
                                buffers[back].asComposeImageBitmap()
                            }.getOrNull()
                        }
                        if (decodedFrame != null) {
                            composeBitmap = decodedFrame
                            back = 1 - back
                        }

                        delay(currentHolder.frameDelaysMs.getOrElse(frameIndex) { 100L })
                        frameIndex = (frameIndex + 1) % currentHolder.frameDelaysMs.size
                    }
                } finally {
                    composeBitmap = null
                    buffers.forEach(Bitmap::close)
                    fullBitmap?.close()
                }
            }
        }
    } else {
        composeBitmap = null
    }

    val context = LocalPlatformContext.current
    val displayImageUrl = if (animateIfPossible) {
        staticImageUrl?.takeIf { it.isNotBlank() } ?: imageUrl
    } else {
        imageUrl
    }
    val request = remember(context, displayImageUrl) {
        ImageRequest.Builder(context)
            .data(displayImageUrl)
            .memoryCacheKey("home-collection:$displayImageUrl")
            .diskCacheKey(displayImageUrl)
            .build()
    }

    BoxWithConstraints(modifier = modifier.hoverable(hoverInteractionSource)) {
        val scaling = if (
            automaticPosterResolution && contentScale == ContentScale.Crop &&
            displayImageUrl == staticImageUrl && !displayImageUrl.substringBefore('?').endsWith(".gif", ignoreCase = true) &&
            constraints.hasFixedWidth && constraints.hasFixedHeight && constraints.maxHeight > 0
        ) {
            val shape = when {
                constraints.maxWidth > constraints.maxHeight -> NuvioPosterShape.Landscape
                constraints.maxWidth < constraints.maxHeight -> NuvioPosterShape.Poster
                else -> NuvioPosterShape.Square
            }
            posterScalingForSize(constraints.maxWidth.toFloat(), shape.aspectRatio)
        } else {
            NuvioDesktopImageScaling.Card
        }
        // Stacked Base Layer: uses NuvioAsyncImage with desktop high-quality background downscaling
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            modifier = Modifier.matchParentSize(),
            contentScale = contentScale,
            filterQuality = FilterQuality.Medium,
            desktopImageScaling = scaling,
        )

        val animatedFrame = composeBitmap
        if (animatedFrame != null) {
            Image(
                bitmap = animatedFrame,
                contentDescription = contentDescription,
                modifier = Modifier.matchParentSize(),
                contentScale = contentScale,
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}
