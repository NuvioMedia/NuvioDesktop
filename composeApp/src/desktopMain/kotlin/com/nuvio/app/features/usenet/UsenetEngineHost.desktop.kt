package com.nuvio.app.features.usenet

import com.nuvio.app.core.storage.DesktopCache
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The engine executable this build ships: the release pinned in `usenet-engine.json`, fetched by
 * Gradle for the build's platform. macOS keeps it in the app bundle's resources, where packaging
 * signs it; Windows and Linux carry it in the app's jar and copy it to the cache before starting it.
 */
internal object DesktopUsenetEngineBinary {
    /** Set to an engine built from source to run it instead, as `-Dnuvio.usenet.engine=/path`. */
    private const val OVERRIDE_PROPERTY = "nuvio.usenet.engine"

    /** Whether an engine is built for this computer: Windows and Linux on x64, and macOS. */
    val isAvailable: Boolean by lazy {
        val x64 = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT) in setOf("amd64", "x86_64", "x64")
        when (DesktopHostOs.current) {
            DesktopHostOs.MACOS -> true
            DesktopHostOs.WINDOWS, DesktopHostOs.LINUX -> x64
            DesktopHostOs.UNKNOWN -> false
        }
    }

    private val directory: String get() = when (DesktopHostOs.current) {
        DesktopHostOs.MACOS -> "macos"
        DesktopHostOs.WINDOWS -> "windows"
        else -> "linux"
    }

    private val name: String get() = if (DesktopHostOs.current == DesktopHostOs.WINDOWS) "nuvio-usenet.exe" else "nuvio-usenet"

    /** The executable to start; null when this build has none. */
    fun resolve(): File? {
        if (!isAvailable) return null
        System.getProperty(OVERRIDE_PROPERTY)?.takeIf(String::isNotBlank)?.let { return File(it).takeIf(File::isFile) }
        return packaged() ?: extracted()
    }

    private fun packaged(): File? =
        System.getProperty("compose.application.resources.dir")
            ?.takeIf(String::isNotBlank)
            ?.let { File(it, "native/$directory/$name") }
            ?.takeIf(File::isFile)

    private fun extracted(): File? {
        val resource = DesktopUsenetEngineBinary::class.java.getResource("/native/$directory/$name") ?: return null
        val file = DesktopCache.installVersionedResources("nuvio-usenet/$directory", mapOf(name to resource))
            .resolve(name)
            .toFile()
        // A copied file keeps no execute permission on Linux.
        if (!file.canExecute()) file.setExecutable(true, true)
        return file
    }
}

/** Runs the engine as a child process, as Android does. */
internal class DesktopUsenetEngineHost : UsenetEngineHost {
    @Volatile private var process: Process? = null

    private val reader = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "usenet-sidecar-io").apply { isDaemon = true }
    }

    override val nzbCacheDir: String
        get() = DesktopStorage.cacheDir.resolve(UsenetSidecar.NZB_CACHE_DIR).toString()

    // The engine reads the system's trust store itself on Windows, macOS and Linux.
    override fun certificates(): List<String> = emptyList()

    override fun start(bootstrap: String, mark: (String) -> Unit): String {
        val binary = DesktopUsenetEngineBinary.resolve()
        if (binary == null || !binary.canExecute()) {
            throw UsenetPreparationException("The Usenet engine is missing from this build.", UsenetPreparationException.Scope.ENGINE)
        }
        val child = ProcessBuilder(binary.absolutePath).start()
        mark("sidecar_spawned")
        process = child
        reader.execute { drainQuietly(child.errorStream) }
        // Keep stdin open until stop. When the app exits, even abruptly, the pipe closes and the
        // engine stops on its own.
        child.outputStream.write((bootstrap + "\n").toByteArray())
        child.outputStream.flush()
        mark("sidecar_bootstrap_sent")
        val ready = reader.submit<String> {
            child.inputStream.bufferedReader().readLine() ?: throw IOException("Usenet engine exited before startup")
        }
        try {
            return ready.get(15, TimeUnit.SECONDS)
        } catch (e: Exception) {
            ready.cancel(true)
            throw e
        }
    }

    override fun isRunning(): Boolean = process?.isAlive == true

    override fun stop() {
        val child = process ?: return
        process = null
        runCatching { child.outputStream.close() }
        runCatching { if (!child.waitFor(2, TimeUnit.SECONDS)) child.destroyForcibly() }
        runCatching { child.inputStream.close() }; runCatching { child.errorStream.close() }
    }

    override fun clearNzbCache() {
        File(nzbCacheDir).listFiles()?.forEach { it.delete() }
    }

    private companion object {
        /**
         * Reads the engine's stderr until it ends, keeping none of it: no credentials in the app's logs.
         * Stopping the engine closes the stream under this read, which then throws.
         */
        fun drainQuietly(input: InputStream) {
            try {
                input.use { stream ->
                    val bytes = ByteArray(4096)
                    while (stream.read(bytes) >= 0) {
                        // Discarded.
                    }
                }
            } catch (_: IOException) {
            }
        }
    }
}
