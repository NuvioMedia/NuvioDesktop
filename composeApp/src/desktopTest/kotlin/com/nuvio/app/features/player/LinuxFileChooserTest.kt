package com.nuvio.app.features.player

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinuxFileChooserTest {
    private lateinit var daemon: Process
    private lateinit var address: String
    private lateinit var directory: File
    private lateinit var services: DBusConnection
    private lateinit var client: DBusConnection

    @Before
    fun startBus() {
        assumeTrue(System.getProperty("os.name").contains("linux", ignoreCase = true))
        assumeTrue(File("/usr/bin/dbus-daemon").canExecute())
        directory = File("build/tmp/portal-test-${System.nanoTime()}").absoluteFile.apply { mkdirs() }
        address = "unix:path=${directory.absolutePath}/bus"
        val config = File(directory, "bus.conf").apply {
            writeText(
                """
                <!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-BUS Bus Configuration 1.0//EN"
                 "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
                <busconfig>
                  <type>session</type>
                  <listen>$address</listen>
                  <auth>EXTERNAL</auth>
                  <policy context="default">
                    <allow send_destination="*" eavesdrop="true"/>
                    <allow eavesdrop="true"/>
                    <allow own="*"/>
                  </policy>
                </busconfig>
                """.trimIndent(),
            )
        }
        daemon = ProcessBuilder("dbus-daemon", "--config-file=${config.absolutePath}", "--nofork", "--print-address")
            .redirectErrorStream(true)
            .start()
        daemon.inputStream.bufferedReader().readLine()
        services = DBusConnectionBuilder.forAddress(address).withShared(false).build()
        client = DBusConnectionBuilder.forAddress(address).withShared(false).build()
    }

    @After
    fun stopBus() {
        if (!::daemon.isInitialized) return
        runCatching { client.close() }
        runCatching { services.close() }
        daemon.destroy()
        daemon.waitFor(5, TimeUnit.SECONDS)
        directory.deleteRecursively()
    }

    @Test
    fun selectedFileAndFontFiltersAreSentThroughThePortal() {
        val file = directory.toPath().resolve("Noto Naskh Arabic.ttf").also { Files.writeString(it, "font") }
        var call: PortalCall? = null
        exportPortal(UInt32(0), listOf(file.toUri().toString())) { call = it }

        val filters = listOf(
            PortalFileFilter("Fonts", listOf("*.[tT][tT][fF]", "*.[oO][tT][fF]")),
        )
        val selected = LinuxFileChooser.selectFile(client, "Import font", "x11:1a2b", filters)

        assertEquals(file, selected)
        val portalCall = assertNotNull(call)
        assertEquals("x11:1a2b", portalCall.parentWindow)
        assertEquals("Import font", portalCall.title)
        assertTrue((portalCall.options["handle_token"]?.value as? String)?.startsWith("nuvio_") == true)
        assertEquals(false, portalCall.options["multiple"]?.value)
        assertEquals(true, portalCall.options["modal"]?.value)
        val encodedFilters = portalCall.options.getValue("filters").value as List<*>
        val filter = encodedFilters.single() as Array<*>
        assertEquals("Fonts", filter[0])
        val rules = filter[1] as List<*>
        assertEquals(
            listOf(0L to "*.[tT][tT][fF]", 0L to "*.[oO][tT][fF]"),
            rules.map { rule ->
                val values = rule as Array<*>
                (values[0] as Number).toLong() to values[1]
            },
        )
    }

    @Test
    fun cancelledPortalDialogReturnsNull() {
        var called = false
        exportPortal(UInt32(1), emptyList()) { called = true }

        assertNull(LinuxFileChooser.selectFile(client, "Import font"))
        assertTrue(called)
    }

    @Test
    fun failedPortalResponseThrowsSoCallerCanFallBack() {
        exportPortal(UInt32(2), emptyList())

        assertFailsWith<IllegalStateException> {
            LinuxFileChooser.selectFile(client, "Import font")
        }
    }

    @Test
    fun lostPortalServiceFailsPendingRequest() {
        val opened = CountDownLatch(1)
        exportPortal(UInt32(0), emptyList(), sendResponse = false) { opened.countDown() }
        val pending = CompletableFuture.supplyAsync {
            runCatching { LinuxFileChooser.selectFile(client, "Import font") }
        }

        assertTrue(opened.await(5, TimeUnit.SECONDS))
        services.releaseBusName(LinuxFileChooser.PORTAL_SERVICE)

        val result = pending.get(5, TimeUnit.SECONDS)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Portal file chooser service went away"))
    }

    @Test
    fun missingPortalServiceThrowsSoCallerCanFallBack() {
        assertFailsWith<Exception> {
            LinuxFileChooser.selectFile(client, "Import font")
        }
    }

    private data class PortalCall(
        val parentWindow: String,
        val title: String,
        val options: Map<String, Variant<*>>,
    )

    private fun exportPortal(
        response: UInt32,
        resultUris: List<String>,
        sendResponse: Boolean = true,
        onCall: (PortalCall) -> Unit = {},
    ) {
        val sender = checkNotNull(client.uniqueName).removePrefix(":").replace('.', '_')
        services.exportObject(
            LinuxFileChooser.PORTAL_PATH,
            object : PortalFileChooser {
                override fun getObjectPath() = LinuxFileChooser.PORTAL_PATH

                override fun openFile(
                    parentWindow: String,
                    title: String,
                    options: Map<String, Variant<*>>,
                ): DBusPath {
                    onCall(PortalCall(parentWindow, title, options))
                    val token = options.getValue("handle_token").value as String
                    val requestPath = "/org/freedesktop/portal/desktop/request/$sender/$token"
                    val results = if (resultUris.isEmpty()) {
                        emptyMap()
                    } else {
                        mapOf("uris" to Variant(resultUris, "as"))
                    }
                    if (sendResponse) {
                        services.sendMessage(PortalRequest.Response(requestPath, response, results))
                    }
                    return DBusPath(requestPath)
                }
            },
        )
        services.requestBusName(LinuxFileChooser.PORTAL_SERVICE)
    }
}
