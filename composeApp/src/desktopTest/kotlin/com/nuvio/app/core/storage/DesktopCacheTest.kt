package com.nuvio.app.core.storage

import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Comparator
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DesktopCacheTest {
    @Test
    fun jar_resources_are_installed_once_per_entry_version() {
        val namespace = "test-${UUID.randomUUID()}"
        val workDir = Files.createTempDirectory("desktop-cache-test")
        try {
            val first = byteArrayOf(1, 2, 3)
            val firstUrl = jarResource(workDir.resolve("first.jar"), first)
            val firstDirectory = DesktopCache.installVersionedResources(namespace, mapOf("lib.bin" to firstUrl))
            assertContentEquals(first, Files.readAllBytes(firstDirectory.resolve("lib.bin")))
            assertEquals(firstDirectory, DesktopCache.installVersionedResources(namespace, mapOf("lib.bin" to firstUrl)))

            val second = byteArrayOf(4, 5, 6, 7)
            val secondUrl = jarResource(workDir.resolve("second.jar"), second)
            val secondDirectory = DesktopCache.installVersionedResources(namespace, mapOf("lib.bin" to secondUrl))
            assertNotEquals(firstDirectory, secondDirectory)
            assertContentEquals(second, Files.readAllBytes(secondDirectory.resolve("lib.bin")))
            // This process still uses the first version, so installing the second one keeps it.
            assertContentEquals(first, Files.readAllBytes(firstDirectory.resolve("lib.bin")))
        } finally {
            deleteRecursively(DesktopStorage.cacheDir.resolve(namespace))
            deleteRecursively(workDir)
        }
    }

    @Test
    fun file_resources_are_installed() {
        val namespace = "test-${UUID.randomUUID()}"
        val workDir = Files.createTempDirectory("desktop-cache-test")
        try {
            val source = workDir.resolve("lib.bin")
            Files.write(source, byteArrayOf(9, 8, 7))
            val directory = DesktopCache.installVersionedResources(namespace, mapOf("lib.bin" to source.toUri().toURL()))
            assertContentEquals(byteArrayOf(9, 8, 7), Files.readAllBytes(directory.resolve("lib.bin")))
        } finally {
            deleteRecursively(DesktopStorage.cacheDir.resolve(namespace))
            deleteRecursively(workDir)
        }
    }

    @Test
    fun installing_a_version_keeps_the_previous_one_and_deletes_older_unused_versions() {
        val namespace = "test-${UUID.randomUUID()}"
        val namespaceDirectory = DesktopStorage.cacheDir.resolve(namespace)
        try {
            // Before markers existed only the directory time is available.
            val previous = versionDirectory(namespaceDirectory, "0123456789abcdef01234567", daysAgo = 1, marker = false)
            // The marker time wins over the directory time, which creating the marker just set to now.
            val older = versionDirectory(namespaceDirectory, "89abcdef0123456789abcdef", daysAgo = 2, marker = true)
            val oldest = versionDirectory(namespaceDirectory, "fedcba9876543210fedcba98", daysAgo = 3, marker = false)
            val otherDirectory = Files.createDirectories(namespaceDirectory.resolve("payload"))
            val versionNamedFile = Files.write(namespaceDirectory.resolve("abcdefabcdefabcdefabcdef"), byteArrayOf(3))

            val current = DesktopCache.installVersionedFiles(namespace, mapOf("lib.bin" to byteArrayOf(4)))

            assertTrue(Files.isRegularFile(previous.resolve("fonts/font.ttf")))
            assertFalse(Files.exists(older))
            assertFalse(Files.exists(oldest))
            assertTrue(Files.isDirectory(otherDirectory))
            assertTrue(Files.isRegularFile(versionNamedFile))
            assertContentEquals(byteArrayOf(4), Files.readAllBytes(current.resolve("lib.bin")))
        } finally {
            deleteRecursively(namespaceDirectory)
        }
    }

    @Test
    fun versions_in_use_by_another_process_are_kept() {
        val namespace = "test-${UUID.randomUUID()}"
        val namespaceDirectory = DesktopStorage.cacheDir.resolve(namespace)
        val workDir = Files.createTempDirectory("desktop-cache-test")
        try {
            val previous = versionDirectory(namespaceDirectory, "0123456789abcdef01234567", daysAgo = 1, marker = true)
            val inUse = versionDirectory(namespaceDirectory, "89abcdef0123456789abcdef", daysAgo = 2, marker = true)
            val holder = holdSharedLock(inUse.resolve(DesktopCache.InUseMarkerName), workDir)
            try {
                DesktopCache.installVersionedFiles(namespace, mapOf("lib.bin" to byteArrayOf(2)))
                assertTrue(Files.isRegularFile(inUse.resolve("lib.bin")))
            } finally {
                holder.outputStream.close()
                assertTrue(holder.waitFor(30, TimeUnit.SECONDS))
            }

            DesktopCache.installVersionedFiles(namespace, mapOf("lib.bin" to byteArrayOf(2)))
            assertFalse(Files.exists(inUse))
            assertTrue(Files.isRegularFile(previous.resolve("lib.bin")))
        } finally {
            deleteRecursively(namespaceDirectory)
            deleteRecursively(workDir)
        }
    }

    private fun versionDirectory(parent: Path, name: String, daysAgo: Long, marker: Boolean): Path {
        val directory = Files.createDirectories(parent.resolve(name).resolve("fonts")).parent
        Files.write(directory.resolve("lib.bin"), byteArrayOf(1))
        Files.write(directory.resolve("fonts/font.ttf"), byteArrayOf(2))
        val lastUsed = FileTime.from(Instant.now().minus(daysAgo, ChronoUnit.DAYS))
        if (marker) {
            Files.setLastModifiedTime(Files.createFile(directory.resolve(DesktopCache.InUseMarkerName)), lastUsed)
        } else {
            Files.setLastModifiedTime(directory, lastUsed)
        }
        return directory
    }

    // Holds a shared lock on the marker from a separate JVM, as another running Nuvio would, until stdin closes.
    private fun holdSharedLock(marker: Path, workDir: Path): Process {
        val source = workDir.resolve("HoldSharedLock.java")
        Files.writeString(
            source,
            """
            import java.nio.channels.FileChannel;
            import java.nio.file.Path;
            import java.nio.file.StandardOpenOption;

            public class HoldSharedLock {
                public static void main(String[] args) throws Exception {
                    try (FileChannel channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.CREATE,
                            StandardOpenOption.READ, StandardOpenOption.WRITE);
                         var lock = channel.lock(0, Long.MAX_VALUE, true)) {
                        System.out.println("locked");
                        System.out.flush();
                        System.in.read();
                    }
                }
            }
            """.trimIndent(),
        )
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process = ProcessBuilder(java, source.toString(), marker.toString())
            .redirectErrorStream(true)
            .start()
        assertEquals("locked", process.inputStream.bufferedReader().readLine())
        return process
    }

    private fun jarResource(jar: Path, bytes: ByteArray): URL {
        JarOutputStream(Files.newOutputStream(jar)).use { output ->
            output.putNextEntry(JarEntry("native/lib.bin"))
            output.write(bytes)
            output.closeEntry()
        }
        return URL("jar:${jar.toUri()}!/native/lib.bin")
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            // Markers of versions this test JVM installed stay open until it exits.
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }
}
