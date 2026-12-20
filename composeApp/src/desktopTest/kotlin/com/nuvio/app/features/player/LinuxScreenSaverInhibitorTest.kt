package com.nuvio.app.features.player

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.types.UInt32
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LinuxScreenSaverInhibitorTest {
    private lateinit var daemon: Process
    private lateinit var address: String
    private lateinit var directory: File
    private lateinit var services: DBusConnection
    private val calls = CopyOnWriteArrayList<List<Any>>()

    @Before
    fun startBus() {
        assumeTrue(System.getProperty("os.name").contains("linux", ignoreCase = true))
        assumeTrue(File("/usr/bin/dbus-daemon").canExecute())
        directory = File("build/tmp/screensaver-test-${System.nanoTime()}").apply { mkdirs() }
        address = "unix:path=${directory.absolutePath}/bus"
        daemon = ProcessBuilder("dbus-daemon", "--session", "--nofork", "--address=$address", "--print-address")
            .redirectErrorStream(true)
            .start()
        daemon.inputStream.bufferedReader().readLine()
        services = DBusConnectionBuilder.forAddress(address).withShared(false).build()
    }

    @After
    fun stopBus() {
        if (!::daemon.isInitialized) return
        runCatching { services.close() }
        daemon.destroy()
        daemon.waitFor(5, TimeUnit.SECONDS)
        directory.deleteRecursively()
    }

    @Test
    fun freedesktopCookieAboveIntMaxIsHandedBackOnRelease() {
        val target = LinuxIdleInhibitTarget.FreedesktopScreenSaver
        services.exportObject(target.path, object : FreedesktopScreenSaverBus {
            override fun getObjectPath() = target.path
            override fun inhibit(application: String, reason: String): UInt32 {
                calls += listOf("Inhibit", application, reason)
                return UInt32(UInt32.MAX_VALUE)
            }
            override fun unInhibit(cookie: UInt32) {
                calls += listOf("UnInhibit", cookie.toLong())
            }
        })
        services.requestBusName(target.service)

        LinuxScreenSaverInhibitor.acquire(address, target).close()

        assertEquals(
            listOf(listOf("Inhibit", "Nuvio", "Media playback"), listOf("UnInhibit", UInt32.MAX_VALUE)),
            calls.toList(),
        )
    }

    @Test
    fun gnomeIsAskedToHoldOffIdleAndSuspendForTheWholeSession() {
        val target = LinuxIdleInhibitTarget.GnomeSessionManager
        services.exportObject(target.path, object : GnomeSessionManagerBus {
            override fun getObjectPath() = target.path
            override fun inhibit(application: String, toplevelXid: UInt32, reason: String, flags: UInt32): UInt32 {
                calls += listOf("Inhibit", application, toplevelXid.toLong(), reason, flags.toLong())
                return UInt32(7)
            }
            override fun uninhibit(cookie: UInt32) {
                calls += listOf("Uninhibit", cookie.toLong())
            }
        })
        services.requestBusName(target.service)

        LinuxScreenSaverInhibitor.acquire(address, target).close()

        assertEquals(
            listOf(listOf("Inhibit", "Nuvio", 0L, "Media playback", 12L), listOf("Uninhibit", 7L)),
            calls.toList(),
        )
    }

    @Test
    fun missingServiceFailsSoTheOtherInhibitorsCanStillBeTried() {
        assertFailsWith<Exception> {
            LinuxScreenSaverInhibitor.acquire(address, LinuxIdleInhibitTarget.GnomeSessionManager)
        }
    }
}
