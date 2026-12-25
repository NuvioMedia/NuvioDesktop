package com.nuvio.app.features.player

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.autosync.SubtitleCharsetDetector
import com.nuvio.app.features.streams.StreamSubtitle
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the pending download and the temporary mpv file for a single subtitle selection. */
internal class DesktopSubtitleLoader(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main.immediate),
    private val findSubtitle: (String) -> StreamSubtitle? = { null },
) {
    private val job = AtomicReference<Job?>(null)

    fun clear() {
        job.getAndSet(null)?.cancel()
    }

    fun load(url: String, attach: (String) -> Unit) {
        clear()
        val remote = url.startsWith("https://", true) || url.startsWith("http://", true)
        val local = url.startsWith("file:", true) || File(url).isAbsolute
        val extension = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
        if ((!remote && !local) || extension in nativeFormats) {
            attach(url)
            return
        }
        val subtitle = findSubtitle(url)
        val next = scope.launch(start = CoroutineStart.LAZY) {
            var copy: File? = null
            try {
                val path = try {
                    withContext(Dispatchers.IO) {
                        val text = if (remote) {
                            downloadPlayerSubtitle(url, subtitle?.headers.orEmpty(), subtitle?.language)
                        } else {
                            readLocalSubtitle(url, subtitle?.language) ?: return@withContext url
                        }
                        if ("-->" !in text || '\u0000' in text) return@withContext url
                        val format = PlayerSubtitleCueParser.fileExtension(text, url)
                        if (format != "srt" && format != "vtt") return@withContext url
                        val repaired = DesktopSubtitleRtlFix.repair(text)
                        // Reuse the HTTP response even for LTR, since addon links can be single-use.
                        if (!remote && repaired === text) return@withContext url
                        ensureActive()
                        val directory = Files.createDirectories(DesktopStorage.cacheDir.resolve("subtitles"))
                        val temp = Files.createTempFile(directory, "mpv-", ".$format").toFile()
                        temp.deleteOnExit()
                        copy = temp
                        temp.writeText(repaired)
                        temp.absolutePath
                    }
                } catch (_: Exception) {
                    ensureActive()
                    url
                }
                ensureActive()
                attach(path)
                // mpv opens the file asynchronously. Keep it until the selection changes.
                if (copy != null) awaitCancellation()
            } finally {
                copy?.let { file -> withContext(NonCancellable + Dispatchers.IO) { file.delete() } }
            }
        }
        job.getAndSet(next)?.cancel()
        next.start()
    }

    private fun readLocalSubtitle(url: String, language: String?): String? {
        val file = if (url.startsWith("file:", true)) File(URI(url)) else File(url)
        if (!file.isFile || file.length() > MAX_BYTES) return null
        val bytes = file.inputStream().use { it.readNBytes(MAX_BYTES + 1) }
        if (bytes.size > MAX_BYTES) return null
        return SubtitleCharsetDetector.decode(bytes, languageHint = language)
    }

    private companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
        val nativeFormats = setOf("ass", "ssa", "ttml", "dfxp", "xml", "idx", "sub", "sup")
    }
}
