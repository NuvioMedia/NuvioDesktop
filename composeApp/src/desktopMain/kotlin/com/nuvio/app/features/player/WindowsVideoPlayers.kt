package com.nuvio.app.features.player

import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import java.io.File

private val videoExtensions = listOf(".mp4", ".mkv", ".avi", ".mov", ".webm", ".m4v", ".m3u8")
private val openCommand = Regex(
    """(?i)(?:"([^"]+\.exe)"|([^\s"]+\.exe))\s+((?:[-/][\w.=:/-]+\s+)*)(?:"%[1l*]"|%[1l*])""",
)
private val shellCommands = setOf("cmd", "explorer", "rundll32", "powershell", "pwsh", "mshta", "cscript", "wscript")
private val unrelatedApp = Regex(
    """(?i)browser|editor|chrome|msedge|firefox|brave|opera|vivaldi|iexplore|notepad|photos|premiere|resolve|avidemux|handbrake|ffmpeg""",
)

internal fun windowsVideoHandler(command: String, name: String?): VideoHandler? {
    val (quoted, bare, options) = openCommand.matchEntire(command.trim())?.destructured ?: return null
    val path = quoted.ifEmpty { bare }
    if (path.startsWith("\\\\") || path.startsWith("//")) return null
    val executable = File(path)
    if (!executable.isAbsolute || !executable.isFile || !executable.canExecute()) return null
    if (executable.nameWithoutExtension.lowercase() in shellCommands) return null
    val label = name?.takeUnless { it.isBlank() || it.startsWith('@') } ?: executable.nameWithoutExtension
    if (unrelatedApp.containsMatchIn(label) || unrelatedApp.containsMatchIn(executable.name)) return null
    return VideoHandler(executable, label, options.split(Regex("\\s+")).filter(String::isNotEmpty))
}

internal fun windowsVideoPlayers(): List<VideoHandler> = runCatching {
    if (!Platform.isWindows()) return emptyList()
    val classes = Registry(Int.MIN_VALUE)
    val user = Registry(Int.MIN_VALUE + 1)
    val machine = Registry(Int.MIN_VALUE + 2)
    val handlers = linkedMapOf<String, String?>()
    for (root in listOf(user, machine)) {
        val apps = "Software\\RegisteredApplications"
        val clients = "Software\\Clients\\Media"
        val paths = root.names(apps).associateWith { root.read(apps, it) } +
            root.names(clients, subkeys = true).associateWith { "$clients\\$it\\Capabilities" }
        for ((app, path) in paths) {
            if (path == null) continue
            for (ext in videoExtensions) {
                root.read("$path\\FileAssociations", ext)?.let { handlers.putIfAbsent(it, app) }
            }
        }
    }
    for (ext in videoExtensions) {
        val choice = "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\FileExts\\$ext\\UserChoice"
        user.read(choice, "ProgId")?.let { handlers.putIfAbsent(it, null) }
        classes.read(ext)?.let { handlers.putIfAbsent(it, null) }
        classes.names("$ext\\OpenWithProgids").forEach { handlers.putIfAbsent(it, null) }
    }
    for (exe in classes.names("Applications", subkeys = true)) {
        val app = "Applications\\$exe"
        if (classes.names("$app\\SupportedTypes").any { it.lowercase() in videoExtensions }) {
            handlers.putIfAbsent(app, classes.read(app, "FriendlyAppName"))
        }
    }
    handlers.mapNotNull { (id, name) ->
        val command = classes.read("$id\\shell\\open\\command") ?: return@mapNotNull null
        windowsVideoHandler(command, name)
    }.distinctBy { it.executable.absolutePath.lowercase() }
}.getOrDefault(emptyList())

private const val KEY_READ = 0x20019
private const val RRF_RT_REG_SZ = 2

private class Registry(root: Int) {
    private val hive = Pointer.createConstant(root.toLong())
    private val api = NativeLibrary.getInstance("Advapi32")

    fun read(path: String, name: String = ""): String? {
        val value = CharArray(2048)
        val rc = api.getFunction("RegGetValueW").invokeInt(
            arrayOf(hive, WString(path), WString(name), RRF_RT_REG_SZ, null, value, intArrayOf(value.size * 2)),
        )
        return if (rc == 0) Native.toString(value).ifEmpty { null } else null
    }

    fun names(path: String, subkeys: Boolean = false): List<String> {
        val key = PointerByReference()
        val open = api.getFunction("RegOpenKeyExW")
        if (open.invokeInt(arrayOf(hive, WString(path), 0, KEY_READ, key)) != 0) return emptyList()
        try {
            val enumerate = api.getFunction(if (subkeys) "RegEnumKeyExW" else "RegEnumValueW")
            val name = CharArray(512)
            return buildList {
                while (true) {
                    val size = intArrayOf(name.size)
                    if (enumerate.invokeInt(arrayOf(key.value, this.size, name, size, null, null, null, null)) != 0) break
                    add(name.concatToString(0, size[0]))
                }
            }
        } finally {
            api.getFunction("RegCloseKey").invokeInt(arrayOf(key.value))
        }
    }
}
