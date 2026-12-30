package com.nuvio.app.features.player

import com.nuvio.app.features.player.desktop.AwtNativeViewResolver
import java.awt.KeyboardFocusManager
import java.net.URI
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.freedesktop.dbus.DBusAsyncReply
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusMemberName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.connections.transports.AbstractTransport
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.DBusSigHandler
import org.freedesktop.dbus.matchrules.DBusMatchRuleBuilder
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.messages.Error
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

internal data class PortalFileFilter(val name: String, val patterns: List<String>)

@DBusInterfaceName("org.freedesktop.portal.FileChooser")
internal interface PortalFileChooser : DBusInterface {
    @DBusMemberName("OpenFile")
    fun openFile(parentWindow: String, title: String, options: Map<String, Variant<*>>): DBusPath
}

@DBusInterfaceName("org.freedesktop.portal.Request")
internal interface PortalRequest : DBusInterface {
    class Response(
        path: String,
        val response: UInt32,
        val results: Map<String, Variant<*>>,
    ) : DBusSignal(path, response, results)
}

internal object LinuxFileChooser {
    internal const val PORTAL_SERVICE = "org.freedesktop.portal.Desktop"
    internal const val PORTAL_PATH = "/org/freedesktop/portal/desktop"
    private const val CALL_TIMEOUT_MS = 3000L

    fun openFile(
        title: String,
        parentWindow: String = "",
        filters: List<PortalFileFilter> = emptyList(),
        address: String = sessionBusAddress(),
    ): Path? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CALL_TIMEOUT_MS)
        val connection = connect(address, deadline)
        try {
            return selectFile(connection, title, parentWindow, filters, deadline)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    internal fun selectFile(
        connection: DBusConnection,
        title: String,
        parentWindow: String = "",
        filters: List<PortalFileFilter> = emptyList(),
        deadline: Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CALL_TIMEOUT_MS),
    ): Path? {
        val token = "nuvio_${UUID.randomUUID().toString().replace("-", "")}"
        val sender = checkNotNull(connection.uniqueName).removePrefix(":").replace('.', '_')
        val requestNamespace = "/org/freedesktop/portal/desktop/request/$sender"
        val response = CompletableFuture<PortalRequest.Response>()
        val responseHandler = connection.addSigHandler(
            DBusMatchRuleBuilder.create()
                .withType(PortalRequest.Response::class.java)
                .withPathNamespace(requestNamespace)
                .build(),
            DBusSigHandler<PortalRequest.Response> { response.complete(it) },
        )
        val ownerHandler = connection.addSigHandler(
            DBusMatchRuleBuilder.create()
                .withType(DBus.NameOwnerChanged::class.java)
                .withArg0123(0, PORTAL_SERVICE)
                .build(),
            DBusSigHandler<DBus.NameOwnerChanged> { change ->
                if (change.name == PORTAL_SERVICE && change.oldOwner.isNotEmpty() && change.newOwner.isEmpty()) {
                    response.completeExceptionally(IllegalStateException("Portal file chooser service went away"))
                }
            },
        )
        try {
            val portal = connection.getRemoteObject(
                PORTAL_SERVICE,
                PORTAL_PATH,
                PortalFileChooser::class.java,
            )
            val options = buildOptions(token, filters)
            connection.callWithin(portal, "openFile", deadline, parentWindow, title, options)
            val result = response.get()
            if (result.response.toLong() == 1L) return null
            check(result.response.toLong() == 0L) {
                "Portal file chooser failed with response ${result.response}"
            }
            val uri = (result.results["uris"]?.value as? List<*>)?.firstOrNull() as? String
                ?: error("Portal file chooser did not return a file")
            return fileUriToPath(uri)
        } finally {
            ownerHandler.close()
            responseHandler.close()
        }
    }

    private fun buildOptions(token: String, filters: List<PortalFileFilter>): Map<String, Variant<*>> = buildMap {
        put("handle_token", Variant(token))
        put("multiple", Variant(false))
        put("modal", Variant(true))
        if (filters.isNotEmpty()) {
            val encoded = filters.map { filter ->
                arrayOf<Any>(
                    filter.name,
                    filter.patterns.map { pattern -> arrayOf<Any>(UInt32(0), pattern) },
                )
            }
            put("filters", Variant(encoded, "a(sa(us))"))
        }
    }

    private fun fileUriToPath(uri: String): Path {
        val parsed = URI(uri)
        require(parsed.scheme.equals("file", ignoreCase = true)) { "Unsupported URI from portal: $uri" }
        return Path.of(parsed)
    }

    private fun connect(address: String, deadline: Long): DBusConnection {
        val transport = AtomicReference<AbstractTransport?>()
        val result = CompletableFuture<DBusConnection>()
        val worker = Thread({
            runCatching {
                DBusConnectionBuilder.forAddress(address)
                    .withShared(false)
                    .transportConfig().withPreConnectCallback(transport::set).back()
                    .build()
            }.fold(result::complete, result::completeExceptionally)
        }, "nuvio-linux-portal-connect").apply {
            isDaemon = true
            start()
        }
        try {
            return result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        } catch (error: Throwable) {
            result.thenAccept { it.disconnect() }
            runCatching { transport.get()?.close() }
            worker.interrupt()
            throw error
        }
    }

    private fun DBusConnection.callWithin(
        remote: DBusInterface,
        method: String,
        deadline: Long,
        vararg args: Any,
    ): DBusAsyncReply<*> {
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

/** Must be called on the AWT event dispatch thread. */
internal fun portalParentWindow(): String {
    val window = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow ?: return ""
    val xid = runCatching { AwtNativeViewResolver.resolveNativeViewPointer(window) }.getOrNull() ?: return ""
    return if (xid > 0L) "x11:${xid.toString(16)}" else ""
}
