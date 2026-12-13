package com.nuvio.app.features.player

import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.DesktopPlaybackUserAgent
import java.io.File
import java.net.URI

internal actual object ExternalPlayerPlatform {
    actual fun defaultPlayerId(): String? = null

    actual fun availablePlayers(): List<ExternalPlayerApp> =
        installedPlayers().map { it.app }

    actual fun open(
        request: ExternalPlayerPlaybackRequest,
        playerId: String?,
    ): ExternalPlayerOpenResult = when (val intent = buildIntent(request, playerId)) {
        ExternalPlayerIntentResult.NotConfigured -> ExternalPlayerOpenResult.NotConfigured
        ExternalPlayerIntentResult.Failed -> ExternalPlayerOpenResult.Failed
        is ExternalPlayerIntentResult.Success ->
            if (launch(intent.intent) != null) ExternalPlayerOpenResult.Opened else ExternalPlayerOpenResult.Failed
    }

    actual fun buildIntent(
        request: ExternalPlayerPlaybackRequest,
        playerId: String?,
    ): ExternalPlayerIntentResult {
        val player = installedPlayers().firstOrNull { playerId == null || it.app.id == playerId }
            ?: return ExternalPlayerIntentResult.NotConfigured
        val command = player.command(request) ?: return ExternalPlayerIntentResult.Failed
        return ExternalPlayerIntentResult.Success(ProcessBuilder(command))
    }

    internal fun launch(intent: Any): Process? {
        val builder = intent as? ProcessBuilder ?: return null
        return runCatching {
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        }.getOrNull()
    }
}

internal fun installedPlayers(
    os: DesktopHostOs = DesktopHostOs.current,
    environment: Map<String, String> = System.getenv(),
    home: File = File(System.getProperty("user.home")),
): List<InstalledPlayer> {
    val searchPath = environment["PATH"].orEmpty().split(File.pathSeparatorChar)
        .map(::File).filter(File::isAbsolute)
    val players = buildList {
        add(ExternalPlayerApp("mpv", "mpv"))
        add(ExternalPlayerApp("vlc", "VLC"))
        if (os == DesktopHostOs.MACOS) add(ExternalPlayerApp("iina", "IINA"))
    }
    return players.mapNotNull { app ->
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
                    add(File("/usr/bin", app.id))
                    add(File("/usr/local/bin", binary))
                    add(File("/snap/bin", app.id))
                }
                DesktopHostOs.UNKNOWN -> Unit
            }
            val name = if (os == DesktopHostOs.WINDOWS) "$binary.exe" else binary
            searchPath.forEach { add(File(it, name)) }
        }
        candidates.firstOrNull { it.isAbsolute && it.isFile && it.canExecute() }
            ?.let { InstalledPlayer(app, it, os) }
    }
}

internal class InstalledPlayer(val app: ExternalPlayerApp, val executable: File, private val os: DesktopHostOs) {
    fun command(request: ExternalPlayerPlaybackRequest): List<String>? {
        val source = request.sourceUrl.trim()
        val uri = runCatching { URI(source) }.getOrNull() ?: return null
        val media = when (uri.scheme?.lowercase()) {
            "http", "https" -> source.takeIf { uri.host != null }
            "file" -> localPath(source)
            else -> null
        } ?: return null
        val headers = sanitizePlaybackHeaders(request.sourceHeaders).mapKeys { it.key.lowercase() }
        if (headers.values.any { value -> value.any(Char::isISOControl) }) return null
        if (headers["origin"]?.contains(',') == true) return null
        val userAgent = DesktopPlaybackUserAgent.userAgent(headers)
        val referrer = headers["referer"] ?: headers["referrer"]
        val isIina = app.id == "iina"
        val isMpv = app.id == "mpv" || isIina
        if (headers.keys.any { it !in setOf("user-agent", "referer", "referrer") && !(isMpv && it == "origin") }) return null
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
