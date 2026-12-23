package com.nuvio.app.features.updater

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

internal fun updateDirectory(root: Path): Path {
    val directory = root.resolve("updates")
    for (path in listOf(root, directory)) {
        Files.createDirectories(path)
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attributes.isDirectory && !attributes.isOther)
    }
    return directory
}

internal fun clearOldUpdates(directory: Path, extensions: List<String>, pending: Path) {
    Files.newDirectoryStream(directory, "Nuvio-*").use { files ->
        for (file in files) {
            if (file == pending || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
            val name = file.fileName.toString()
            val installer = name.removeSuffix(".part")
            if (extensions.any { installer.endsWith(it, ignoreCase = true) } ||
                (name.startsWith("Nuvio-update-") && name.endsWith(".part"))
            ) {
                runCatching { Files.deleteIfExists(file) }
            }
        }
    }
}
