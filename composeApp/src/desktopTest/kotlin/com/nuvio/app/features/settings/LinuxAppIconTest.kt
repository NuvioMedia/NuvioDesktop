package com.nuvio.app.features.settings

import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class LinuxAppIconTest {
    private val appImage = "/home/me/Applications/Nuvio.AppImage"

    private fun entry(exec: String) = """
        [Desktop Entry]
        Name=Nuvio
        Exec=$exec %u
        Icon=appimagekit_Nuvio
        Actions=Remove;

        [Desktop Action Remove]
        Icon=AppImageLauncher
        Exec=/usr/bin/remove "$exec"
    """.trimIndent() + "\n"

    private fun withDataHome(block: (dataHome: Path, applications: Path) -> Unit) {
        val root = Files.createTempDirectory("linux-icons")
        try {
            block(root, Files.createDirectories(root.resolve("applications")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun everyIconIsAppliedToTheAppImageEntryAndOriginalRestoresIt() = withDataHome { dataHome, applications ->
        val nuvio = applications.resolve("nuvio.desktop").apply { writeText(entry(appImage)) }
        val other = applications.resolve("other.desktop").apply { writeText(entry("/usr/bin/other")) }

        for (icon in AppIconOption.entries - AppIconOption.ORIGINAL) {
            LinuxAppIconUpdater.updateAppImageEntries(icon, dataHome, appImage)
            val file = dataHome.resolve("nuvio/${icon.desktopIconPath}.png")
            assertEquals(256, ImageIO.read(file.toFile()).width, icon.key)
            assertEquals(
                entry(appImage).replace("Icon=appimagekit_Nuvio", "Icon=$file\nX-Nuvio-Original-Icon=appimagekit_Nuvio"),
                nuvio.readText(),
            )
        }
        LinuxAppIconUpdater.updateAppImageEntries(AppIconOption.ORIGINAL, dataHome, appImage)
        assertEquals(entry(appImage), nuvio.readText())
        assertEquals(entry("/usr/bin/other"), other.readText())
    }

    @Test
    fun packageEntryIsOverriddenAndOriginalRemovesTheOverride() = withDataHome { dataHome, applications ->
        val system = dataHome.resolve("nuvio.desktop").apply { writeText(entry("/opt/nuvio/bin/Nuvio")) }
        val override = applications.resolve("nuvio.desktop")

        LinuxAppIconUpdater.updatePackageEntry(AppIconOption.ORIGINAL, dataHome, system)
        assertFalse(Files.exists(override))
        LinuxAppIconUpdater.updatePackageEntry(AppIconOption.COPPER, dataHome, system)
        val icon = dataHome.resolve("nuvio/${AppIconOption.COPPER.desktopIconPath}.png")
        assertEquals("Icon=$icon", override.readText().lines().first { it.startsWith("Icon=") })
        assertEquals(entry("/opt/nuvio/bin/Nuvio"), system.readText())
        LinuxAppIconUpdater.updatePackageEntry(AppIconOption.ORIGINAL, dataHome, system)
        assertFalse(Files.exists(override))
    }
}
