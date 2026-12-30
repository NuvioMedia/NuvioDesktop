package com.nuvio.app.core.storage

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopClassArchiveTest {
    private val root = createTempDirectory("nuvio-class-archive")
    private val jar = root.resolve("app.jar").apply { writeText("jar") }
    private val folder = Files.createDirectories(root.resolve("ClassArchive"))
    private val archive = folder.resolve("1.0.0.jsa")

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    private var checks = 0

    private fun refresh(usable: Boolean = true) =
        DesktopClassArchive.refresh(archive, listOf(jar)) {
            checks++
            usable
        }

    private fun Path.record() = apply { writeText("archive") }

    @Test
    fun keepsTheArchiveRecordedWithTheSameJars() {
        refresh()
        archive.record()
        refresh()
        assertTrue(archive.exists())
    }

    @Test
    fun dropsTheArchiveWhenAJarChanged() {
        refresh()
        archive.record()
        Files.setLastModifiedTime(jar, FileTime.fromMillis(1_000))
        refresh()
        assertFalse(archive.exists())
    }

    @Test
    fun dropsADamagedArchive() {
        refresh()
        archive.record()
        refresh(usable = false)
        assertFalse(archive.exists())
    }

    @Test
    fun checksEachRecordedArchiveOnce() {
        refresh()
        assertEquals(0, checks)
        archive.record()
        refresh()
        refresh()
        assertEquals(1, checks)
        archive.writeText("recorded again")
        refresh()
        assertEquals(2, checks)
    }

    @Test
    fun leavesOtherFilesAlone() {
        val other = folder.resolve("settings.properties").record()
        refresh()
        archive.record()
        refresh(usable = false)
        assertTrue(other.exists())
    }

    @Test
    fun dropsArchivesOfOtherVersions() {
        val old = folder.resolve("0.9.0.jsa").record()
        val oldStamp = folder.resolve("0.9.0.jsa.stamp").record()
        refresh()
        assertFalse(old.exists())
        assertFalse(oldStamp.exists())
    }
}
