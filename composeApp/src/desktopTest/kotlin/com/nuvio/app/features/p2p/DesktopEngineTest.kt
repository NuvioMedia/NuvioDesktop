package com.nuvio.app.features.p2p

import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.engine.NuvioEngineRuntime
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopEngineTest {
    @Test
    fun appOwnedRoutesDisableAutomaticInactivityExpiry() {
        val uploading = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = true,
            torrentProfile = P2pTorrentProfile.FAST,
            cacheSize = P2pCacheSize.GB_5,
            memoryStorageCapacityBytes = MinP2pMemoryStorageBytes,
        )
        val downloadOnly = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = false,
            torrentProfile = P2pTorrentProfile.SOFT,
            cacheSize = P2pCacheSize.NONE,
            memoryStorageCapacityBytes = MinP2pMemoryStorageBytes,
        )

        assertEquals(0, uploading.streamInactivityTimeoutMilliseconds)
        assertEquals(NuvioUploadMode.Unlimited, uploading.uploadMode)
        assertEquals(NuvioTorrentProfile.Fast, uploading.torrentProfile)
        assertEquals(P2pCacheSize.GB_5.bytes, uploading.diskCacheCapacityBytes)
        assertEquals(NuvioUploadMode.Disabled, downloadOnly.uploadMode)
        assertEquals(NuvioTorrentProfile.Soft, downloadOnly.torrentProfile)
        assertEquals(0L, downloadOnly.diskCacheCapacityBytes)
        assertEquals(NuvioStorageMode.Disk, uploading.storageMode)
        assertEquals(NuvioStorageMode.Disk, downloadOnly.storageMode)
    }

    @Test
    fun memoryOnlyCacheSelectsEngineMemoryStorage() {
        val config = buildNuvioEngineConfig(
            stateDirectory = File("state"),
            cacheDirectory = File("cache"),
            uploadEnabled = true,
            torrentProfile = P2pTorrentProfile.BALANCED,
            cacheSize = P2pCacheSize.MEMORY_ONLY,
            memoryStorageCapacityBytes = 256L * 1024L * 1024L,
        )

        assertEquals(NuvioStorageMode.Memory, config.storageMode)
        assertEquals(256L * 1024L * 1024L, config.memoryStorageCapacityBytes)
        assertEquals(0L, config.diskCacheCapacityBytes)
    }

    @Test
    fun memoryStorageCapacityFollowsSystemMemoryWithinDesktopBounds() {
        val gib = 1024L * 1024L * 1024L
        assertEquals(MinP2pMemoryStorageBytes, desktopP2pMemoryStorageCapacityBytes(0L))
        assertEquals(MinP2pMemoryStorageBytes, desktopP2pMemoryStorageCapacityBytes(512L * 1024L * 1024L))
        assertEquals(1L * gib, desktopP2pMemoryStorageCapacityBytes(8L * gib))
        assertEquals(2L * gib, desktopP2pMemoryStorageCapacityBytes(16L * gib))
        assertEquals(MaxDesktopP2pMemoryStorageBytes, desktopP2pMemoryStorageCapacityBytes(64L * gib))
    }

    @Test
    fun matchingUnsolicitedStopBecomesTerminalError() {
        assertEquals(
            P2pStreamingState.Error("stream expired after inactivity"),
            unexpectedStreamStopError(0L, "stream", "stream", "stream expired after inactivity", "unknown"),
        )
        assertEquals(
            P2pStreamingState.Error("unknown"),
            unexpectedStreamStopError(0L, "stream", "stream", "  ", "unknown"),
        )
    }

    @Test
    fun explicitAndStaleEventsAreIgnored() {
        assertNull(unexpectedStreamStopError(7L, "stream", "stream", "stopped", "unknown"))
        assertNull(unexpectedStreamStopError(0L, "old-stream", "stream", "stopped", "unknown"))
        assertNull(unexpectedTorrentError(9L, "torrent", "torrent", "failed", "unknown"))
        assertNull(unexpectedTorrentError(0L, "old-torrent", "torrent", "failed", "unknown"))
        assertNull(unexpectedTorrentError(0L, null, "torrent", "disk cache budget exceeded", "unknown"))
        assertEquals(
            P2pStreamingState.Error("file write failed"),
            unexpectedTorrentError(0L, "torrent", "torrent", "file write failed", "unknown"),
        )
    }

    @Test
    fun libraryNamesMatchPackagedFiles() {
        assertEquals("libnuvio_engine.dylib", DesktopEngineLibrary.libraryName(DesktopHostOs.MACOS))
        assertEquals("nuvio_engine.dll", DesktopEngineLibrary.libraryName(DesktopHostOs.WINDOWS))
        assertEquals("libnuvio_engine.so", DesktopEngineLibrary.libraryName(DesktopHostOs.LINUX))
    }

    @Test
    fun bundledEngineServesVerifiedTorrentDownloads() = runBlocking {
        val runtime = NuvioEngineRuntime.load(DesktopEngineLibrary.resolve())
        assertEquals("0.1.9", runtime.version)

        val root = Files.createTempDirectory("nuvio-engine-desktop-").toFile()
        try {
            val payload = "Local video fixture".encodeToByteArray()
            val sha1 = MessageDigest.getInstance("SHA-1")
            val info = "d6:lengthi${payload.size}e4:name9:video.mkv12:piece lengthi16384e6:pieces20:".encodeToByteArray() +
                sha1.digest(payload) + "7:privatei1ee".encodeToByteArray()
            val hash = sha1.digest(info).toHexString()
            val torrent = "d4:info".encodeToByteArray() + info + "e".encodeToByteArray()
            val cache = File(root, "cache")
            val directory = File(cache, "payload/$hash").apply { mkdirs() }
            File(directory, "video.mkv").writeBytes(payload)

            val engine = runtime.create(
                buildNuvioEngineConfig(
                    stateDirectory = File(root, "state").apply { mkdirs() },
                    cacheDirectory = cache,
                    uploadEnabled = false,
                    torrentProfile = P2pTorrentProfile.BALANCED,
                    cacheSize = P2pCacheSize.NONE,
                    memoryStorageCapacityBytes = MinP2pMemoryStorageBytes,
                ),
            )
            engine.use {
                withTimeout(15_000) {
                    assertEquals(hash, engine.addTorrent(torrent))
                    val stream = engine.prepareDownloadStream(
                        P2pStreamRequest(hash, fileIdx = 0),
                        knownTorrentIds = mutableSetOf(hash),
                        defaultTrackers = emptyList(),
                    )
                    try {
                        assertEquals(0, engine.readDownloadStats(stream.id).connectedPeers)
                        val connection = URI(stream.url).toURL().openConnection()
                        connection.connectTimeout = 5_000
                        connection.readTimeout = 5_000
                        assertContentEquals(payload, connection.getInputStream().use { it.readBytes() })
                    } finally {
                        engine.stopStream(stream.id)
                    }
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun nestedPayloadMovesToTheEnginePayloadDirectory() {
        val cacheDirectory = Files.createTempDirectory("nuvio-engine-cache-").toFile()
        try {
            val legacy = File(cacheDirectory, "payload/payload/$TORRENT_ID").apply { mkdirs() }
            File(legacy, "video.mkv").writeText("cached")

            migrateNestedPayloadDirectory(cacheDirectory)

            assertEquals("cached", File(cacheDirectory, "payload/$TORRENT_ID/video.mkv").readText())
            assertFalse(File(cacheDirectory, "payload/payload").exists())
        } finally {
            cacheDirectory.deleteRecursively()
        }
    }

    @Test
    fun nestedPayloadNeverReplacesCurrentPayload() {
        val cacheDirectory = Files.createTempDirectory("nuvio-engine-cache-").toFile()
        try {
            val current = File(cacheDirectory, "payload/$TORRENT_ID").apply { mkdirs() }
            File(current, "video.mkv").writeText("current")
            val legacy = File(cacheDirectory, "payload/payload/$TORRENT_ID").apply { mkdirs() }
            File(legacy, "video.mkv").writeText("stale")

            migrateNestedPayloadDirectory(cacheDirectory)

            assertEquals("current", File(current, "video.mkv").readText())
            assertFalse(File(cacheDirectory, "payload/payload").exists())
        } finally {
            cacheDirectory.deleteRecursively()
        }
    }

    @Test
    fun missingNestedPayloadLeavesCacheUntouched() {
        val cacheDirectory = Files.createTempDirectory("nuvio-engine-cache-").toFile()
        try {
            migrateNestedPayloadDirectory(cacheDirectory)

            assertTrue(cacheDirectory.listFiles().isNullOrEmpty())
        } finally {
            cacheDirectory.deleteRecursively()
        }
    }

    private companion object {
        const val TORRENT_ID = "0123456789abcdef0123456789abcdef01234567"
    }
}
