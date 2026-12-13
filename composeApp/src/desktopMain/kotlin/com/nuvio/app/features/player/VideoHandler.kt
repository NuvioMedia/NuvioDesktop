package com.nuvio.app.features.player

import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import java.io.File
import java.util.UUID

internal data class VideoHandler(
    val executable: File,
    val name: String,
    val arguments: List<String> = emptyList(),
)

internal fun registeredVideoPlayers(): List<VideoHandler> = when (DesktopHostOs.current) {
    DesktopHostOs.MACOS -> runCatching {
        NativePlayerBridge.macosVideoApplications().map { path ->
            val bundle = File(path)
            VideoHandler(bundle, bundle.nameWithoutExtension)
        }
    }.getOrDefault(emptyList())
    DesktopHostOs.WINDOWS -> windowsVideoPlayers()
    DesktopHostOs.LINUX -> linuxVideoPlayers()
    DesktopHostOs.UNKNOWN -> emptyList()
}

internal fun installedPlayers(
    os: DesktopHostOs,
    environment: Map<String, String> = System.getenv(),
    home: File = File(System.getProperty("user.home")),
    handlers: List<VideoHandler> = emptyList(),
): List<InstalledPlayer> {
    val searchPath = environment["PATH"].orEmpty().split(File.pathSeparatorChar)
        .map(::File).filter(File::isAbsolute)
    val players = buildList {
        add(ExternalPlayerApp("mpv", "mpv"))
        add(ExternalPlayerApp("vlc", "VLC"))
        if (os == DesktopHostOs.MACOS) add(ExternalPlayerApp("iina", "IINA"))
    }
    val known = players.mapNotNull { app ->
        val binary = if (app.id == "iina") "iina-cli" else app.id
        val candidates = buildList {
            when (os) {
                DesktopHostOs.MACOS -> {
                    val executable = if (app.id == "vlc") "VLC" else binary
                    val bundle = "${app.name}.app/Contents/MacOS/$executable"
                    add(File("/Applications", bundle))
                    add(File(home, "Applications/$bundle"))
                    add(File("/opt/homebrew/bin", binary))
                    add(File("/usr/local/bin", binary))
                }
                DesktopHostOs.WINDOWS -> {
                    val path = if (app.id == "vlc") "VideoLAN/VLC/vlc.exe" else "mpv/mpv.exe"
                    listOf("ProgramFiles", "ProgramFiles(x86)", "ProgramW6432").forEach { key ->
                        environment[key]?.let { add(File(it, path)) }
                    }
                    environment["LOCALAPPDATA"]?.let { add(File(it, "Programs/$path")) }
                    add(File(home, "scoop/apps/${app.id}/current/${app.id}.exe"))
                }
                DesktopHostOs.LINUX -> {
                    add(File("/usr/bin", binary))
                    add(File("/usr/local/bin", binary))
                    add(File("/snap/bin", binary))
                }
                DesktopHostOs.UNKNOWN -> Unit
            }
            val name = if (os == DesktopHostOs.WINDOWS) "$binary.exe" else binary
            searchPath.forEach { add(File(it, name)) }
        }
        candidates.firstOrNull { it.isAbsolute && it.isFile && it.canExecute() }
            ?.let { InstalledPlayer(app, it, os) }
    }
    val discovered = handlers.mapNotNull { it.toPlayer(os) }.sortedBy { it.app.name.lowercase() }
    return (known + discovered).distinctBy { it.app.id }
}

internal fun VideoHandler.toPlayer(os: DesktopHostOs, custom: Boolean = false): InstalledPlayer? {
    if (!executable.isAbsolute) return null
    if (os == DesktopHostOs.LINUX && arguments.firstOrNull() == "launch" && !File(arguments.last()).isFile) return null
    val bundle = os == DesktopHostOs.MACOS && executable.isDirectory && executable.extension.equals("app", true)
    val file = if (bundle) {
        val bundleContents = executable.resolve("Contents")
        val wrapped = executable.resolve("WrappedBundle").takeIf(File::isDirectory)
        val contents = wrapped ?: bundleContents
        if (!contents.resolve("Info.plist").isFile) return null
        val binaries = wrapped ?: contents.resolve("MacOS")
        val files = binaries.listFiles()?.filter { it.isFile && it.canExecute() }.orEmpty()
        if (files.isEmpty()) return null
        files.firstOrNull { it.name in setOf("iina-cli", "VLC", "mpv") } ?: executable
    } else {
        if (os == DesktopHostOs.WINDOWS && !executable.extension.equals("exe", true)) return null
        executable.takeIf { it.isFile && it.canExecute() } ?: return null
    }
    val protocol = when (file.name.lowercase().removeSuffix(".exe")) {
        "mpv" -> "mpv"
        "vlc" -> "vlc"
        "iina-cli" -> if (os == DesktopHostOs.MACOS) "iina" else null
        else -> null
    }
    val key = (listOf(file.absolutePath) + arguments).joinToString("\u0000")
    val keyId = UUID.nameUUIDFromBytes(key.encodeToByteArray())
    val id = if (custom) "custom-$keyId" else protocol ?: "app-$keyId"
    val label = when (protocol) {
        "mpv" -> "mpv"
        "vlc" -> "VLC"
        "iina" -> "IINA"
        else -> name
    }
    val displayName = if (custom && protocol != null) "$label (${executable.parentFile.name})" else label
    val app = ExternalPlayerApp(id, displayName, supportsPlaybackOptions = protocol != null)
    return InstalledPlayer(app, file, os, arguments, protocol)
}
