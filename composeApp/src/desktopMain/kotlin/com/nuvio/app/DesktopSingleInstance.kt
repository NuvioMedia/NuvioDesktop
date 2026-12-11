package com.nuvio.app

import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread

/**
 * Keeps one Nuvio per user. Linux and Windows open a `nuvio://` link by starting the app again,
 * so a later launch hands its arguments to the running instance over a local socket and exits.
 */
internal object DesktopSingleInstance {
    private val socketPath: Path = Path.of(
        System.getenv("XDG_RUNTIME_DIR")?.takeIf(String::isNotBlank) ?: System.getProperty("java.io.tmpdir"),
        "nuvio-${System.getProperty("user.name")}.sock",
    )

    /** Returns true when a running instance received [args]. */
    fun forwardToRunningInstance(args: Array<String>): Boolean = runCatching {
        SocketChannel.open(UnixDomainSocketAddress.of(socketPath)).use { channel ->
            Channels.newOutputStream(channel).write(args.joinToString("\n").toByteArray())
        }
    }.isSuccess

    /** Calls [onLaunch] on a background thread with the arguments of each later launch. */
    fun listen(onLaunch: (List<String>) -> Unit) {
        val server = runCatching {
            // Nobody answered forwardToRunningInstance, so an existing file is left over from a crash.
            Files.deleteIfExists(socketPath)
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(socketPath))
        }.getOrNull() ?: return
        thread(isDaemon = true, name = "nuvio-single-instance") {
            while (true) {
                val args = runCatching {
                    server.accept().use { String(Channels.newInputStream(it).readAllBytes()) }
                }.getOrNull() ?: continue
                onLaunch(args.lines().filter(String::isNotBlank))
            }
        }
    }
}
