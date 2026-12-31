package com.nuvio.app.features.settings

import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object WindowsAppShortcutIconUpdater {
    suspend fun refreshCachedIcon(icon: AppIconOption) {
        if (DesktopHostOs.current != DesktopHostOs.WINDOWS) return
        val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() } ?: return
        withContext(Dispatchers.IO) {
            runCatching { replaceLegacyIcon(icon, Path.of(local, "Nuvio")) }
        }
    }

    internal fun replaceLegacyIcon(icon: AppIconOption, appData: Path) {
        val file = appData.resolve("${icon.desktopIconPath}.ico")
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return
        val previous = javaClass.getResourceAsStream("/${icon.desktopIconPath}.png")?.use { it.readBytes() } ?: return
        val headerSize = 22
        if (Files.size(file) != headerSize + previous.size.toLong()) return
        Files.newInputStream(file).use {
            it.skipNBytes(headerSize.toLong())
            if (!it.readBytes().contentEquals(previous)) return
        }
        javaClass.getResourceAsStream("/${icon.desktopIconPath}.ico")?.use {
            Files.copy(it, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun updateAsync(icon: AppIconOption, onComplete: () -> Unit) {
        Thread({
            try {
                update(icon)
            } finally {
                onComplete()
            }
        }, "Nuvio Windows app icon updater").apply { isDaemon = false }.start()
    }

    private fun update(icon: AppIconOption) {
        if (DesktopHostOs.current != DesktopHostOs.WINDOWS) return
        runCatching {
            val resource = "${icon.desktopIconPath}.ico"
            val localAppData = knownFolder("LocalApplicationData") ?: return@runCatching
            val iconFile = localAppData.resolve("Nuvio").resolve(resource)
            Files.createDirectories(iconFile.parent)
            Thread.currentThread().contextClassLoader.getResourceAsStream(resource)?.use { input ->
                Files.copy(input, iconFile, StandardCopyOption.REPLACE_EXISTING)
            } ?: return@runCatching

            val shortcuts = shortcutPaths().filter(Files::isRegularFile).toList()
            val elevatedRoots = listOfNotNull(
                knownFolder("CommonDesktopDirectory"),
                knownFolder("CommonPrograms"),
            ).map { it.toAbsolutePath().normalize() }
            val elevated = shortcuts.filter { shortcut ->
                elevatedRoots.any { root -> shortcut.toAbsolutePath().normalize().startsWith(root) }
            }
            shortcuts.filterNot(elevated::contains).forEach { setShortcutIcon(it, iconFile) }
            if (elevated.isNotEmpty()) setShortcutIconsElevated(elevated, iconFile)
        }
    }

    private fun shortcutPaths(): Sequence<Path> = sequence {
        val desktop = knownFolder("Desktop")
        val programs = knownFolder("Programs")
        val applicationData = knownFolder("ApplicationData")
        val commonDesktop = knownFolder("CommonDesktopDirectory")
        val commonPrograms = knownFolder("CommonPrograms")

        desktop?.let { yield(it.resolve("Nuvio.lnk")) }
        programs?.let {
            yield(it.resolve("Nuvio.lnk"))
            yield(it.resolve("Nuvio/Nuvio.lnk"))
        }
        applicationData?.let {
            yield(it.resolve("Microsoft/Internet Explorer/Quick Launch/User Pinned/TaskBar/Nuvio.lnk"))
        }
        commonDesktop?.let { yield(it.resolve("Nuvio.lnk")) }
        commonPrograms?.let {
            yield(it.resolve("Nuvio/Nuvio.lnk"))
            yield(it.resolve("Nuvio.lnk"))
        }
    }

    private fun knownFolder(name: String): Path? =
        runCatching { evaluatePowerShell("[Environment]::GetFolderPath([Environment+SpecialFolder]::$name)") }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let(Path::of)

    // PowerShell writes redirected output in the OEM code page, which mangles folders of accounts
    // named, for example, Müller. Base64 keeps the output ASCII whatever the code page is.
    internal fun evaluatePowerShell(expression: String): String {
        val command = "[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($expression))"
        val process = ProcessBuilder(
            "powershell.exe", "-WindowStyle", "Hidden", "-NoProfile", "-NonInteractive",
            "-ExecutionPolicy", "Bypass", "-Command", command,
        ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val value = process.inputStream.bufferedReader().use { it.readText().trim() }
        if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
        return Base64.getDecoder().decode(value).decodeToString()
    }

    // PowerShell also ends a quoted string at a typographic quote, which a folder name may contain.
    internal fun powerShellQuoted(text: String): String =
        "'" + text.replace(Regex("['\u2018-\u201B]")) { it.value.repeat(2) } + "'"

    private fun setShortcutIconsElevated(shortcuts: List<Path>, iconFile: Path) {
        runCatching {
            val dollar = '$'
            val iconPath = powerShellQuoted(iconFile.toString())
            val paths = shortcuts.joinToString(",") { powerShellQuoted(it.toString()) }
            val script = listOf(
                "${dollar}icon = ${iconPath}",
                "${dollar}shell = New-Object -ComObject WScript.Shell",
                "${dollar}shortcuts = @(${paths})",
                "${dollar}shortcuts | ForEach-Object {",
                "    ${dollar}shortcut = ${dollar}shell.CreateShortcut(${dollar}_)",
                "    ${dollar}shortcut.IconLocation = ${dollar}icon + ',0'",
                "    ${dollar}shortcut.Save()",
                "}",
            ).joinToString("\n")
            val scriptFile = Files.createTempFile("nuvio-icon-update-", ".ps1")
            // Windows PowerShell reads a script without a byte order mark as ANSI.
            Files.writeString(scriptFile, "\uFEFF$script")
            // Start-Process joins its arguments without quoting the ones that contain spaces.
            val scriptArg = "([char]34 + ${powerShellQuoted(scriptFile.toString())} + [char]34)"
            val launcher = "Start-Process powershell.exe -Verb RunAs -WindowStyle Hidden -Wait -ArgumentList " +
                "@('-WindowStyle','Hidden','-NoProfile','-NonInteractive','-ExecutionPolicy','Bypass','-File',${scriptArg})"
            runPowerShell(ProcessBuilder("powershell.exe", "-WindowStyle", "Hidden", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", launcher).start(), 60)
            Files.deleteIfExists(scriptFile)
        }
    }

    private fun setShortcutIcon(shortcut: Path, iconFile: Path) {
        val shortcutArg = powerShellQuoted(shortcut.toString())
        val iconArg = powerShellQuoted("$iconFile,0")
        val dollar = '$'
        val script = listOf(
            "${dollar}shell = New-Object -ComObject WScript.Shell",
            "${dollar}shortcut = ${dollar}shell.CreateShortcut(${shortcutArg})",
            "${dollar}shortcut.IconLocation = ${iconArg}",
            "${dollar}shortcut.Save()",
        ).joinToString("\n")
        runCatching { runPowerShell(ProcessBuilder("powershell.exe", "-WindowStyle", "Hidden", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script).start()) }
    }

    private fun runPowerShell(process: Process, timeoutSeconds: Long = 3) {
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) process.destroyForcibly()
    }
}