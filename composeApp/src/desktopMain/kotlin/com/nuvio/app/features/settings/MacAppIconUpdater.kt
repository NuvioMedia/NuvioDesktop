package com.nuvio.app.features.settings

import com.nuvio.app.features.player.desktop.DesktopHostOs

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object MacAppIconUpdater {
    fun updateAsync(icon: AppIconOption, onComplete: () -> Unit) {
        Thread({
            try {
                update(icon)
            } finally {
                onComplete()
            }
        }, "Nuvio macOS app icon updater").apply { isDaemon = false }.start()
    }

    suspend fun restoreAfterUpdate(icon: AppIconOption) {
        if (DesktopHostOs.current != DesktopHostOs.MACOS || icon == AppIconOption.ORIGINAL) return
        withContext(Dispatchers.IO) {
            val appBundle = applicationBundle() ?: return@withContext
            if (!Files.exists(appBundle.resolve("Icon\r"))) update(icon)
        }
    }

    private fun update(icon: AppIconOption) {
        if (DesktopHostOs.current != DesktopHostOs.MACOS) return
        runCatching {
            val appBundle = applicationBundle() ?: return@runCatching
            if (icon == AppIconOption.ORIGINAL) {
                setBundleIcon(appBundle, null)
                return@runCatching
            }
            val artwork = icon.windowIcons(DesktopHostOs.WINDOWS).maxByOrNull { it.width } ?: return@runCatching
            val image = Files.createTempFile("nuvio-icon-", ".png")
            try {
                ImageIO.write(artwork, "png", image.toFile())
                setBundleIcon(appBundle, image)
            } finally {
                Files.deleteIfExists(image)
            }
        }
    }

    private fun setBundleIcon(appBundle: Path, image: Path?) {
        val dollar = '$'
        val script = """
            ObjC.import('AppKit')
            function run(argv) {
                const image = argv[1] ? ${dollar}.NSImage.alloc.initWithContentsOfFile(argv[1]) : ${dollar}()
                return ${dollar}.NSWorkspace.sharedWorkspace.setIconForFileOptions(image, argv[0], 0)
            }
        """.trimIndent()
        val process = ProcessBuilder(
            listOfNotNull("/usr/bin/osascript", "-l", "JavaScript", "-e", script, appBundle.toString(), image?.toString()),
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    fun restartAsync() {
        Thread({
            runCatching {
                Thread.sleep(900)
                val appBundle = applicationBundle() ?: return@runCatching
                ProcessBuilder("open", appBundle.toString()).start()
                kotlin.system.exitProcess(0)
            }
        }, "Nuvio macOS app restart").apply {
            isDaemon = false
            start()
        }
    }

    private fun applicationBundle(): Path? {
        var path = System.getProperty("compose.application.home")?.let(Path::of) ?: return null
        while (true) {
            if (path.fileName?.toString()?.endsWith(".app") == true) return path
            path = path.parent ?: return null
        }
    }
}