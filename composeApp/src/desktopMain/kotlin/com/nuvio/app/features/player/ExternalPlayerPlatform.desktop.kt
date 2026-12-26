package com.nuvio.app.features.player

import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.DesktopPlaybackUserAgent
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.io.File
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext

internal actual object ExternalPlayerPlatform {
    actual fun defaultPlayerId(): String? = null

    @Volatile
    private var handlers: List<VideoHandler>? = null

    private fun players(refresh: Boolean = false): List<InstalledPlayer> {
        val registered = if (refresh) null else handlers
        val current = registered ?: registeredVideoPlayers().also { handlers = it }
        val installed = installedPlayers(DesktopHostOs.current, handlers = current)
        val custom = PlayerSettingsStorage.loadCustomPlayerPath()?.let { customPlayer(File(it)) } ?: return installed
        return installed.filterNot { it.executable == custom.executable } + custom
    }

    private fun customPlayer(file: File): InstalledPlayer? {
        val name = if (file.extension.lowercase() in setOf("app", "exe")) file.nameWithoutExtension else file.name
        return VideoHandler(file, name).toPlayer(DesktopHostOs.current, custom = true)
    }

    internal fun selectCustomPlayer(file: File): ExternalPlayerApp? {
        val player = customPlayer(file) ?: return null
        players().firstOrNull { it.executable == player.executable }?.let { return it.app }
        PlayerSettingsStorage.saveCustomPlayerPath(file.absolutePath)
        return player.app
    }

    actual suspend fun chooseCustomPlayer(title: String): ExternalPlayerApp? {
        if (DesktopHostOs.current == DesktopHostOs.LINUX) {
            val parentWindow = withContext(Dispatchers.Swing) { portalParentWindow() }
            val result = withContext(Dispatchers.IO) {
                runCatching { LinuxFileChooser.openFile(title, parentWindow) }
            }
            if (result.isSuccess) {
                val file = result.getOrNull()?.toFile() ?: return null
                return requireNotNull(selectCustomPlayer(file))
            }
        }
        return withContext(Dispatchers.Swing) { chooseCustomPlayerWithAwt(title) }
    }

    private fun chooseCustomPlayerWithAwt(title: String): ExternalPlayerApp? {
        val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow as? Frame
        val dialog = FileDialog(owner, title, FileDialog.LOAD)
        val mac = DesktopHostOs.current == DesktopHostOs.MACOS
        val packages = "apple.awt.use-file-dialog-packages"
        val previous = if (mac) System.setProperty(packages, "true") else null
        try {
            if (mac) dialog.directory = "/Applications"
            if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
                dialog.setFilenameFilter { _, name -> name.endsWith(".exe", ignoreCase = true) }
            }
            dialog.isVisible = true
            // AWT's own Linux dialog leaves `files` empty when the path was typed.
            val file = dialog.file?.let { File(dialog.directory, it) } ?: return null
            return requireNotNull(selectCustomPlayer(file))
        } finally {
            dialog.dispose()
            if (mac) {
                if (previous == null) System.clearProperty(packages) else System.setProperty(packages, previous)
            }
        }
    }

    actual fun availablePlayers(refresh: Boolean): List<ExternalPlayerApp> =
        players(refresh).map { it.app }

    actual fun open(
        request: ExternalPlayerPlaybackRequest,
        playerId: String?,
    ): ExternalPlayerOpenResult = when (val intent = buildIntent(request, playerId)) {
        ExternalPlayerIntentResult.NotConfigured -> ExternalPlayerOpenResult.NotConfigured
        ExternalPlayerIntentResult.Failed -> ExternalPlayerOpenResult.Failed
        is ExternalPlayerIntentResult.Success -> {
            val process = launchExternalPlayer(intent.intent) { result ->
                result?.let { recordExternalPlaybackProgress(it, null) }
            }
            if (process != null) ExternalPlayerOpenResult.Opened else ExternalPlayerOpenResult.Failed
        }
    }

    actual fun buildIntent(
        request: ExternalPlayerPlaybackRequest,
        playerId: String?,
    ): ExternalPlayerIntentResult {
        val player = players().firstOrNull { playerId == null || it.app.id == playerId }
            ?: return ExternalPlayerIntentResult.NotConfigured
        val command = player.command(request) ?: return ExternalPlayerIntentResult.Failed
        return ExternalPlayerIntentResult.Success(DesktopPlayerIntent(command, player.protocol, request))
    }
}

internal class InstalledPlayer(
    app: ExternalPlayerApp,
    val executable: File,
    private val os: DesktopHostOs,
    private val arguments: List<String> = emptyList(),
    val protocol: String? = app.id,
) {
    val app = app.copy(
        supportedHeaders = when (protocol) {
            "mpv", "iina" -> setOf("user-agent", "referer", "referrer", "origin")
            "vlc" -> setOf("user-agent", "referer", "referrer")
            else -> emptySet()
        },
    )

    fun command(request: ExternalPlayerPlaybackRequest): List<String>? {
        val source = request.sourceUrl.trim()
        val uri = runCatching { URI(source) }.getOrNull() ?: return null
        val media = when (uri.scheme?.lowercase()) {
            "http", "https" -> source.takeIf { uri.host != null }
            "file" -> localPath(source)
            else -> null
        } ?: return null
        if (!app.acceptsHeaders(request.sourceHeaders)) return null
        if (!app.supportsPlaybackOptions) {
            return if (os == DesktopHostOs.MACOS && executable.isDirectory) {
                listOf("/usr/bin/open", "-W", "-a", executable.absolutePath, media)
            } else {
                listOf(executable.absolutePath) + arguments + media
            }
        }
        val headers = sanitizePlaybackHeaders(request.sourceHeaders).mapKeys { it.key.lowercase() }
        val userAgent = DesktopPlaybackUserAgent.userAgent(headers)
        val referrer = headers["referer"] ?: headers["referrer"]
        val isIina = protocol == "iina"
        val isMpv = protocol == "mpv" || isIina
        val start = request.resumePositionMs.takeIf { it > 0 }?.div(1000.0)
        val title = request.buildPlayerTitle(includeEpisodeTitle = true).filterNot(Char::isISOControl)
        val subtitles = request.subtitles.orEmpty().mapNotNull { localPath(it.url) }.distinct()
        return buildList {
            add(executable.absolutePath)
            if (isMpv) {
                val prefix = if (isIina) "--mpv-" else "--"
                if (isIina) {
                    add("--no-stdin")
                    add("--keep-running")
                    if (start != null) add("--mpv-resume-playback=no")
                } else {
                    add("--no-terminal")
                }
                if (title.isNotBlank()) add("${prefix}force-media-title=$title")
                if (start != null) add("${prefix}start=$start")
                if (userAgent != null) add("${prefix}user-agent=$userAgent")
                if (referrer != null) add("${prefix}referrer=$referrer")
                if (isIina) {
                    headers["origin"]?.let { add("--mpv-http-header-fields=Origin: $it") }
                    if (subtitles.isNotEmpty()) {
                        val paths = subtitles.joinToString(":") { it.replace(":", "\\:") }
                        add("--mpv-sub-files=$paths")
                    }
                } else {
                    headers["origin"]?.let { add("--http-header-fields-append=Origin: $it") }
                    subtitles.forEach { add("--sub-file=$it") }
                }
            } else {
                if (os != DesktopHostOs.MACOS) add("--no-one-instance")
                add("--play-and-exit")
                if (title.isNotBlank()) add("--meta-title=$title")
                if (start != null) add("--start-time=$start")
                if (referrer != null) add("--http-referrer=$referrer")
                subtitles.firstOrNull()?.let { add("--sub-file=$it") }
            }
            if (!isIina) add("--")
            add(media)
            if (!isMpv && userAgent != null) add(":http-user-agent=$userAgent")
        }
    }

    private fun localPath(url: String): String? =
        runCatching { File(URI(url)) }.getOrNull()?.takeIf(File::isFile)?.absolutePath
}
