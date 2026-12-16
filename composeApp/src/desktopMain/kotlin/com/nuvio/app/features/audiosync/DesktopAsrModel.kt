package com.nuvio.app.features.audiosync

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.audiosync.asr.AsrModelFiles
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

internal object DesktopAsrModel {
    class RecognizerFiles(
        val encoder: String,
        val decoder: String,
        val joiner: String,
        val tokens: String,
        val provider: String,
    )

    private val log = Logger.withTag("NuvioAsrModel")
    private val downloading = AtomicBoolean(false)

    fun initialize() {
        SubtitleSyncStatus.modelActions = object : SpeechModelActions {
            override fun download() {
                startAudioSyncThread("NuvioAsrModelDownload") { downloadModel() }
            }

            override fun delete() {
                if (downloading.get()) return
                ortDirectory().deleteRecursively()
                onnxDirectory().deleteRecursively()
                publish()
            }
        }
        publish()
    }

    fun isReady(): Boolean = readyDirectory() != null

    fun recognizerFiles(): RecognizerFiles? {
        val (directory, format) = readyDirectory() ?: return null
        return RecognizerFiles(
            encoder = File(directory, "encoder.int8.${format.extension}").absolutePath,
            decoder = File(directory, "decoder.int8.${format.extension}").absolutePath,
            joiner = File(directory, "joiner.int8.${format.extension}").absolutePath,
            tokens = File(directory, AsrModelFiles.TOKENS).absolutePath,
            provider = provider(directory, format),
        )
    }

    private fun baseDirectory(): File = DesktopStorage.rootDir.resolve("audiosync/asr").toFile()

    private fun ortDirectory(): File = File(baseDirectory(), AsrModelFiles.ORT_VERSION)

    private fun onnxDirectory(): File = File(baseDirectory(), AsrModelFiles.ONNX_VERSION)

    private fun readyDirectory(): Pair<File, AsrModelFiles.Format>? {
        ortDirectory().takeIf { isComplete(it, AsrModelFiles.optimized) }?.let { return it to AsrModelFiles.Format.ORT }
        onnxDirectory().takeIf { isComplete(it, AsrModelFiles.legacy) }?.let { return it to AsrModelFiles.Format.ONNX }
        return null
    }

    private fun isComplete(directory: File, assets: List<AsrModelFiles.Asset>): Boolean =
        assets.all { asset -> File(directory, asset.name).let { it.isFile && it.length() == asset.size } }

    private fun provider(directory: File, format: AsrModelFiles.Format): String {
        val settings = AsrModelFiles.providerSettings(format, lowMemory = false)
        if (settings.isEmpty()) return "cpu"
        val config = File(directory, "cpu.conf")
        val text = settings.joinToString(separator = "\n", postfix = "\n")
        if (!config.isFile || config.readText() != text) config.writeText(text)
        return "cpu:${config.absolutePath}"
    }

    private fun publish(progress: Float = 0f, error: String? = null) {
        SubtitleSyncStatus.publishSpeechModel(
            SpeechModelState(
                supported = true,
                sizeMb = AsrModelFiles.DOWNLOAD_MB,
                downloaded = isReady(),
                downloading = downloading.get(),
                progress = progress,
                error = error,
            ),
        )
    }

    private fun downloadModel() {
        if (isReady()) {
            publish()
            return
        }
        if (!downloading.compareAndSet(false, true)) return
        var error: String? = null
        try {
            publish()
            val ortHost = AsrModelFiles.ORT_DOWNLOAD
            val ortFailure = if (ortHost != null) {
                downloadAll(ortDirectory(), AsrModelFiles.optimized) { ortHost + it }
                    ?.also { log.w { "optimized speech model unavailable ($it); downloading the upstream ONNX model" } }
                    ?: return
            } else {
                null
            }
            val onnxFailure = downloadAll(onnxDirectory(), AsrModelFiles.legacy) {
                AsrModelFiles.ONNX_DOWNLOAD + AsrModelFiles.ONNX_UPSTREAM_NAMES.getValue(it)
            } ?: return
            error = listOfNotNull(ortFailure, onnxFailure).joinToString("; ")
        } finally {
            downloading.set(false)
            publish(error = error)
        }
    }

    private fun downloadAll(
        directory: File,
        assets: List<AsrModelFiles.Asset>,
        url: (name: String) -> String,
    ): String? {
        if (!directory.isDirectory && !directory.mkdirs()) return "could not create model directory"
        val totalBytes = assets.sumOf { it.size }.coerceAtLeast(1L)
        var doneBytes = 0L
        for (asset in assets) {
            val file = File(directory, asset.name)
            if (!file.isFile || file.length() != asset.size) {
                val base = doneBytes
                fetch(url(asset.name), directory, asset) { bytes ->
                    publish(progress = ((base + bytes).toFloat() / totalBytes).coerceIn(0f, 1f))
                }?.let { return it }
            }
            doneBytes += asset.size
        }
        return if (isComplete(directory, assets)) null else "downloaded files are incomplete"
    }

    private fun fetch(url: String, directory: File, asset: AsrModelFiles.Asset, onBytes: (Long) -> Unit): String? {
        var connection: HttpURLConnection? = null
        return try {
            var location = URI.create(url)
            var redirects = 0
            while (true) {
                val current = (location.toURL().openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                }
                connection = current
                if (current.responseCode !in 300..399) break
                if (++redirects > 5) return "too many redirects"
                val next = current.getHeaderField("Location") ?: return "missing redirect location"
                location = location.resolve(next)
                current.disconnect()
            }
            val response = checkNotNull(connection)
            if (response.responseCode != 200) {
                log.w { "model download HTTP ${response.responseCode} for $url" }
                return "HTTP ${response.responseCode}"
            }
            response.inputStream.use { input -> saveVerified(input, directory, asset, onBytes) }
            null
        } catch (failure: Exception) {
            log.w { "model download failed for $url: ${failure.message}" }
            failure.message ?: failure.javaClass.simpleName
        } finally {
            connection?.disconnect()
        }
    }

    private fun saveVerified(input: InputStream, directory: File, asset: AsrModelFiles.Asset, onBytes: (Long) -> Unit) {
        val target = File(directory, asset.name)
        val partial = File(directory, asset.name + ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            var lastReport = 0L
            partial.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    written += read
                    if (written > asset.size) throw IOException("Model file exceeds expected size")
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    if (written - lastReport >= 512 * 1024) {
                        lastReport = written
                        onBytes(written)
                    }
                }
            }
            if (written != asset.size) throw IOException("Model file size $written != ${asset.size}")
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (hash != asset.sha256) throw IOException("Model file checksum mismatch")
            target.delete()
            if (!partial.renameTo(target)) throw IOException("Could not save model file")
            onBytes(written)
        } finally {
            partial.delete()
        }
    }
}
