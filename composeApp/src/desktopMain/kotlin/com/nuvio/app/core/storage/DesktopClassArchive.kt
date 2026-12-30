package com.nuvio.app.core.storage

import co.touchlab.kermit.Logger
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Looks after the per-user class archive (AppCDS) that Windows and Linux releases start with.
 *
 * The JVM writes the archive when the app closes for the first time and maps it on later starts,
 * which skips parsing and verifying the app's classes. The packaged launcher passes the path,
 * which is per user because the installation folder is not writable.
 *
 * The JVM does not replace a damaged archive, and it aborts on exit when the folder is missing,
 * so both are handled here.
 */
internal object DesktopClassArchive {
    private const val PATH_PROPERTY = "nuvio.desktop.classArchive"
    private const val CHECK_TIMEOUT_SECONDS = 60L
    private val log = Logger.withTag("DesktopClassArchive")

    fun prepare() {
        val archive = System.getProperty(PATH_PROPERTY)?.takeIf { it.isNotBlank() }?.let(Paths::get) ?: return
        // Before anything else can end the process: see above.
        runCatching { Files.createDirectories(archive.parent) }
            .onFailure { error -> log.w(error) { "could not create the class archive folder" } }
        thread(name = "Nuvio class archive", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            val classPath = System.getProperty("java.class.path").orEmpty()
            runCatching {
                refresh(
                    archive = archive,
                    classPath = classPath.split(File.pathSeparatorChar).filter { it.isNotBlank() }.map(Paths::get),
                    isUsable = { isUsableByJvm(it, classPath) },
                )
            }.onFailure { error -> log.w(error) { "could not refresh the class archive" } }
        }
    }

    /**
     * Drops archives of other versions, and this version's one when it is damaged or the app's
     * jars are not the ones it was recorded with. The JVM then records it again.
     */
    internal fun refresh(archive: Path, classPath: List<Path>, isUsable: (Path) -> Boolean) {
        val stampFile = archive.resolveSibling("${archive.fileName}.stamp")
        val checkedFile = archive.resolveSibling("${archive.fileName}.checked")
        val stamp = stampOf(classPath)
        val sameJars = readOrNull(stampFile) == stamp
        val keep = sameJars && isIntact(archive, checkedFile, isUsable)
        Files.newDirectoryStream(archive.parent, "*.jsa*").use { files ->
            files.filter { it != stampFile && !(keep && (it == archive || it == checkedFile)) }
                .forEach { file -> runCatching { Files.deleteIfExists(file) } }
        }
        if (!sameJars) Files.writeString(stampFile, stamp)
    }

    /** Each archive is checked once, on the first start after it was recorded. */
    private fun isIntact(archive: Path, checkedFile: Path, isUsable: (Path) -> Boolean): Boolean {
        if (!Files.isRegularFile(archive)) return true
        val recorded = "${Files.size(archive)}|${Files.getLastModifiedTime(archive).toMillis()}"
        if (readOrNull(checkedFile) == recorded) return true
        if (!isUsable(archive)) return false
        Files.writeString(checkedFile, recorded)
        return true
    }

    /**
     * The running JVM does not say whether it refused the archive, so a second one is asked.
     * Without an answer the archive stays: the app starts either way.
     */
    private fun isUsableByJvm(archive: Path, classPath: String): Boolean {
        val bin = Paths.get(System.getProperty("java.home"), "bin")
        val java = listOf("java.exe", "java").map(bin::resolve).firstOrNull { Files.isRegularFile(it) } ?: return true
        val process = ProcessBuilder(
            java.toString(),
            // Fail instead of starting without the archive.
            "-Xshare:on",
            "-XX:SharedArchiveFile=$archive",
            "-XX:+VerifySharedSpaces",
            "-cp",
            classPath,
            "-version",
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        if (!process.waitFor(CHECK_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return true
        }
        val usable = process.exitValue() == 0
        if (!usable) log.w { "the class archive is damaged and will be recorded again" }
        return usable
    }

    private fun readOrNull(file: Path): String? = if (Files.isRegularFile(file)) Files.readString(file) else null

    private fun stampOf(classPath: List<Path>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        classPath.forEach { jar ->
            val file = jar.toFile()
            // Not the folder: an AppImage is mounted somewhere else on every start.
            digest.update("${file.name}|${file.length()}|${file.lastModified()}\n".encodeToByteArray())
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }
}
