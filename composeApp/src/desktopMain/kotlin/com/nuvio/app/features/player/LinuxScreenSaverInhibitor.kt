package com.nuvio.app.features.player

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.freedesktop.dbus.DBusAsyncReply
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusMemberName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.connections.transports.AbstractTransport
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.messages.Error
import org.freedesktop.dbus.types.UInt32

internal enum class LinuxIdleInhibitTarget(val service: String, val path: String) {
    FreedesktopScreenSaver("org.freedesktop.ScreenSaver", "/org/freedesktop/ScreenSaver"),
    GnomeSessionManager("org.gnome.SessionManager", "/org/gnome/SessionManager"),
}

@DBusInterfaceName("org.freedesktop.ScreenSaver")
internal interface FreedesktopScreenSaverBus : DBusInterface {
    @DBusMemberName("Inhibit")
    fun inhibit(application: String, reason: String): UInt32

    @DBusMemberName("UnInhibit")
    fun unInhibit(cookie: UInt32)
}

@DBusInterfaceName("org.gnome.SessionManager")
internal interface GnomeSessionManagerBus : DBusInterface {
    @DBusMemberName("Inhibit")
    fun inhibit(application: String, toplevelXid: UInt32, reason: String, flags: UInt32): UInt32

    @DBusMemberName("Uninhibit")
    fun uninhibit(cookie: UInt32)
}

internal class LinuxScreenSaverInhibitor private constructor(
    private val connection: DBusConnection,
    private val target: LinuxIdleInhibitTarget,
    private val cookie: UInt32,
) : AutoCloseable {
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        try {
            val deadline = deadline()
            when (target) {
                LinuxIdleInhibitTarget.FreedesktopScreenSaver ->
                    connection.callWithin(remote<FreedesktopScreenSaverBus>(connection, target), "unInhibit", deadline, cookie)
                LinuxIdleInhibitTarget.GnomeSessionManager ->
                    connection.callWithin(remote<GnomeSessionManagerBus>(connection, target), "uninhibit", deadline, cookie)
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val APPLICATION = "Nuvio"
        private const val REASON = "Media playback"
        internal const val GNOME_INHIBIT_SUSPEND = 4L
        internal const val GNOME_INHIBIT_IDLE = 8L
        private const val CALL_TIMEOUT_MS = 3000L

        fun acquire(
            address: String = sessionBusAddress(),
            target: LinuxIdleInhibitTarget = LinuxIdleInhibitTarget.FreedesktopScreenSaver,
        ): LinuxScreenSaverInhibitor {
            val deadline = deadline()
            val connection = connect(address, deadline)
            try {
                val cookie = when (target) {
                    LinuxIdleInhibitTarget.FreedesktopScreenSaver -> connection.callWithin(
                        remote<FreedesktopScreenSaverBus>(connection, target), "inhibit", deadline,
                        APPLICATION, REASON,
                    ).reply as UInt32
                    LinuxIdleInhibitTarget.GnomeSessionManager -> connection.callWithin(
                        remote<GnomeSessionManagerBus>(connection, target), "inhibit", deadline,
                        APPLICATION, UInt32(0), REASON, UInt32(GNOME_INHIBIT_SUSPEND or GNOME_INHIBIT_IDLE),
                    ).reply as UInt32
                }
                return LinuxScreenSaverInhibitor(connection, target, cookie)
            } catch (error: Throwable) {
                connection.disconnect()
                throw error
            }
        }

        private fun deadline() = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CALL_TIMEOUT_MS)

        private inline fun <reified T : DBusInterface> remote(connection: DBusConnection, target: LinuxIdleInhibitTarget): T =
            connection.getRemoteObject(target.service, target.path, T::class.java)

        private fun connect(address: String, deadline: Long): DBusConnection {
            val transport = AtomicReference<AbstractTransport?>()
            val result = CompletableFuture<DBusConnection>()
            val builder = Thread({
                runCatching {
                    DBusConnectionBuilder.forAddress(address)
                        .withShared(false)
                        .transportConfig().withPreConnectCallback(transport::set).back()
                        .build()
                }.fold(result::complete, result::completeExceptionally)
            }, "nuvio-linux-screensaver-connect").apply {
                isDaemon = true
                start()
            }
            try {
                return result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
            } catch (error: Throwable) {
                result.thenAccept { it.disconnect() }
                runCatching { transport.get()?.close() }
                builder.interrupt()
                throw error
            }
        }

        private fun DBusConnection.callWithin(remote: DBusInterface, method: String, deadline: Long, vararg args: Any): DBusAsyncReply<*> {
            val reply = callMethodAsync(remote, method, *args)
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            val message = (if (remainingMs > 0) reply.call.getReply(remainingMs) else null) ?: error("$method timed out")
            (message as? Error)?.throwException()
            return reply
        }

        private fun sessionBusAddress(): String {
            System.getenv("DBUS_SESSION_BUS_ADDRESS")?.takeIf { it.isNotBlank() }?.let { return it }
            val runtimeDir = checkNotNull(System.getenv("XDG_RUNTIME_DIR")) { "Cannot locate session D-Bus" }
            return "unix:path=$runtimeDir/bus"
        }
    }
}
