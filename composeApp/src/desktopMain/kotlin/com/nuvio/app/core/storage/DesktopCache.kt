package com.nuvio.app.core.storage

import co.touchlab.kermit.Logger
import java.io.IOException
import java.net.JarURLConnection
import java.net.URL
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Instant

internal object DesktopCache {
    internal const val InUseMarkerName = ".in-use"
    private val VersionDirectoryName = Regex("[0-9a-f]{24}")
    private val log = Logger.withTag("DesktopCache")

    // Shared locks on the marker of each version this process installed, held until it exits. Another Nuvio
    // process sharing the cache (an older or newer build) then never deletes files this one still loads.
    private val inUseMarkers = mutableMapOf<Path, FileChannel>()

    fun installVersionedFiles(namespace: String, files: Map<String, ByteArray>): Path {
        require(files.isNotEmpty())
        val directory = versionedDirectory(namespace, files)
        markInUse(directory)
        files.forEach { (relativePath, bytes) ->
            writeIfChanged(resolveTarget(directory, relativePath), bytes)
        }
        deleteUnusedVersions(directory)
        return directory
    }

    fun installVersionedResources(namespace: String, resources: Map<String, URL>): Path {
        require(resources.isNotEmpty())
        val directory = versionedDirectory(
            namespace,
            resources.mapValues { (_, url) -> resourceStamp(url).toByteArray(Charsets.UTF_8) },
        )
        markInUse(directory)
        resources.forEach { (relativePath, url) ->
            val target = resolveTarget(directory, relativePath)
            if (!Files.exists(target)) {
                url.openStream().use { input ->
                    writeAtomically(target) { pending -> Files.copy(input, pending, StandardCopyOption.REPLACE_EXISTING) }
                }
            }
        }
        deleteUnusedVersions(directory)
        return directory
    }

    private fun markInUse(directory: Path) {
        synchronized(inUseMarkers) {
            if (directory in inUseMarkers) return
            runCatching {
                Files.createDirectories(directory)
                val channel = openMarker(directory)
                // Null only while another process deletes this version; installing then writes the files again.
                val lock = runCatching { channel.tryLock(0, Long.MAX_VALUE, true) }
                    .onFailure { channel.close() }
                    .getOrThrow()
                if (lock == null) {
                    channel.close()
                } else {
                    inUseMarkers[directory] = channel
                    Files.setLastModifiedTime(directory.resolve(InUseMarkerName), FileTime.from(Instant.now()))
                }
            }.onFailure { error -> log.w(error) { "could not mark $directory as in use" } }
        }
    }

    // Every update installs new versions next to the old ones; without this each one stays on disk for good.
    // The most recently used other version is kept as well: switching between two builds, such as an installed
    // release and a test build, or reinstalling the previous release, then does not extract the libraries again.
    private fun deleteUnusedVersions(current: Path) {
        val namespaceDirectory = current.parent ?: return
        val siblings = runCatching {
            Files.newDirectoryStream(namespaceDirectory) { candidate ->
                candidate != current &&
                    VersionDirectoryName.matches(candidate.fileName.toString()) &&
                    Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)
            }.use { it.toList() }
        }.getOrDefault(emptyList())
        siblings.sortedByDescending(::lastUsed).drop(1).forEach { sibling ->
            runCatching { deleteIfUnused(sibling) }
                .onFailure { error -> log.w(error) { "could not delete unused cache version $sibling" } }
        }
    }

    // The marker's time is set on each launch that uses the version. Directories from builds before markers
    // existed fall back to their own time, which is when their files were extracted.
    private fun lastUsed(directory: Path): FileTime = runCatching {
        val marker = directory.resolve(InUseMarkerName)
        Files.getLastModifiedTime(if (Files.exists(marker)) marker else directory)
    }.getOrDefault(FileTime.fromMillis(0))

    private fun deleteIfUnused(directory: Path) {
        if (synchronized(inUseMarkers) { directory in inUseMarkers }) return
        val marker = directory.resolve(InUseMarkerName)
        openMarker(directory).use { channel ->
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } ?: return
            // Keep the lock while deleting: a process of this version that starts meanwhile cannot mark it and
            // writes its files again, so the final directory delete below fails and leaves them in place.
            deleteTree(directory, keep = marker)
            lock.release()
        }
        Files.deleteIfExists(marker)
        Files.deleteIfExists(directory)
    }

    private fun openMarker(directory: Path): FileChannel = FileChannel.open(
        directory.resolve(InUseMarkerName),
        StandardOpenOption.CREATE,
        StandardOpenOption.READ,
        StandardOpenOption.WRITE,
    )

    // Does not follow links: a link inside the directory is removed, not its target.
    private fun deleteTree(root: Path, keep: Path) {
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (file != keep) Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    if (dir != root) Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    private fun versionedDirectory(namespace: String, versionInputs: Map<String, ByteArray>): Path {
        require(namespace.isNotBlank())
        val digest = MessageDigest.getInstance("SHA-256")
        versionInputs.toSortedMap().forEach { (path, bytes) ->
            digest.update(path.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(bytes)
        }
        val version = digest.digest().joinToString("") { byte -> "%02x".format(byte) }.take(24)
        val directory = DesktopStorage.cacheDir.resolve(namespace).resolve(version).normalize()
        require(directory.startsWith(DesktopStorage.cacheDir))
        return directory
    }

    private fun resolveTarget(directory: Path, relativePath: String): Path {
        val target = directory.resolve(relativePath).normalize()
        require(target.startsWith(directory))
        return target
    }

    private fun resourceStamp(url: URL): String =
        when (val connection = url.openConnection()) {
            is JarURLConnection -> connection.jarEntry.let { entry -> "${entry.size}:${entry.crc}" }
            else -> "${connection.contentLengthLong}:${connection.lastModified}"
        }

    private fun writeIfChanged(target: Path, bytes: ByteArray) {
        if (Files.exists(target) && Files.readAllBytes(target).contentEquals(bytes)) return
        writeAtomically(target) { pending -> Files.write(pending, bytes) }
    }

    internal fun writeAtomically(target: Path, write: (Path) -> Unit) {
        Files.createDirectories(target.parent)
        val pending = Files.createTempFile(target.parent, target.fileName.toString(), ".part")
        try {
            write(pending)
            runCatching {
                Files.move(
                    pending,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }.getOrElse {
                Files.move(pending, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(pending) }
        }
    }
}
