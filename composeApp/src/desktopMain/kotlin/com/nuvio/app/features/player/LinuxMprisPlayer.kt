package com.nuvio.app.features.player

import co.touchlab.kermit.Logger
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusMemberName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.exceptions.DBusException
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant

internal enum class LinuxMediaCommand { Play, Pause, PlayPause, Stop }

@DBusInterfaceName("org.mpris.MediaPlayer2")
internal interface MprisRoot : DBusInterface {
    @DBusMemberName("Raise")
    fun raise()

    @DBusMemberName("Quit")
    fun quit()
}

@DBusInterfaceName("org.mpris.MediaPlayer2.Player")
internal interface MprisPlayer : DBusInterface {
    @DBusMemberName("Play")
    fun play()

    @DBusMemberName("Pause")
    fun pause()

    @DBusMemberName("PlayPause")
    fun playPause()

    @DBusMemberName("Stop")
    fun stop()

    @DBusMemberName("Next")
    fun next()

    @DBusMemberName("Previous")
    fun previous()

    @DBusMemberName("Seek")
    fun seek(offset: Long)

    @DBusMemberName("SetPosition")
    fun setPosition(trackId: DBusPath, position: Long)

    @DBusMemberName("OpenUri")
    fun openUri(uri: String)
}

internal class LinuxMprisPlayer(
    private val onCommand: (LinuxMediaCommand) -> Unit,
    private val connect: () -> DBusConnection = {
        DBusConnectionBuilder.forSessionBus().withShared(false).build()
    },
) : AutoCloseable {
    private val log = Logger.withTag("LinuxMpris")
    private val lock = Any()
    private var connection: DBusConnection? = null
    private var started = false
    private var closed = false

    @Volatile private var playing = false
    @Volatile private var metadata = Metadata()

    internal data class Metadata(val title: String = "", val subtitle: String = "", val artUrl: String = "")

    fun start() {
        synchronized(lock) {
            if (started || closed) return
            started = true
        }
        Thread(::register, "nuvio-linux-mpris").apply {
            isDaemon = true
            start()
        }
    }

    fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        publish("PlaybackStatus")
    }

    fun setMetadata(title: String?, subtitle: String?, artUrl: String?) {
        val next = Metadata(title.orEmpty(), subtitle.orEmpty(), artUrl.orEmpty())
        if (metadata == next) return
        metadata = next
        publish("Metadata")
    }

    override fun close() {
        val open = synchronized(lock) {
            closed = true
            connection.also { connection = null }
        } ?: return
        Thread({ runCatching { open.close() } }, "nuvio-linux-mpris-close").apply {
            isDaemon = true
            start()
        }
    }

    private fun register() {
        val bus = runCatching(connect)
            .onFailure { log.w(it) { "Could not connect to the session D-Bus for MPRIS" } }
            .getOrNull() ?: return
        try {
            bus.exportObject(OBJECT_PATH, Service())
            val name = listOf(BUS_NAME, "$BUS_NAME.instance${ProcessHandle.current().pid()}")
                .firstOrNull { candidate -> runCatching { bus.requestBusName(candidate) }.isSuccess }
            if (name == null) {
                log.w { "Could not own an MPRIS bus name" }
                bus.close()
                return
            }
            val keep = synchronized(lock) {
                if (!closed) connection = bus
                !closed
            }
            if (!keep) bus.close()
        } catch (error: DBusException) {
            log.w(error) { "Could not publish the MPRIS player" }
            runCatching { bus.close() }
        }
    }

    private fun publish(property: String) {
        val bus = synchronized(lock) { connection } ?: return
        val value = playerProperty(property) ?: return
        runCatching {
            bus.sendMessage(
                Properties.PropertiesChanged(OBJECT_PATH, PLAYER_INTERFACE, mapOf(property to value), emptyList()),
            )
        }.onFailure { log.w(it) { "Could not publish MPRIS state" } }
    }

    private fun rootProperty(name: String): Variant<*>? = when (name) {
        "CanQuit", "CanRaise", "HasTrackList" -> Variant(false)
        "Identity" -> Variant(IDENTITY)
        "DesktopEntry" -> Variant(DESKTOP_ENTRY)
        "SupportedUriSchemes", "SupportedMimeTypes" -> Variant(emptyList<String>(), "as")
        else -> null
    }

    private fun playerProperty(name: String): Variant<*>? = when (name) {
        "PlaybackStatus" -> Variant(if (playing) "Playing" else "Paused")
        "Rate", "MinimumRate", "MaximumRate", "Volume" -> Variant(1.0)
        "Position" -> Variant(0L)
        "CanPlay", "CanPause", "CanControl" -> Variant(true)
        "CanGoNext", "CanGoPrevious", "CanSeek" -> Variant(false)
        "Metadata" -> Variant(metadataMap(metadata), "a{sv}")
        else -> null
    }

    private fun metadataMap(value: Metadata): Map<String, Variant<*>> = buildMap {
        put("mpris:trackid", Variant(DBusPath(TRACK_ID)))
        if (value.title.isNotBlank()) put("xesam:title", Variant(value.title))
        if (value.subtitle.isNotBlank()) put("xesam:album", Variant(value.subtitle))
        if (value.artUrl.isNotBlank()) put("mpris:artUrl", Variant(value.artUrl))
    }

    private fun properties(iface: String): Pair<List<String>, (String) -> Variant<*>?> = when (iface) {
        ROOT_INTERFACE -> ROOT_PROPERTIES to ::rootProperty
        PLAYER_INTERFACE -> PLAYER_PROPERTIES to ::playerProperty
        else -> throw DBusExecutionException("Unknown interface $iface")
    }

    internal inner class Service : MprisRoot, MprisPlayer, Properties {
        override fun getObjectPath() = OBJECT_PATH

        override fun raise() = Unit
        override fun quit() = Unit

        override fun play() = onCommand(LinuxMediaCommand.Play)
        override fun pause() = onCommand(LinuxMediaCommand.Pause)
        override fun playPause() = onCommand(LinuxMediaCommand.PlayPause)
        override fun stop() = onCommand(LinuxMediaCommand.Stop)
        override fun next() = Unit
        override fun previous() = Unit
        override fun seek(offset: Long) = Unit
        override fun setPosition(trackId: DBusPath, position: Long) = Unit
        override fun openUri(uri: String) = Unit

        @Suppress("UNCHECKED_CAST")
        override fun <A : Any?> Get(interfaceName: String, propertyName: String): A =
            (properties(interfaceName).second(propertyName) ?: throw DBusExecutionException("Unknown property $propertyName")) as A

        override fun <A : Any?> Set(interfaceName: String, propertyName: String, value: A) =
            throw DBusExecutionException("$propertyName is read-only")

        override fun GetAll(interfaceName: String): Map<String, Variant<*>> {
            val (names, lookup) = properties(interfaceName)
            return names.mapNotNull { name -> lookup(name)?.let { name to it } }.toMap()
        }
    }

    internal companion object {
        const val BUS_NAME = "org.mpris.MediaPlayer2.nuvio"
        const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
        const val ROOT_INTERFACE = "org.mpris.MediaPlayer2"
        const val PLAYER_INTERFACE = "org.mpris.MediaPlayer2.Player"
        private const val TRACK_ID = "/com/nuvio/app/CurrentTrack"
        private const val IDENTITY = "Nuvio"
        private const val DESKTOP_ENTRY = "nuvio"
        private val ROOT_PROPERTIES = listOf(
            "CanQuit", "CanRaise", "HasTrackList", "Identity", "DesktopEntry",
            "SupportedUriSchemes", "SupportedMimeTypes",
        )
        private val PLAYER_PROPERTIES = listOf(
            "PlaybackStatus", "Rate", "MinimumRate", "MaximumRate", "Volume", "Position", "Metadata",
            "CanPlay", "CanPause", "CanControl", "CanGoNext", "CanGoPrevious", "CanSeek",
        )
    }
}
