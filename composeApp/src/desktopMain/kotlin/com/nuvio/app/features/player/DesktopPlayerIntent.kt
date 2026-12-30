package com.nuvio.app.features.player

import co.touchlab.kermit.Logger
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

internal class DesktopPlayerIntent(
    val command: List<String>,
    val protocol: String?,
    val request: ExternalPlayerPlaybackRequest,
) {
    fun monitor(): PlaybackMonitor? = when (protocol) {
        "mpv", "iina" -> MpvPlaybackMonitor(request, iina = protocol == "iina")
        "vlc" -> VlcPlaybackMonitor(request)
        else -> null
    }
}

internal fun launchExternalPlayer(
    intent: Any,
    onResult: suspend (ExternalPlaybackResult?) -> Unit,
): Process? {
    if (intent !is DesktopPlayerIntent) return null
    val scope = WatchProgressRepository.accountScopeSnapshot() + Dispatchers.Main
    val session = intent.request.playbackSession
    val monitor = session?.let { intent.monitor() }
    val builder = ProcessBuilder(intent.command)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
    val process = try {
        monitor?.configure(builder)
        builder.start()
    } catch (_: Exception) {
        monitor?.close()
        return null
    }
    if (session == null || monitor == null) {
        process.onExit().thenRun { scope.launch { onResult(null) } }
        return process
    }
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        val tracker = ExternalPlaybackTracker(
            session = session,
            scope = this,
            startPositionMs = intent.request.resumePositionMs,
            contentEndSeconds = intent.request.contentEndSeconds,
        )
        monitor.use {
            monitor.samples(process).collect { tracker.update(it) }
        }
        onResult(tracker.finish())
    }
    return process
}

private fun PlaybackMonitor.samples(process: Process) = channelFlow {
    observe(process) { trySend(it) }
}.flowOn(Dispatchers.IO).catch { failure ->
    if (failure !is Exception) throw failure
    Logger.withTag("ExternalPlayer").w { "Progress tracking stopped: ${failure.javaClass.simpleName}" }
}
