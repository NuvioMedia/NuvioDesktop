package com.nuvio.app.features.player

import com.nuvio.app.features.player.desktop.DesktopHostOs
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.util.UUID
import kotlinx.coroutines.delay

internal class VlcPlaybackMonitor(private val request: ExternalPlayerPlaybackRequest) : PlaybackMonitor {
    private var endpoint: InetSocketAddress? = null
    private val password = UUID.randomUUID().toString()
    @Volatile
    private var closed = false

    override fun configure(builder: ProcessBuilder) {
        val config = if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
            val host = InetAddress.getByName("127.0.0.1")
            val port = ServerSocket(0, 1, host).use { it.localPort }
            endpoint = InetSocketAddress(host, port)
            "cli={host='telnet://127.0.0.1:$port',password='$password'}"
        } else {
            "cli={host='*console'}"
        }
        builder.command(builder.command().toMutableList().apply {
            addAll(1, listOf("--extraintf=luacli", "--lua-config=$config"))
        })
        if (endpoint == null) builder.redirectOutput(ProcessBuilder.Redirect.PIPE)
        builder.redirectError(ProcessBuilder.Redirect.PIPE)
    }

    override suspend fun observe(process: Process, onSample: (ExternalPlaybackSample) -> Unit) {
        try {
            collect(process, VlcEvents(request, onSample))
        } finally {
            if (process.isAlive) {
                for (stream in listOf(process.inputStream, process.errorStream)) {
                    Thread.startVirtualThread {
                        runCatching { stream.transferTo(OutputStream.nullOutputStream()) }
                    }
                }
            }
        }
    }

    private suspend fun collect(process: Process, events: VlcEvents) {
        val log = VlcLines(process.errorStream)
        val socket = endpoint?.let { connect(it, process, log, events) ?: return }
        socket.use {
            val replies = VlcLines(socket?.getInputStream() ?: process.inputStream)
            val output = socket?.getOutputStream() ?: process.outputStream
            val query = "status\nget_time\nget_length\n".encodeToByteArray()
            var pending = false
            while (!closed) {
                val alive = process.isAlive
                log.drain(events::log)
                replies.drain { line ->
                    if (events.accept(line)) pending = false
                }
                if (events.detached) return
                if (!alive) {
                    if (process.exitValue() == 0) events.finish()
                    return
                }
                if (!pending) {
                    try {
                        output.write(query)
                        output.flush()
                    } catch (_: IOException) {
                        if (process.isAlive) return
                    }
                    pending = true
                }
                delay(500)
            }
        }
    }

    private suspend fun connect(address: InetSocketAddress, process: Process, log: VlcLines, events: VlcEvents): Socket? {
        while (!closed && process.isAlive) {
            log.drain(events::log)
            val socket = Socket(Proxy.NO_PROXY)
            try {
                socket.connect(address, 250)
                socket.getOutputStream().write("$password\n".encodeToByteArray())
                return socket
            } catch (_: IOException) {
                socket.close()
                delay(150)
            }
        }
        return null
    }

    override fun close() {
        closed = true
    }
}

private class VlcLines(stream: InputStream) {
    private val reader = stream.bufferedReader()
    private val line = StringBuilder()

    fun drain(accept: (String) -> Unit) {
        while (reader.ready()) {
            val char = reader.read()
            if (char == -1) return
            if (char == 10) {
                accept(line.toString().trimEnd('\r'))
                line.clear()
            } else if (line.length < 65536) {
                line.append(char.toChar())
            }
        }
    }
}

internal class VlcEvents(
    request: ExternalPlayerPlaybackRequest,
    private val onSample: (ExternalPlaybackSample) -> Unit,
) {
    private val source = request.sourceUrl.trim().let { url ->
        val uri = URI(url)
        val input = if (uri.scheme.equals("file", true)) File(uri).toPath().toUri().toString() else url
        URLDecoder.decode(input.replace("+", "%2B"), Charsets.UTF_8)
    }
    private val fallbackDuration = request.durationMs ?: 0L
    private var matched = false
    private var playing: Boolean? = null
    private var position: Long? = null
    private var last: ExternalPlaybackSample? = null
    private var playlistEnded = false
    private var interrupted = false
    var detached = false
        private set

    fun log(line: String) {
        if (line.endsWith("] main playlist: end of playlist, exiting")) playlistEnded = true
        if (line.endsWith("] lua interface: Requested shutdown.") || "] main input error:" in line) interrupted = true
    }

    fun accept(raw: String): Boolean {
        if (detached) return false
        val line = raw.trimStart('>', ' ')
        when {
            line.startsWith("( new input: ") -> {
                matched = line == "( new input: $source )"
                if (!matched) detached = true
                playing = null
            }
            line.startsWith("( state ") -> {
                if (line == "( state stopped )" && last != null) detached = true
                playing = when {
                    !matched -> null
                    line == "( state playing )" -> true
                    line == "( state paused )" -> false
                    else -> null
                }
                matched = false
                position = null
                return true
            }
            else -> {
                val active = playing ?: return false
                val ms = line.toIntOrNull()?.times(1000L) ?: return false
                val current = position
                if (current == null) {
                    position = ms
                } else {
                    playing = null
                    val duration = ms.takeIf { it > 0 } ?: fallbackDuration
                    if (duration > 0 && current >= 0 && (current > 0 || last != null)) {
                        val sample = ExternalPlaybackSample(current.coerceAtMost(duration), duration, active)
                        last = sample
                        onSample(sample)
                    }
                }
            }
        }
        return false
    }

    fun finish() {
        val sample = last ?: return
        if (!detached && playlistEnded && !interrupted && sample.playing && sample.durationMs - sample.positionMs <= 1_000) {
            onSample(sample.copy(positionMs = sample.durationMs, ended = true))
        }
    }
}
