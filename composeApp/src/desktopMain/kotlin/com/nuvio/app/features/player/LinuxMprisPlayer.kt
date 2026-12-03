package com.nuvio.app.features.player

import co.touchlab.kermit.Logger
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.util.concurrent.TimeUnit

/** Playback commands Linux desktops send through MPRIS (media keys, headset controls, shell widgets). */
internal enum class LinuxMediaCommand { Play, Pause, PlayPause, Stop }

/**
 * Publishes the player on the session bus as an MPRIS media player (org.mpris.MediaPlayer2).
 *
 * Linux desktops route hardware media keys, Bluetooth headset buttons and AirPods ear detection
 * (GNOME's gsd-media-keys, KDE's media controller, playerctl, LibrePods and similar tools) to
 * whichever MPRIS player is registered. Browsers register one, which is why those controls work
 * for web video. Without this service Nuvio is invisible to all of them on Linux.
 *
 * Only play, pause, play/pause and stop are supported; Stop pauses because there is no stopped
 * state to return to inside the player screen. The connection runs on its own daemon thread and
 * the bus name is released when [close] drops the connection.
 */
internal class LinuxMprisPlayer(
    private val onCommand: (LinuxMediaCommand) -> Unit,
    private val connect: () -> Connection = { Connection.open() },
) : AutoCloseable {
    private val log = Logger.withTag("LinuxMpris")

    @Volatile private var playing = false
    @Volatile private var metadata = Metadata()
    @Volatile private var closed = false
    private var thread: Thread? = null

    internal data class Metadata(val title: String = "", val subtitle: String = "", val artUrl: String = "")

    @Synchronized
    fun start() {
        if (closed || thread != null) return
        thread = Thread(::run, "nuvio-linux-mpris").apply {
            isDaemon = true
            start()
        }
    }

    fun setPlaying(value: Boolean) {
        playing = value
    }

    fun setMetadata(title: String?, subtitle: String?, artUrl: String?) {
        metadata = Metadata(title.orEmpty(), subtitle.orEmpty(), artUrl.orEmpty())
    }

    override fun close() {
        closed = true
        thread?.interrupt()
    }

    private fun run() {
        val connection = runCatching(connect)
            .onFailure { log.w(it) { "Could not connect to the session D-Bus for MPRIS" } }
            .getOrNull() ?: return
        try {
            val name = connection.requestPlayerName()
            if (name == null) {
                log.w { "Could not own an MPRIS bus name" }
                return
            }
            log.d { "Registered MPRIS player $name" }
            var lastPlaying = playing
            var lastMetadata = metadata
            while (!closed && !Thread.currentThread().isInterrupted) {
                if (!connection.readWrite(POLL_MS)) break
                while (true) {
                    val message = connection.popMessage() ?: break
                    try {
                        handle(connection, message)
                    } catch (error: Throwable) {
                        log.w(error) { "MPRIS request failed" }
                    } finally {
                        connection.api.dbus_message_unref(message)
                    }
                }
                val nowPlaying = playing
                val nowMetadata = metadata
                if (nowPlaying != lastPlaying || nowMetadata != lastMetadata) {
                    val changed = buildList {
                        if (nowPlaying != lastPlaying) add("PlaybackStatus")
                        if (nowMetadata != lastMetadata) add("Metadata")
                    }
                    lastPlaying = nowPlaying
                    lastMetadata = nowMetadata
                    runCatching { connection.emitPropertiesChanged(PLAYER_INTERFACE, changed) { playerProperty(it) } }
                        .onFailure { log.w(it) { "Could not publish MPRIS state" } }
                }
            }
        } finally {
            connection.close()
        }
    }

    private fun handle(connection: Connection, message: Pointer) {
        val api = connection.api
        if (api.dbus_message_get_type(message) != MESSAGE_METHOD_CALL) return
        val path = api.dbus_message_get_path(message)
        val iface = api.dbus_message_get_interface(message)
        val member = api.dbus_message_get_member(message).orEmpty()

        if (iface == PEER_INTERFACE || (iface == null && member == "Ping")) {
            if (member == "Ping") connection.reply(message) else connection.replyError(message, ERROR_UNKNOWN_METHOD, member)
            return
        }
        if (path != OBJECT_PATH) {
            if (member == "Introspect" && path != null && OBJECT_PATH.startsWith(path)) {
                connection.reply(message) { string(childNodeXml(path)) }
            } else {
                connection.replyError(message, ERROR_UNKNOWN_OBJECT, path.orEmpty())
            }
            return
        }
        when (iface ?: interfaceForMember(member)) {
            INTROSPECTABLE_INTERFACE -> connection.reply(message) { string(INTROSPECTION_XML) }
            PROPERTIES_INTERFACE -> handleProperties(connection, message, member)
            ROOT_INTERFACE -> when (member) {
                "Raise", "Quit" -> connection.reply(message)
                else -> connection.replyError(message, ERROR_UNKNOWN_METHOD, member)
            }
            PLAYER_INTERFACE -> {
                val command = when (member) {
                    "Play" -> LinuxMediaCommand.Play
                    "Pause" -> LinuxMediaCommand.Pause
                    "PlayPause" -> LinuxMediaCommand.PlayPause
                    "Stop" -> LinuxMediaCommand.Stop
                    // Advertised as unsupported (CanGoNext/CanGoPrevious/CanSeek are false); the
                    // spec asks players to accept these calls and do nothing.
                    "Next", "Previous", "Seek", "SetPosition", "OpenUri" -> null
                    else -> return connection.replyError(message, ERROR_UNKNOWN_METHOD, member)
                }
                connection.reply(message)
                if (command != null) onCommand(command)
            }
            else -> connection.replyError(message, ERROR_UNKNOWN_METHOD, member)
        }
    }

    private fun handleProperties(connection: Connection, message: Pointer, member: String) {
        val api = connection.api
        when (member) {
            "Get" -> {
                val iface = PointerByReference()
                val name = PointerByReference()
                if (api.dbus_message_get_args(message, null, TYPE_STRING, iface, TYPE_STRING, name, TYPE_INVALID) == 0) {
                    return connection.replyError(message, ERROR_INVALID_ARGS, "Expected (ss)")
                }
                val property = properties(iface.value.getString(0, "UTF-8"))?.invoke(name.value.getString(0, "UTF-8"))
                    ?: return connection.replyError(message, ERROR_INVALID_ARGS, "No such property")
                connection.reply(message) { variant(property.signature) { property.write(this) } }
            }
            "GetAll" -> {
                val iface = PointerByReference()
                if (api.dbus_message_get_args(message, null, TYPE_STRING, iface, TYPE_INVALID) == 0) {
                    return connection.replyError(message, ERROR_INVALID_ARGS, "Expected (s)")
                }
                val names = when (iface.value.getString(0, "UTF-8")) {
                    ROOT_INTERFACE -> ROOT_PROPERTIES
                    PLAYER_INTERFACE -> PLAYER_PROPERTIES
                    else -> emptyList()
                }
                val lookup = properties(iface.value.getString(0, "UTF-8"))
                connection.reply(message) {
                    array("{sv}") {
                        names.forEach { name -> lookup?.invoke(name)?.let { property(name, it) } }
                    }
                }
            }
            "Set" -> connection.replyError(message, ERROR_PROPERTY_READ_ONLY, "Properties are read-only")
            else -> connection.replyError(message, ERROR_UNKNOWN_METHOD, member)
        }
    }

    private fun properties(iface: String): ((String) -> Property?)? = when (iface) {
        ROOT_INTERFACE -> ::rootProperty
        PLAYER_INTERFACE -> ::playerProperty
        else -> null
    }

    private fun rootProperty(name: String): Property? = when (name) {
        "CanQuit", "CanRaise", "HasTrackList" -> Property("b") { boolean(false) }
        "Identity" -> Property("s") { string(IDENTITY) }
        "DesktopEntry" -> Property("s") { string(DESKTOP_ENTRY) }
        "SupportedUriSchemes", "SupportedMimeTypes" -> Property("as") { array("s") {} }
        else -> null
    }

    private fun playerProperty(name: String): Property? = when (name) {
        "PlaybackStatus" -> Property("s") { string(if (playing) "Playing" else "Paused") }
        "Rate", "MinimumRate", "MaximumRate", "Volume" -> Property("d") { double(1.0) }
        "Position" -> Property("x") { int64(0L) }
        "CanPlay", "CanPause", "CanControl" -> Property("b") { boolean(true) }
        "CanGoNext", "CanGoPrevious", "CanSeek" -> Property("b") { boolean(false) }
        "Metadata" -> Property("a{sv}") { writeMetadata(metadata) }
        else -> null
    }

    private fun Writer.writeMetadata(value: Metadata) = array("{sv}") {
        property("mpris:trackid", Property("o") { objectPath(TRACK_ID) })
        if (value.title.isNotBlank()) property("xesam:title", Property("s") { string(value.title) })
        if (value.subtitle.isNotBlank()) property("xesam:album", Property("s") { string(value.subtitle) })
        if (value.artUrl.isNotBlank()) property("mpris:artUrl", Property("s") { string(value.artUrl) })
    }

    internal class Property(val signature: String, val write: Writer.() -> Unit)

    /** Appends values to a message through libdbus' DBusMessageIter API. */
    internal class Writer(private val api: MprisDbus, private val iter: Pointer) {
        private fun basic(type: Int, value: Memory) {
            check(api.dbus_message_iter_append_basic(iter, type, value) != 0) { "Out of memory" }
        }

        private fun pointerTo(type: Int, value: String) {
            val text = utf8(value)
            val holder = Memory(Native.POINTER_SIZE.toLong()).apply { setPointer(0, text) }
            basic(type, holder)
            // Keep the string alive until libdbus has copied it.
            text.size()
        }

        fun string(value: String) = pointerTo(TYPE_STRING, value)
        fun objectPath(value: String) = pointerTo(TYPE_OBJECT_PATH, value)
        fun boolean(value: Boolean) = basic(TYPE_BOOLEAN, Memory(4).apply { setInt(0, if (value) 1 else 0) })
        fun double(value: Double) = basic(TYPE_DOUBLE, Memory(8).apply { setDouble(0, value) })
        fun int64(value: Long) = basic(TYPE_INT64, Memory(8).apply { setLong(0, value) })

        private fun container(type: Int, signature: String?, body: Writer.() -> Unit) {
            val sub = Memory(ITER_SIZE).apply { clear() }
            check(api.dbus_message_iter_open_container(iter, type, signature, sub) != 0) { "Out of memory" }
            Writer(api, sub).body()
            check(api.dbus_message_iter_close_container(iter, sub) != 0) { "Out of memory" }
        }

        fun variant(signature: String, body: Writer.() -> Unit) = container(TYPE_VARIANT, signature, body)
        fun array(elementSignature: String, body: Writer.() -> Unit) = container(TYPE_ARRAY, elementSignature, body)
        fun property(name: String, value: Property) = container(TYPE_DICT_ENTRY, null) {
            string(name)
            variant(value.signature) { value.write(this) }
        }
    }

    /** A private session-bus connection owned by the MPRIS thread. */
    internal class Connection(val api: MprisDbus, private val connection: Pointer) {
        fun readWrite(timeoutMs: Int): Boolean = api.dbus_connection_read_write(connection, timeoutMs) != 0

        fun popMessage(): Pointer? = api.dbus_connection_pop_message(connection)

        /** Owns org.mpris.MediaPlayer2.nuvio, or a per-process name if another Nuvio holds it. */
        fun requestPlayerName(): String? {
            val candidates = listOf(BUS_NAME, "$BUS_NAME.instance${ProcessHandle.current().pid()}")
            for (name in candidates) {
                val reply = call("RequestName", BUS_SERVICE, BUS_PATH, BUS_SERVICE) {
                    utf8(name).let { text ->
                        check(api.dbus_message_append_args(it, TYPE_STRING, PointerByReference(text), TYPE_UINT32, IntByReference(NAME_FLAG_DO_NOT_QUEUE), TYPE_INVALID) != 0)
                    }
                }
                val result = IntByReference()
                try {
                    check(api.dbus_message_get_args(reply, null, TYPE_UINT32, result, TYPE_INVALID) != 0)
                } finally {
                    api.dbus_message_unref(reply)
                }
                if (result.value == NAME_PRIMARY_OWNER || result.value == NAME_ALREADY_OWNER) return name
            }
            return null
        }

        fun reply(call: Pointer, body: Writer.() -> Unit = {}) {
            if (api.dbus_message_get_no_reply(call) != 0) return
            val reply = checkNotNull(api.dbus_message_new_method_return(call))
            try {
                Writer(api, iterFor(reply)).body()
                send(reply)
            } finally {
                api.dbus_message_unref(reply)
            }
        }

        fun replyError(call: Pointer, name: String, text: String) {
            if (api.dbus_message_get_no_reply(call) != 0) return
            val reply = checkNotNull(api.dbus_message_new_error(call, name, text))
            try {
                send(reply)
            } finally {
                api.dbus_message_unref(reply)
            }
        }

        fun emitPropertiesChanged(iface: String, names: List<String>, lookup: (String) -> Property?) {
            val signal = checkNotNull(api.dbus_message_new_signal(OBJECT_PATH, PROPERTIES_INTERFACE, "PropertiesChanged"))
            try {
                Writer(api, iterFor(signal)).apply {
                    string(iface)
                    array("{sv}") { names.forEach { name -> lookup(name)?.let { property(name, it) } } }
                    array("s") {}
                }
                send(signal)
            } finally {
                api.dbus_message_unref(signal)
            }
        }

        private fun iterFor(message: Pointer): Pointer =
            Memory(ITER_SIZE).apply {
                clear()
                api.dbus_message_iter_init_append(message, this)
            }

        private fun send(message: Pointer) {
            check(api.dbus_connection_send(connection, message, null) != 0) { "Out of memory" }
            api.dbus_connection_flush(connection)
        }

        fun close() {
            api.dbus_connection_close(connection)
            api.dbus_connection_unref(connection)
        }

        private fun call(
            method: String,
            service: String,
            path: String,
            iface: String,
            append: (Pointer) -> Unit = {},
        ): Pointer {
            val message = checkNotNull(api.dbus_message_new_method_call(service, path, iface, method))
            try {
                append(message)
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CALL_TIMEOUT_MS.toLong())
                val pendingReference = PointerByReference()
                check(api.dbus_connection_send_with_reply(connection, message, pendingReference, CALL_TIMEOUT_MS) != 0)
                val pending = checkNotNull(pendingReference.value) { "$iface.$method disconnected" }
                try {
                    while (api.dbus_pending_call_get_completed(pending) == 0) {
                        check(!Thread.currentThread().isInterrupted) { "$iface.$method cancelled" }
                        val remaining = deadline - System.nanoTime()
                        check(remaining > 0) { "$iface.$method timed out" }
                        val pollMs = TimeUnit.NANOSECONDS.toMillis(remaining).coerceIn(1, POLL_MS.toLong()).toInt()
                        check(api.dbus_connection_read_write_dispatch(connection, pollMs) != 0) { "$iface.$method disconnected" }
                    }
                    val reply = checkNotNull(api.dbus_pending_call_steal_reply(pending)) { "$iface.$method failed" }
                    if (api.dbus_message_get_type(reply) != MESSAGE_METHOD_RETURN) {
                        api.dbus_message_unref(reply)
                        error("$iface.$method failed")
                    }
                    return reply
                } finally {
                    api.dbus_pending_call_cancel(pending)
                    api.dbus_pending_call_unref(pending)
                }
            } finally {
                api.dbus_message_unref(message)
            }
        }

        companion object {
            // SONAME works on installed runtimes without the development-package symlink.
            private val dbus by lazy {
                Native.load("libdbus-1.so.3", MprisDbus::class.java).also {
                    check(it.dbus_threads_init_default() != 0)
                }
            }

            fun open(address: String = sessionBusAddress()): Connection {
                val api = dbus
                // dbus_bus_get_private() can block indefinitely during authentication, so
                // register with Hello ourselves under a timeout (as LinuxScreenSaverInhibitor does).
                val raw = checkNotNull(api.dbus_connection_open_private(address, null)) { "Cannot connect to session D-Bus" }
                api.dbus_connection_set_exit_on_disconnect(raw, 0)
                val connection = Connection(api, raw)
                try {
                    val hello = connection.call("Hello", BUS_SERVICE, BUS_PATH, BUS_SERVICE)
                    try {
                        val uniqueName = PointerByReference()
                        check(api.dbus_message_get_args(hello, null, TYPE_STRING, uniqueName, TYPE_INVALID) != 0)
                        check(api.dbus_bus_set_unique_name(raw, uniqueName.value.getString(0, "UTF-8")) != 0)
                    } finally {
                        api.dbus_message_unref(hello)
                    }
                    return connection
                } catch (error: Throwable) {
                    connection.close()
                    throw error
                }
            }

            private fun sessionBusAddress(): String {
                System.getenv("DBUS_SESSION_BUS_ADDRESS")?.takeIf { it.isNotBlank() }?.let { return it }
                val runtimeDir = checkNotNull(System.getenv("XDG_RUNTIME_DIR")) { "Cannot locate session D-Bus" }
                val escaped = checkNotNull(dbus.dbus_address_escape_value("$runtimeDir/bus"))
                return try {
                    "unix:path=${escaped.getString(0, "UTF-8")}"
                } finally {
                    dbus.dbus_free(escaped)
                }
            }
        }
    }

    companion object {
        internal const val BUS_NAME = "org.mpris.MediaPlayer2.nuvio"
        internal const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
        internal const val ROOT_INTERFACE = "org.mpris.MediaPlayer2"
        internal const val PLAYER_INTERFACE = "org.mpris.MediaPlayer2.Player"
        private const val TRACK_ID = "/com/nuvio/app/CurrentTrack"
        private const val IDENTITY = "Nuvio"
        private const val DESKTOP_ENTRY = "nuvio"
        private const val PROPERTIES_INTERFACE = "org.freedesktop.DBus.Properties"
        private const val INTROSPECTABLE_INTERFACE = "org.freedesktop.DBus.Introspectable"
        private const val PEER_INTERFACE = "org.freedesktop.DBus.Peer"
        private const val BUS_SERVICE = "org.freedesktop.DBus"
        private const val BUS_PATH = "/org/freedesktop/DBus"
        private const val ERROR_UNKNOWN_METHOD = "org.freedesktop.DBus.Error.UnknownMethod"
        private const val ERROR_UNKNOWN_OBJECT = "org.freedesktop.DBus.Error.UnknownObject"
        private const val ERROR_INVALID_ARGS = "org.freedesktop.DBus.Error.InvalidArgs"
        private const val ERROR_PROPERTY_READ_ONLY = "org.freedesktop.DBus.Error.PropertyReadOnly"

        private const val TYPE_INVALID = 0
        private const val TYPE_BOOLEAN = 'b'.code
        private const val TYPE_INT64 = 'x'.code
        private const val TYPE_UINT32 = 'u'.code
        private const val TYPE_DOUBLE = 'd'.code
        private const val TYPE_STRING = 's'.code
        private const val TYPE_OBJECT_PATH = 'o'.code
        private const val TYPE_VARIANT = 'v'.code
        private const val TYPE_ARRAY = 'a'.code
        private const val TYPE_DICT_ENTRY = 'e'.code
        private const val MESSAGE_METHOD_CALL = 1
        private const val MESSAGE_METHOD_RETURN = 2
        private const val NAME_FLAG_DO_NOT_QUEUE = 4
        private const val NAME_PRIMARY_OWNER = 1
        private const val NAME_ALREADY_OWNER = 4
        private const val CALL_TIMEOUT_MS = 3000
        private const val POLL_MS = 100

        // sizeof(DBusMessageIter) is 72 bytes on 64-bit; leave headroom for any ABI.
        private const val ITER_SIZE = 128L

        private val ROOT_PROPERTIES = listOf(
            "CanQuit", "CanRaise", "HasTrackList", "Identity", "DesktopEntry",
            "SupportedUriSchemes", "SupportedMimeTypes",
        )
        private val PLAYER_PROPERTIES = listOf(
            "PlaybackStatus", "Rate", "Metadata", "Volume", "Position", "MinimumRate", "MaximumRate",
            "CanGoNext", "CanGoPrevious", "CanPlay", "CanPause", "CanSeek", "CanControl",
        )

        private fun interfaceForMember(member: String): String? = when (member) {
            "Introspect" -> INTROSPECTABLE_INTERFACE
            "Get", "GetAll", "Set" -> PROPERTIES_INTERFACE
            "Raise", "Quit" -> ROOT_INTERFACE
            "Play", "Pause", "PlayPause", "Stop", "Next", "Previous", "Seek", "SetPosition", "OpenUri" -> PLAYER_INTERFACE
            else -> null
        }

        private fun childNodeXml(path: String): String {
            val child = OBJECT_PATH.removePrefix(path).trimStart('/').substringBefore('/')
            return "<node><node name=\"$child\"/></node>"
        }

        private val INTROSPECTION_XML = """
            <!DOCTYPE node PUBLIC "-//freedesktop//DTD D-BUS Object Introspection 1.0//EN"
             "http://www.freedesktop.org/standards/dbus/1.0/introspect.dtd">
            <node>
              <interface name="org.freedesktop.DBus.Introspectable">
                <method name="Introspect"><arg name="xml" type="s" direction="out"/></method>
              </interface>
              <interface name="org.freedesktop.DBus.Properties">
                <method name="Get"><arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="v" direction="out"/></method>
                <method name="GetAll"><arg type="s" direction="in"/><arg type="a{sv}" direction="out"/></method>
                <method name="Set"><arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="v" direction="in"/></method>
                <signal name="PropertiesChanged"><arg type="s"/><arg type="a{sv}"/><arg type="as"/></signal>
              </interface>
              <interface name="org.mpris.MediaPlayer2">
                <method name="Raise"/>
                <method name="Quit"/>
                <property name="CanQuit" type="b" access="read"/>
                <property name="CanRaise" type="b" access="read"/>
                <property name="HasTrackList" type="b" access="read"/>
                <property name="Identity" type="s" access="read"/>
                <property name="DesktopEntry" type="s" access="read"/>
                <property name="SupportedUriSchemes" type="as" access="read"/>
                <property name="SupportedMimeTypes" type="as" access="read"/>
              </interface>
              <interface name="org.mpris.MediaPlayer2.Player">
                <method name="Next"/>
                <method name="Previous"/>
                <method name="Pause"/>
                <method name="PlayPause"/>
                <method name="Stop"/>
                <method name="Play"/>
                <method name="Seek"><arg name="Offset" type="x" direction="in"/></method>
                <method name="SetPosition"><arg name="TrackId" type="o" direction="in"/><arg name="Position" type="x" direction="in"/></method>
                <method name="OpenUri"><arg name="Uri" type="s" direction="in"/></method>
                <signal name="Seeked"><arg name="Position" type="x"/></signal>
                <property name="PlaybackStatus" type="s" access="read"/>
                <property name="Rate" type="d" access="read"/>
                <property name="Metadata" type="a{sv}" access="read"/>
                <property name="Volume" type="d" access="read"/>
                <property name="Position" type="x" access="read"/>
                <property name="MinimumRate" type="d" access="read"/>
                <property name="MaximumRate" type="d" access="read"/>
                <property name="CanGoNext" type="b" access="read"/>
                <property name="CanGoPrevious" type="b" access="read"/>
                <property name="CanPlay" type="b" access="read"/>
                <property name="CanPause" type="b" access="read"/>
                <property name="CanSeek" type="b" access="read"/>
                <property name="CanControl" type="b" access="read"/>
              </interface>
            </node>
        """.trimIndent()

        private fun utf8(value: String): Memory {
            val bytes = value.toByteArray(Charsets.UTF_8)
            return Memory(bytes.size + 1L).apply {
                write(0, bytes, 0, bytes.size)
                setByte(bytes.size.toLong(), 0)
            }
        }
    }
}

/** Minimal libdbus mapping for exporting the MPRIS object, using the project's existing JNA dependency. */
internal interface MprisDbus : Library {
    fun dbus_threads_init_default(): Int
    fun dbus_address_escape_value(value: String): Pointer?
    fun dbus_free(memory: Pointer)
    fun dbus_connection_open_private(address: String, error: Pointer?): Pointer?
    fun dbus_bus_set_unique_name(connection: Pointer, name: String): Int
    fun dbus_connection_set_exit_on_disconnect(connection: Pointer, enabled: Int)
    fun dbus_connection_close(connection: Pointer)
    fun dbus_connection_unref(connection: Pointer)
    fun dbus_connection_read_write(connection: Pointer, timeout: Int): Int
    fun dbus_connection_read_write_dispatch(connection: Pointer, timeout: Int): Int
    fun dbus_connection_pop_message(connection: Pointer): Pointer?
    fun dbus_connection_send(connection: Pointer, message: Pointer, serial: Pointer?): Int
    fun dbus_connection_flush(connection: Pointer)
    fun dbus_connection_send_with_reply(connection: Pointer, message: Pointer, pending: PointerByReference, timeout: Int): Int
    fun dbus_pending_call_get_completed(pending: Pointer): Int
    fun dbus_pending_call_steal_reply(pending: Pointer): Pointer?
    fun dbus_pending_call_cancel(pending: Pointer)
    fun dbus_pending_call_unref(pending: Pointer)
    fun dbus_message_new_method_call(destination: String, path: String, iface: String, method: String): Pointer?
    fun dbus_message_new_method_return(call: Pointer): Pointer?
    fun dbus_message_new_error(call: Pointer, name: String, text: String): Pointer?
    fun dbus_message_new_signal(path: String, iface: String, name: String): Pointer?
    fun dbus_message_get_type(message: Pointer): Int
    fun dbus_message_get_path(message: Pointer): String?
    fun dbus_message_get_interface(message: Pointer): String?
    fun dbus_message_get_member(message: Pointer): String?
    fun dbus_message_get_no_reply(message: Pointer): Int
    fun dbus_message_append_args(message: Pointer, firstType: Int, vararg args: Any): Int
    fun dbus_message_get_args(message: Pointer, error: Pointer?, firstType: Int, vararg args: Any): Int
    fun dbus_message_iter_init_append(message: Pointer, iter: Pointer)
    fun dbus_message_iter_append_basic(iter: Pointer, type: Int, value: Pointer): Int
    fun dbus_message_iter_open_container(iter: Pointer, type: Int, signature: String?, sub: Pointer): Int
    fun dbus_message_iter_close_container(iter: Pointer, sub: Pointer): Int
    fun dbus_message_unref(message: Pointer)
}
