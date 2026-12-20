package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LinuxDesktopIdleInhibitorsTest {
    @Test
    fun gnomeOnlySessionStillHoldsAnInhibitor() {
        // Ubuntu GNOME without an org.freedesktop.ScreenSaver provider: the case that used to lock.
        val events = mutableListOf<String>()
        val held = acquireDesktopIdleInhibitors { target ->
            if (target == LinuxIdleInhibitTarget.FreedesktopScreenSaver) error("ServiceUnknown")
            events += "acquire $target"
            AutoCloseable { events += "release $target" }
        }
        assertEquals(listOf("acquire GnomeSessionManager"), events)
        held.close()
        assertEquals(listOf("acquire GnomeSessionManager", "release GnomeSessionManager"), events)
    }

    @Test
    fun holdsEveryAvailableInhibitorAndReleasesAllOfThem() {
        val active = mutableSetOf<LinuxIdleInhibitTarget>()
        val held = acquireDesktopIdleInhibitors { target ->
            active += target
            AutoCloseable { active -= target }
        }
        assertEquals(LinuxIdleInhibitTarget.entries.toSet(), active)
        held.close()
        assertEquals(emptySet(), active)
    }

    @Test
    fun oneFailingReleaseDoesNotLeakTheOther() {
        val active = mutableSetOf<LinuxIdleInhibitTarget>()
        val held = acquireDesktopIdleInhibitors { target ->
            active += target
            AutoCloseable {
                active -= target
                if (target == LinuxIdleInhibitTarget.GnomeSessionManager) error("Uninhibit timed out")
            }
        }
        assertFailsWith<IllegalStateException> { held.close() }
        assertEquals(emptySet(), active)
    }

    @Test
    fun failsWhenNoDesktopServiceIsAvailableSoTheFailureIsLogged() {
        val failure = assertFailsWith<IllegalStateException> {
            acquireDesktopIdleInhibitors { error("ServiceUnknown") }
        }
        assertEquals(LinuxIdleInhibitTarget.entries.size, failure.suppressed.size)
    }
}
