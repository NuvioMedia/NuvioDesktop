package com.nuvio.app.features.player

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.WString
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.URI
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlin.math.roundToLong
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal class MpvPlaybackMonitor(
    private val request: ExternalPlayerPlaybackRequest,
    private val iina: Boolean,
) : PlaybackMonitor {
    private var socket: Path? = null
    private lateinit var endpoint: String
    @Volatile
    private var closed = false

    override fun configure(builder: ProcessBuilder) {
        endpoint = if (Platform.isWindows()) {
            "\\\\.\\pipe\\mpv-${UUID.randomUUID()}"
        } else {
            val ownerOnly = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
            Files.createTempDirectory(Path.of("/tmp"), "mpv-", ownerOnly).resolve("ipc").also { socket = it }.toString()
        }
        val prefix = if (iina) "--mpv-" else "--"
        builder.command(builder.command().toMutableList().apply { add(1, "${prefix}input-ipc-server=$endpoint") })
    }

    override suspend fun observe(process: Process, onSample: (ExternalPlaybackSample) -> Unit) {
        val events = MpvEvents(request, onSample)
        val deadline = System.nanoTime() + 15_000_000_000L
        try {
            while (!closed && System.nanoTime() < deadline && (iina || process.isAlive)) {
                if (socket == null) {
                    if (observePipe(process, events)) return
                } else if (Files.exists(socket)) {
                    SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
                        channel.configureBlocking(false)
                        val connected = try {
                            channel.connect(UnixDomainSocketAddress.of(endpoint))
                        } catch (_: IOException) {
                            false
                        }
                        if (connected) {
                            if (channel.write(ByteBuffer.wrap(observations)) != observations.size) return
                            collect(process, events) { channel.read(ByteBuffer.wrap(it)) }
                            return
                        }
                    }
                }
                delay(50)
            }
        } finally {
            close()
        }
    }

    private suspend fun observePipe(process: Process, events: MpvEvents): Boolean {
        val api = Native.load("kernel32", PipeApi::class.java)
        val pipe = api.CreateFileW(WString(endpoint), 0xc0000000.toInt(), 0, null, 3, 0, null)
        if (Pointer.nativeValue(pipe) == -1L) return false
        try {
            val count = IntArray(1)
            if (!api.SetNamedPipeHandleState(pipe, intArrayOf(1), null, null)) return true
            if (!api.WriteFile(pipe, observations, observations.size, count, null) || count[0] != observations.size) return true
            collect(process, events) { bytes ->
                when {
                    api.ReadFile(pipe, bytes, bytes.size, count, null) -> count[0]
                    Native.getLastError() == 232 -> 0
                    else -> -1
                }
            }
        } finally {
            api.CloseHandle(pipe)
        }
        return true
    }

    private suspend fun collect(process: Process, events: MpvEvents, read: (ByteArray) -> Int) {
        val bytes = ByteArray(8192)
        val line = ByteArray(65536)
        var used = 0
        while (!closed) {
            currentCoroutineContext().ensureActive()
            val n = try {
                read(bytes)
            } catch (_: IOException) {
                -1
            }
            if (n < 0 || (n == 0 && !iina && !process.isAlive)) {
                events.finish()
                return
            }
            if (n == 0) {
                events.flush()
                delay(50)
            }
            for (i in 0 until n) {
                if (bytes[i] == 10.toByte()) {
                    if (events.accept(line.decodeToString(0, used))) return
                    used = 0
                } else if (used < line.size) {
                    line[used++] = bytes[i]
                } else return
            }
        }
    }

    override fun close() {
        closed = true
        socket?.let {
            it.toFile().delete()
            it.parent.toFile().delete()
        }
    }

    private companion object {
        val observations = listOf("path", "duration", "pause", "time-pos", "eof-reached")
            .mapIndexed { index, name -> """{"command":["observe_property",$index,"$name"]}""" }
            .joinToString("\n", postfix = "\n").encodeToByteArray()
    }
}

private interface PipeApi : Library {
    fun CreateFileW(name: WString, access: Int, share: Int, security: Pointer?, disposition: Int, flags: Int, template: Pointer?): Pointer
    fun SetNamedPipeHandleState(pipe: Pointer, mode: IntArray, max: Pointer?, timeout: Pointer?): Boolean
    fun WriteFile(pipe: Pointer, buffer: ByteArray, length: Int, count: IntArray, overlapped: Pointer?): Boolean
    fun ReadFile(pipe: Pointer, buffer: ByteArray, length: Int, count: IntArray, overlapped: Pointer?): Boolean
    fun CloseHandle(pipe: Pointer): Boolean
}

internal class MpvEvents(
    request: ExternalPlayerPlaybackRequest,
    private val onSample: (ExternalPlaybackSample) -> Unit,
) {
    private val source = request.sourceUrl.trim()
    private var matched = false
    private var duration = request.durationMs ?: 0L
    private var position: Long? = null
    private var paused = false
    private var lastUpdate = 0L
    private var previous: ExternalPlaybackSample? = null

    fun accept(line: String): Boolean {
        val event = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return false
        fun value(key: String) = (event[key] as? JsonPrimitive)?.contentOrNull
        when (value("event")) {
            "shutdown" -> return finish()
            "start-file" -> if (matched) return finish()
            "end-file" -> if (matched) return finish(value("reason") == "eof")
            "property-change" -> {
                val data = value("data") ?: return false
                when (value("name")) {
                    "path" -> {
                        if (!matchesSource(data)) return finish()
                        matched = true
                    }
                    "duration" -> duration = milliseconds(data)?.takeIf { it > 0 } ?: return false
                    "time-pos" -> position = milliseconds(data) ?: return false
                    "pause" -> paused = data.toBooleanStrictOrNull() ?: return false
                    "eof-reached" -> if (matched && data == "true") return finish(true) else return false
                    else -> return false
                }
            }
        }
        return false
    }

    private fun matchesSource(path: String): Boolean {
        if (path == source) return true
        return runCatching {
            val uri = URI(source)
            if (uri.scheme.equals("file", ignoreCase = true)) {
                val file = if (path.startsWith("file:", ignoreCase = true)) File(URI(path)) else File(path)
                file == File(uri)
            } else {
                path == uri.toASCIIString()
            }
        }.getOrDefault(false)
    }

    fun finish(ended: Boolean = false): Boolean {
        flush(finishing = true, ended = ended)
        return true
    }

    fun flush(finishing: Boolean = false, ended: Boolean = false) {
        val current = position ?: return
        if (!matched || duration <= 0) return
        val now = System.nanoTime()
        if (!finishing && !paused && previous?.playing == true && now - lastUpdate < 500_000_000L) return
        val playing = if (ended) previous?.playing ?: !paused else !paused
        val sample = ExternalPlaybackSample(if (ended) duration else current.coerceAtMost(duration), duration, playing, ended)
        if (sample == previous) return
        onSample(sample)
        previous = sample
        lastUpdate = now
    }

    private fun milliseconds(data: String): Long? =
        data.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.times(1000)?.roundToLong()
}
