package com.nuvio.app.features.settings

import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.updater.appImageEnvName
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.imageio.ImageIO
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Launchers and most taskbars take the icon from the desktop entry, not from the window.
 * Flatpak is not covered: the sandbox cannot write to the host's desktop entries.
 */
internal object LinuxAppIconUpdater {
    private const val originalIconKey = "X-Nuvio-Original-Icon"
    private val systemEntry = Path.of("/usr/share/applications/nuvio.desktop")

    /** Also runs on startup, because AppImage integration tools rewrite the entry after an update. */
    suspend fun refresh(icon: AppIconOption) {
        if (DesktopHostOs.current != DesktopHostOs.LINUX) return
        withContext(Dispatchers.IO) {
            runCatching {
                val dataHome = System.getenv("XDG_DATA_HOME")?.takeIf { it.startsWith("/") }?.let(Path::of)
                    ?: Path.of(System.getProperty("user.home"), ".local/share")
                val appImage = System.getenv(appImageEnvName)?.takeIf { it.isNotBlank() }
                val packaged = System.getProperty("jpackage.app-path").orEmpty().startsWith("/opt/nuvio/")
                when {
                    appImage != null -> updateAppImageEntries(icon, dataHome, appImage)
                    packaged -> updatePackageEntry(icon, dataHome, systemEntry)
                }
            }
        }
    }

    internal fun updateAppImageEntries(icon: AppIconOption, dataHome: Path, appImage: String) {
        val applications = dataHome.resolve("applications")
        if (!Files.isDirectory(applications)) return
        val entries = Files.list(applications).use { files ->
            files.filter { it.extension == "desktop" && Files.isRegularFile(it) }.toList()
        }
        for (entry in entries) {
            runCatching {
                val text = entry.readText()
                if (value(text, "Exec")?.contains(appImage) != true) return@runCatching
                val updated = withIcon(text, icon, dataHome)
                if (updated != text) replace(entry, updated)
            }
        }
    }

    /** The packaged entry belongs to root, so a user entry with the same name overrides it. */
    internal fun updatePackageEntry(icon: AppIconOption, dataHome: Path, systemEntry: Path) {
        if (!Files.isRegularFile(systemEntry)) return
        val override = dataHome.resolve("applications").resolve(systemEntry.fileName)
        val systemText = systemEntry.readText()
        val text = if (Files.exists(override)) override.readText() else systemText
        val updated = withIcon(text, icon, dataHome)
        when {
            updated == text -> Unit
            updated == systemText -> Files.deleteIfExists(override)
            else -> replace(override, updated)
        }
    }

    private fun withIcon(text: String, icon: AppIconOption, dataHome: Path): String {
        val current = value(text, "Icon") ?: return text
        val original = value(text, originalIconKey)
        val target = if (icon == AppIconOption.ORIGINAL) original ?: return text else iconFile(icon, dataHome).toString()
        val lines = text.split("\n").toMutableList()
        val group = mainGroup(lines)
        val iconLine = group.first { lines[it].startsWith("Icon=") }
        lines[iconLine] = "Icon=$target"
        if (icon == AppIconOption.ORIGINAL) {
            lines.removeAt(group.first { lines[it].startsWith("$originalIconKey=") })
        } else if (original == null) {
            lines.add(iconLine + 1, "$originalIconKey=$current")
        }
        return lines.joinToString("\n")
    }

    // One file per icon: desktops cache icons by path, so reusing a path would keep showing the old one.
    private fun iconFile(icon: AppIconOption, dataHome: Path): Path {
        val file = dataHome.resolve("nuvio").resolve("${icon.desktopIconPath}.png")
        if (!Files.exists(file)) {
            // Every option ships an .ico, but not every option ships a .png.
            val artwork = icon.windowIcons(DesktopHostOs.WINDOWS).maxBy { it.width }
            Files.createDirectories(file.parent)
            ImageIO.write(artwork, "png", file.toFile())
        }
        return file
    }

    private fun mainGroup(lines: List<String>): IntRange {
        val start = lines.indexOfFirst { it.trim() == "[Desktop Entry]" }
        if (start < 0) return IntRange.EMPTY
        val next = (start + 1..lines.lastIndex).firstOrNull { lines[it].startsWith("[") } ?: lines.size
        return start + 1 until next
    }

    private fun value(text: String, key: String): String? {
        val lines = text.split("\n")
        return mainGroup(lines).firstOrNull { lines[it].startsWith("$key=") }?.let { lines[it].substringAfter("=").trim() }
    }

    // Renaming over the entry changes the directory too, which is what desktops watch for.
    private fun replace(entry: Path, text: String) {
        Files.createDirectories(entry.parent)
        val target = if (Files.exists(entry)) entry.toRealPath() else entry
        val temporary = target.resolveSibling(".${target.fileName}.nuvio-tmp")
        try {
            if (Files.exists(target)) {
                Files.copy(target, temporary, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
            }
            temporary.writeText(text)
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
