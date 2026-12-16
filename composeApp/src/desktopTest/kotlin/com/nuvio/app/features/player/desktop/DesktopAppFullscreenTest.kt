package com.nuvio.app.features.player.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopAppFullscreenTest {
    @Test
    fun linuxReleasesDeviceFullscreenBeforeRestoringMaximizedPlacement() {
        val state = WindowState(placement = WindowPlacement.Maximized, width = 900.dp)
        val controller = DesktopAppFullscreenController()
        val transitions = mutableListOf<Boolean>()
        controller.toggleLinuxFullscreen(state, deviceFullscreen = false) { transitions += it }
        assertEquals(WindowPlacement.Fullscreen, state.placement)
        controller.toggleLinuxFullscreen(state, deviceFullscreen = true) {
            transitions += it
            state.placement = WindowPlacement.Floating
        }
        assertEquals(listOf(true, false), transitions)
        assertEquals(WindowPlacement.Maximized, state.placement)
    }

    @Test
    fun linuxExitsNativeFullscreenWhenComposeAlreadyReportsFloating() {
        val state = WindowState(placement = WindowPlacement.Floating, width = 900.dp)
        val transitions = mutableListOf<Boolean>()
        DesktopAppFullscreenController().toggleLinuxFullscreen(state, deviceFullscreen = true) { transitions += it }
        assertEquals(listOf(false), transitions)
        assertEquals(WindowPlacement.Floating, state.placement)
    }

    @Test
    fun linuxExitsRestoredFullscreenToThePreviousWindowMode() {
        val state = WindowState(placement = WindowPlacement.Fullscreen, width = 900.dp)
        val controller = DesktopAppFullscreenController(WindowPlacement.Maximized)
        controller.toggleLinuxFullscreen(state, deviceFullscreen = false) { error("Another window owns the device") }
        assertEquals(WindowPlacement.Maximized, state.placement)
    }

    @Test
    fun `native fullscreen exit lets the window listener restore placement`() {
        val updates = mutableListOf<String>()

        applyMacosComposeFullscreenExit(
            restorePlacement = WindowPlacement.Maximized,
            requestNativeFullscreenExit = {
                updates += "native"
                true
            },
            clearComposeFullscreen = { updates += "compose" },
            setStatePlacement = { updates += "state:$it" },
        )

        assertEquals(listOf("native"), updates)
    }

    @Test
    fun `compose fallback clears fullscreen before restoring maximized placement`() {
        val updates = mutableListOf<Pair<String, WindowPlacement>>()

        applyMacosComposeFullscreenExit(
            restorePlacement = WindowPlacement.Maximized,
            requestNativeFullscreenExit = { false },
            clearComposeFullscreen = { updates += "compose" to WindowPlacement.Floating },
            setStatePlacement = { updates += "state" to it },
        )

        assertEquals(
            listOf(
                "compose" to WindowPlacement.Floating,
                "state" to WindowPlacement.Maximized,
            ),
            updates,
        )
    }

    @Test
    fun `fullscreen cannot be restored as its own exit placement`() {
        val updates = mutableListOf<Pair<String, WindowPlacement>>()

        applyMacosComposeFullscreenExit(
            restorePlacement = WindowPlacement.Fullscreen,
            requestNativeFullscreenExit = { false },
            clearComposeFullscreen = { updates += "compose" to WindowPlacement.Floating },
            setStatePlacement = { updates += "state" to it },
        )

        assertEquals(
            listOf(
                "compose" to WindowPlacement.Floating,
                "state" to WindowPlacement.Floating,
            ),
            updates,
        )
    }
}
