package com.nuvio.app.features.player

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import java.io.File

internal fun linuxVideoPlayers(): List<VideoHandler> = runCatching {
    val gio = Native.load("gio-2.0", Gio::class.java)
    val unref = NativeLibrary.getInstance("gio-2.0").getFunction("g_object_unref")
    val apps = gio.g_app_info_get_all() ?: return emptyList()
    try {
        generateSequence(apps) { it.getPointer(Native.POINTER_SIZE.toLong()) }
            .map { it.getPointer(0) }
            .filter { gio.g_app_info_should_show(it) }
            .mapNotNull { app ->
                linuxVideoHandler(
                    name = gio.g_app_info_get_name(app) ?: return@mapNotNull null,
                    executable = gio.g_app_info_get_executable(app) ?: return@mapNotNull null,
                    categories = gio.g_desktop_app_info_get_categories(app),
                    mimeTypes = gio.g_app_info_get_supported_types(app),
                    desktopFile = gio.g_desktop_app_info_get_filename(app),
                )
            }
            .toList()
    } finally {
        gio.g_list_free_full(apps, unref)
    }
}.getOrDefault(emptyList())

internal fun linuxVideoHandler(
    name: String,
    executable: String,
    categories: String?,
    mimeTypes: Array<String>?,
    desktopFile: String?,
    path: String = System.getenv("PATH").orEmpty(),
): VideoHandler? {
    if ("Player" !in categories.orEmpty().split(';') || mimeTypes.orEmpty().none { it.startsWith("video/") }) return null

    fun program(command: String): File? {
        val file = File(command)
        if (file.isAbsolute) return file.takeIf { it.isFile && it.canExecute() }
        if ('/' in command) return null
        return path.splitToSequence(File.pathSeparatorChar).map(::File).filter(File::isAbsolute)
            .map { File(it, command) }.firstOrNull { it.isFile && it.canExecute() }
    }

    val binary = program(executable) ?: return null
    if (binary.name !in setOf("flatpak", "snap", "env")) return VideoHandler(binary, name)
    val entry = desktopFile?.let(::File)?.takeIf { it.isAbsolute && it.isFile } ?: return null
    val label = if (binary.name == "flatpak") "$name (Flatpak)" else name
    return VideoHandler(program("gio") ?: return null, label, listOf("launch", entry.path))
}

private interface Gio : Library {
    fun g_app_info_get_all(): Pointer?
    fun g_app_info_should_show(app: Pointer): Boolean
    fun g_app_info_get_name(app: Pointer): String?
    fun g_app_info_get_executable(app: Pointer): String?
    fun g_app_info_get_supported_types(app: Pointer): Array<String>?
    fun g_desktop_app_info_get_categories(app: Pointer): String?
    fun g_desktop_app_info_get_filename(app: Pointer): String?
    fun g_list_free_full(list: Pointer, free: Pointer)
}
