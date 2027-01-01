package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.serialization.Serializable
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

internal const val SEEK_PREVIEW_BUCKET_MS = 1_000L
internal const val SEEK_PREVIEW_THUMB_WIDTH = 320
internal const val SEEK_PREVIEW_THUMB_HEIGHT = 180
internal const val SEEK_PREVIEW_MAX_CONSECUTIVE_FAILURES = 3
internal const val SEEK_PREVIEW_IDLE_DISPOSE_MS = 180_000L
internal const val SEEK_PREVIEW_REFINE_DELAY_MS = 350L
internal const val SEEK_PREVIEW_CACHE_MAX_FILES = 2_000
internal const val SEEK_PREVIEW_CACHE_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1_000L

internal data class SeekThumbnailSource(
    val sourceUrl: String,
    val headerLines: List<String>,
    val lavfOptions: String,
    val decoderPriority: Int,
    val cacheKey: String = seekPreviewCacheKey(sourceUrl),
)

@Serializable
internal data class SeekPreviewPayload(
    val bucketMs: Long,
    val timeMs: Long,
    val image: String,
)

internal fun seekPreviewBucketMs(
    positionMs: Long,
    bucketMs: Long = SEEK_PREVIEW_BUCKET_MS,
): Long {
    if (positionMs <= 0L) return 0L
    return positionMs / bucketMs * bucketMs
}

/** Stable cache identity for a playback source: signed URL queries are ignored, local files include size/mtime. */
internal fun seekPreviewCacheSourceKey(sourceUrl: String): String {
    val trimmed = sourceUrl.trim()
    if (trimmed.isEmpty()) return ""
    val isHttp = trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    val normalized = if (isHttp) {
        trimmed.substringBefore('#').substringBefore('?')
    } else {
        trimmed
    }
    if (!isHttp) {
        val file = runCatching { File(normalized) }.getOrNull()
        if (file != null && file.isFile) {
            return "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        }
    }
    return normalized
}

internal fun seekPreviewCacheKey(sourceUrl: String): String {
    val normalized = seekPreviewCacheSourceKey(sourceUrl)
    if (normalized.isEmpty()) return "empty"
    val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { byte -> "%02x".format(byte) }.take(32)
}

internal interface SeekPreviewCache {
    fun read(cacheKey: String, bucketMs: Long): ByteArray?
    fun write(cacheKey: String, bucketMs: Long, jpeg: ByteArray)
}

internal object NoOpSeekPreviewCache : SeekPreviewCache {
    override fun read(cacheKey: String, bucketMs: Long): ByteArray? = null
    override fun write(cacheKey: String, bucketMs: Long, jpeg: ByteArray) = Unit
}

/** Persistent per-media thumbnail store under the desktop cache directory. */
internal class SeekPreviewDiskCache(
    private val rootDir: File = DesktopStorage.cacheDir.resolve("seek-previews").toFile(),
    private val maxFiles: Int = SEEK_PREVIEW_CACHE_MAX_FILES,
    private val maxAgeMs: Long = SEEK_PREVIEW_CACHE_MAX_AGE_MS,
) : SeekPreviewCache {
    private val writes = AtomicInteger(0)

    override fun read(cacheKey: String, bucketMs: Long): ByteArray? {
        val file = runCatching { fileFor(cacheKey, bucketMs) }.getOrNull() ?: return null
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return bytes.takeIf { it.isNotEmpty() }
    }

    override fun write(cacheKey: String, bucketMs: Long, jpeg: ByteArray) {
        if (jpeg.isEmpty()) return
        runCatching {
            val file = fileFor(cacheKey, bucketMs)
            val directory = file.parentFile ?: return@runCatching
            if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) return@runCatching
            val temporary = File(directory, "${file.name}.${System.nanoTime()}.tmp")
            temporary.writeBytes(jpeg)
            if (!temporary.renameTo(file)) {
                file.writeBytes(jpeg)
                temporary.delete()
            }
            if (writes.incrementAndGet() % 64 == 0) prune()
        }.onFailure { error ->
            Logger.withTag("SeekPreview").w(error) { "seek preview cache write failed" }
        }
    }

    private fun fileFor(cacheKey: String, bucketMs: Long): File {
        val safeKey = cacheKey
            .filter { char -> char.isLetterOrDigit() || char == '-' || char == '_' }
            .take(48)
            .ifEmpty { "media" }
        return File(File(rootDir, safeKey), "${bucketMs.coerceAtLeast(0L)}.jpg")
    }

    private fun prune() {
        val now = System.currentTimeMillis()
        val remaining = ArrayList<File>()
        rootDir.walkTopDown()
            .filter { file -> file.isFile && file.name.endsWith(".jpg") }
            .forEach { file ->
                if (maxAgeMs > 0L && now - file.lastModified() > maxAgeMs) {
                    file.delete()
                } else {
                    remaining.add(file)
                }
            }
        if (remaining.size > maxFiles) {
            remaining.sortBy { file -> file.lastModified() }
            val excess = remaining.size - maxFiles
            for (index in 0 until excess) {
                remaining[index].delete()
            }
        }
    }
}

/**
 * Generates seek-bar preview frames on a single background thread.
 *
 * The worker owns one headless libmpv thumbnailer per playback source. A hover first grabs the
 * nearest keyframe (fast on remote streams) and, once the pointer rests, refines it to the exact
 * frame. Exact frames are persisted to [cache]. Requests are coalesced so a fast hover only
 * decodes the latest pending position; when idle for [idleDisposeMs] the thumbnailer is released.
 */
internal class DesktopSeekPreviewGenerator(
    private val onPreviewReady: (epoch: Long, bucketMs: Long, timeMs: Long, image: String) -> Unit,
    private val createThumbnailer: (SeekThumbnailSource) -> Long = { source ->
        NativePlayerBridge.createThumbnailer(
            source.sourceUrl,
            source.headerLines.toTypedArray(),
            source.lavfOptions,
            source.decoderPriority,
        )
    },
    private val grabThumbnail: (handle: Long, positionMs: Long, width: Int, height: Int, exact: Boolean) -> ByteArray? = { handle, positionMs, width, height, exact ->
        NativePlayerBridge.grabThumbnail(handle, positionMs, width, height, exact)
    },
    private val disposeThumbnailer: (Long) -> Unit = { handle ->
        NativePlayerBridge.disposeThumbnailer(handle)
    },
    private val encodeThumbnail: (ByteArray, Int, Int) -> ByteArray? = ::encodeBgraToJpeg,
    private val cache: SeekPreviewCache = SeekPreviewDiskCache(),
    private val width: Int = SEEK_PREVIEW_THUMB_WIDTH,
    private val height: Int = SEEK_PREVIEW_THUMB_HEIGHT,
    private val bucketMs: Long = SEEK_PREVIEW_BUCKET_MS,
    private val idleDisposeMs: Long = SEEK_PREVIEW_IDLE_DISPOSE_MS,
    private val refineDelayMs: Long = SEEK_PREVIEW_REFINE_DELAY_MS,
) {
    private data class Request(
        val epoch: Long,
        val source: SeekThumbnailSource,
        val positionMs: Long,
        val prewarm: Boolean = false,
    )

    private enum class Outcome {
        FINAL,
        NEEDS_REFINE,
        FAILED,
        SKIPPED,
    }

    private val log = Logger.withTag("SeekPreview")
    private val lock = Object()
    private var validEpoch = 0L
    private var pending: Request? = null
    private var refine: Request? = null
    private var refineDueNanos = 0L
    private var closed = false
    private var worker: Thread? = null
    private var thumbnailerHandle = 0L
    private var thumbnailerEpoch = -1L
    private var failureEpoch = -1L
    private var consecutiveFailures = 0
    private var lastActivityNanos = 0L

    fun invalidate(epoch: Long) {
        synchronized(lock) {
            validEpoch = epoch
            pending = null
            refine = null
            lock.notifyAll()
        }
    }

    fun submit(epoch: Long, source: SeekThumbnailSource, positionMs: Long) {
        if (positionMs < 0L) return
        synchronized(lock) {
            if (closed || epoch != validEpoch) return
            pending = Request(epoch, source, positionMs)
            lastActivityNanos = System.nanoTime()
            ensureWorkerLocked()
            lock.notifyAll()
        }
    }

    /**
     * Warms the thumbnailer at the playback position as soon as a player is ready, so the first
     * seek-bar hover does not pay the stream-open/seek cost. Ignored when a thumbnailer for the
     * epoch already exists or when another request is already queued.
     */
    fun prewarm(epoch: Long, source: SeekThumbnailSource, positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        synchronized(lock) {
            if (closed || epoch != validEpoch) return
            if (pending != null || refine != null) return
            if (thumbnailerHandle != 0L && thumbnailerEpoch == epoch) return
            pending = Request(epoch, source, target, prewarm = true)
            lastActivityNanos = System.nanoTime()
            ensureWorkerLocked()
            lock.notifyAll()
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            pending = null
            refine = null
            lock.notifyAll()
        }
    }

    private fun ensureWorkerLocked() {
        if (worker?.isAlive == true) return
        worker = Thread({ runWorker() }, "nuvio-seek-preview").apply {
            isDaemon = true
            start()
        }
    }

    private fun runWorker() {
        while (true) {
            var request: Request? = null
            var refineRequest: Request? = null
            var disposeHandle = 0L
            synchronized(lock) {
                while (true) {
                    if (closed) break
                    if (thumbnailerHandle != 0L && thumbnailerEpoch != validEpoch) {
                        disposeHandle = thumbnailerHandle
                        thumbnailerHandle = 0L
                        thumbnailerEpoch = -1L
                        refine = null
                        break
                    }
                    val next = pending
                    if (next != null) {
                        pending = null
                        request = next
                        refine = null
                        break
                    }
                    val scheduledRefine = refine
                    if (scheduledRefine != null) {
                        val remainingMs = (refineDueNanos - System.nanoTime()) / 1_000_000L
                        if (remainingMs <= 0L) {
                            refineRequest = scheduledRefine
                            refine = null
                            break
                        }
                        lock.wait(remainingMs)
                        continue
                    }
                    if (thumbnailerHandle != 0L) {
                        val elapsedMs = (System.nanoTime() - lastActivityNanos) / 1_000_000L
                        val remainingMs = idleDisposeMs - elapsedMs
                        if (remainingMs <= 0L) {
                            // Release the idle mpv instance (and its network connection) until the
                            // next hover asks for a preview.
                            disposeHandle = thumbnailerHandle
                            thumbnailerHandle = 0L
                            thumbnailerEpoch = -1L
                            break
                        }
                        lock.wait(remainingMs)
                    } else {
                        lock.wait()
                    }
                }
            }
            if (disposeHandle != 0L) {
                disposeThumbnailerQuietly(disposeHandle)
                continue
            }
            if (refineRequest == null && request == null) {
                val leftover = synchronized(lock) {
                    val current = thumbnailerHandle
                    thumbnailerHandle = 0L
                    thumbnailerEpoch = -1L
                    current
                }
                if (leftover != 0L) disposeThumbnailerQuietly(leftover)
                return
            }
            val currentRequest = refineRequest ?: request ?: continue
            val exact = refineRequest != null
            val outcome = process(currentRequest, exact)
            synchronized(lock) {
                lastActivityNanos = System.nanoTime()
                if (!exact && outcome == Outcome.NEEDS_REFINE &&
                    !closed && currentRequest.epoch == validEpoch && pending == null
                ) {
                    refine = currentRequest
                    refineDueNanos = System.nanoTime() + refineDelayMs * 1_000_000L
                }
            }
        }
    }

    private fun process(request: Request, exact: Boolean): Outcome {
        synchronized(lock) {
            if (closed || request.epoch != validEpoch) return Outcome.SKIPPED
        }
        val bucket = seekPreviewBucketMs(request.positionMs, bucketMs)
        if (!exact && !request.prewarm) {
            val cached = cache.read(request.source.cacheKey, bucket)
            if (cached != null && cached.isNotEmpty()) {
                deliver(request, bucket, jpegBytesToDataUrl(cached))
                return Outcome.FINAL
            }
        }
        val thresholdReached = synchronized(lock) {
            failureEpoch == request.epoch && consecutiveFailures >= SEEK_PREVIEW_MAX_CONSECUTIVE_FAILURES
        }
        if (!exact && thresholdReached) {
            if (!request.prewarm) deliver(request, bucket, "")
            return Outcome.FAILED
        }
        val handle = ensureThumbnailer(request)
        if (handle == null) {
            if (!exact && !request.prewarm) {
                recordFailure(request.epoch)
                deliver(request, bucket, "")
            }
            return Outcome.FAILED
        }
        val superseded = synchronized(lock) {
            val newer = pending
            closed || request.epoch != validEpoch || (!exact && newer != null && newer.epoch == request.epoch)
        }
        if (superseded) return Outcome.SKIPPED
        val pixels = runCatching { grabThumbnail(handle, request.positionMs, width, height, exact) }
            .onFailure { error -> log.w(error) { "seek preview grab failed epoch=${request.epoch} exact=$exact" } }
            .getOrNull()
        if (pixels == null) {
            if (exact) return Outcome.FAILED
            if (!request.prewarm) {
                recordFailure(request.epoch)
                deliver(request, bucket, "")
            }
            return Outcome.FAILED
        }
        val jpeg = runCatching { encodeThumbnail(pixels, width, height) }
            .onFailure { error -> log.w(error) { "seek preview encode failed epoch=${request.epoch}" } }
            .getOrNull()
        if (jpeg == null || jpeg.isEmpty()) {
            if (exact) return Outcome.FAILED
            if (!request.prewarm) {
                recordFailure(request.epoch)
                deliver(request, bucket, "")
            }
            return Outcome.FAILED
        }
        synchronized(lock) {
            if (failureEpoch == request.epoch) {
                consecutiveFailures = 0
            }
        }
        if (exact) {
            cache.write(request.source.cacheKey, bucket, jpeg)
        }
        deliver(request, bucket, jpegBytesToDataUrl(jpeg))
        return if (exact) Outcome.FINAL else Outcome.NEEDS_REFINE
    }

    /** Returns a live thumbnailer handle for [request], or null if it could not be created. */
    private fun ensureThumbnailer(request: Request): Long? {
        var previousHandle = 0L
        synchronized(lock) {
            if (closed || request.epoch != validEpoch) return null
            if (thumbnailerHandle != 0L && thumbnailerEpoch == request.epoch) {
                return thumbnailerHandle
            }
            previousHandle = thumbnailerHandle
            thumbnailerHandle = 0L
            thumbnailerEpoch = -1L
        }
        if (previousHandle != 0L) disposeThumbnailerQuietly(previousHandle)
        val created = runCatching { createThumbnailer(request.source) }
            .onFailure { error -> log.w(error) { "seek preview thumbnailer create failed epoch=${request.epoch}" } }
            .getOrDefault(0L)
        if (created == 0L) return null
        var disposeCreated = false
        synchronized(lock) {
            if (closed || request.epoch != validEpoch) {
                disposeCreated = true
            } else {
                thumbnailerHandle = created
                thumbnailerEpoch = request.epoch
                if (failureEpoch != request.epoch) {
                    failureEpoch = request.epoch
                    consecutiveFailures = 0
                }
            }
        }
        if (disposeCreated) {
            disposeThumbnailerQuietly(created)
            return null
        }
        return created
    }

    private fun recordFailure(epoch: Long) {
        synchronized(lock) {
            if (failureEpoch != epoch) {
                failureEpoch = epoch
                consecutiveFailures = 0
            }
            consecutiveFailures += 1
        }
    }

    private fun deliver(request: Request, bucket: Long, image: String) {
        val valid = synchronized(lock) { !closed && request.epoch == validEpoch }
        if (!valid) return
        runCatching { onPreviewReady(request.epoch, bucket, request.positionMs, image) }
            .onFailure { error -> log.w(error) { "seek preview callback failed epoch=${request.epoch}" } }
    }

    private fun disposeThumbnailerQuietly(handle: Long) {
        runCatching { disposeThumbnailer(handle) }
            .onFailure { error -> log.w(error) { "seek preview thumbnailer dispose failed" } }
    }
}

internal fun jpegBytesToDataUrl(jpeg: ByteArray): String =
    "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)

/**
 * Converts libmpv's software-rendered BGRA buffer to JPEG bytes that the controls WebView can
 * show directly in an <img>. Runs on the preview worker thread.
 */
internal fun encodeBgraToJpegDataUrl(pixels: ByteArray, width: Int, height: Int): String? {
    val jpeg = encodeBgraToJpeg(pixels, width, height) ?: return null
    return jpegBytesToDataUrl(jpeg)
}

internal fun encodeBgraToJpeg(pixels: ByteArray, width: Int, height: Int): ByteArray? {
    if (width <= 0 || height <= 0) return null
    val pixelCount = width * height
    if (pixels.size < pixelCount * 4) return null
    val rgb = IntArray(pixelCount)
    var offset = 0
    for (index in 0 until pixelCount) {
        val blue = pixels[offset].toInt() and 0xFF
        val green = pixels[offset + 1].toInt() and 0xFF
        val red = pixels[offset + 2].toInt() and 0xFF
        rgb[index] = (red shl 16) or (green shl 8) or blue
        offset += 4
    }
    val buffered = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    buffered.setRGB(0, 0, width, height, rgb, 0, width)
    val writers = ImageIO.getImageWritersByFormatName("jpeg")
    if (!writers.hasNext()) return null
    val writer = writers.next()
    val output = ByteArrayOutputStream()
    try {
        ImageIO.createImageOutputStream(output).use { imageOutput ->
            writer.output = imageOutput
            val params = writer.defaultWriteParam
            if (params.canWriteCompressed()) {
                params.compressionMode = ImageWriteParam.MODE_EXPLICIT
                params.compressionQuality = 0.72f
            }
            writer.write(null, IIOImage(buffered, null, null), params)
        }
    } catch (error: Throwable) {
        logEncodeFailure(error)
        return null
    } finally {
        writer.dispose()
    }
    return output.toByteArray()
}

private val encodeFailureLog = AtomicInteger(0)

private fun logEncodeFailure(error: Throwable) {
    if (encodeFailureLog.incrementAndGet() <= 3) {
        Logger.withTag("SeekPreview").w(error) { "seek preview JPEG encode failed" }
    }
}
