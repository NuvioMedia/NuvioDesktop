package com.nuvio.app.controller

import com.nuvio.app.controller.DesktopControllerInput.AnalogScrollState
import com.nuvio.app.controller.DesktopControllerInput.ForegroundGate
import com.nuvio.app.controller.DesktopControllerInput.PadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ControllerForegroundGateTest {
    private val events = mutableListOf<ControllerEvent>()
    private val pad = PadState(dispatch = events::add)
    private val analog = AnalogScrollState(dispatch = events::add)
    private val gate = ForegroundGate()

    private fun poll(
        foreground: Boolean,
        directions: Set<ControllerDirection> = emptySet(),
        buttons: Set<XboxButton> = emptySet(),
        stickY: Float = 0f,
        // A wall-clock time, as the poller passes; right after 0 the stick reports a stop.
        now: Long = 1_000_000L,
    ) {
        if (gate.allow(foreground, pad, analog, directions, buttons)) {
            pad.update(directions, buttons, now)
            analog.update(0f, stickY, now)
        }
    }

    @Test
    fun inputReachesTheAppWhileItIsInFront() {
        poll(foreground = true, buttons = setOf(XboxButton.A))
        poll(foreground = true, directions = setOf(ControllerDirection.Up))

        assertEquals(
            listOf(
                ControllerEvent.ButtonPressed(XboxButton.A),
                ControllerEvent.Navigate(ControllerDirection.Up, isRepeat = false),
                ControllerEvent.ButtonReleased(XboxButton.A),
            ),
            events,
        )
    }

    @Test
    fun inputIsDroppedWhileAnotherAppIsInFront() {
        poll(foreground = false, buttons = setOf(XboxButton.A))
        poll(foreground = false, buttons = setOf(XboxButton.B), directions = setOf(ControllerDirection.Up))
        poll(foreground = false, stickY = 0.8f)

        assertTrue(events.isEmpty(), "unexpected events: $events")
    }

    @Test
    fun heldButtonsAreReleasedWhenTheAppLosesFocus() {
        poll(foreground = true, buttons = setOf(XboxButton.RT))
        events.clear()

        poll(foreground = false, buttons = setOf(XboxButton.RT))

        assertEquals(listOf<ControllerEvent>(ControllerEvent.ButtonReleased(XboxButton.RT)), events)
    }

    @Test
    fun aScrollInProgressStopsWhenTheAppLosesFocus() {
        poll(foreground = true, stickY = 0.8f, now = 1_000L)
        events.clear()

        poll(foreground = false, stickY = 0.8f, now = 1_010L)

        assertEquals(listOf<ControllerEvent>(ControllerEvent.AnalogScroll(0f, 0f)), events)
    }

    @Test
    fun inputHeldWhenComingBackIsIgnoredUntilReleased() {
        poll(foreground = false, buttons = setOf(XboxButton.A), directions = setOf(ControllerDirection.Down))

        poll(foreground = true, buttons = setOf(XboxButton.A), directions = setOf(ControllerDirection.Down), now = 0L)
        poll(foreground = true, buttons = setOf(XboxButton.A), directions = setOf(ControllerDirection.Down), now = 2_000L)
        assertTrue(events.isEmpty(), "held input fired after coming back: $events")

        // Letting go does not report a release for a press the app never saw.
        poll(foreground = true, now = 2_100L)
        assertTrue(events.isEmpty(), "release reported for an unseen press: $events")

        // A fresh press works normally.
        poll(foreground = true, buttons = setOf(XboxButton.A), directions = setOf(ControllerDirection.Down), now = 2_200L)
        assertEquals(
            listOf(
                ControllerEvent.Navigate(ControllerDirection.Down, isRepeat = false),
                ControllerEvent.ButtonPressed(XboxButton.A),
            ),
            events,
        )
    }

    @Test
    fun theStickIsIgnoredAfterComingBackUntilItReturnsToRest() {
        poll(foreground = false, stickY = 0.8f)

        poll(foreground = true, stickY = 0.8f, now = 0L)
        assertTrue(events.isEmpty(), "stick held from the other app scrolled: $events")

        poll(foreground = true, stickY = 0f, now = 10L)
        poll(foreground = true, stickY = 0.6f, now = 20L)
        assertEquals(listOf<ControllerEvent>(ControllerEvent.AnalogScroll(0f, 0.6f)), events)
    }

    @Test
    fun onlyTheFocusChangeIsHandledOnce() {
        poll(foreground = true, buttons = setOf(XboxButton.A))
        events.clear()

        repeat(3) { poll(foreground = false, buttons = setOf(XboxButton.A)) }

        assertEquals(listOf<ControllerEvent>(ControllerEvent.ButtonReleased(XboxButton.A)), events)
        assertFalse(gate.allow(false, pad, analog, emptySet(), emptySet()))
    }

    @Test
    fun multiPadBlockAllReleasesEveryPadAndSuppressesHeldInputsOnReturn() {
        val padTwo = PadState(dispatch = events::add)
        val pads = listOf(pad, padTwo)

        assertFalse(gate.beginForegroundTick())
        pad.update(emptySet(), setOf(XboxButton.A), now = 1_000L)
        padTwo.update(emptySet(), setOf(XboxButton.B), now = 1_000L)
        analog.update(0f, 0.7f, now = 1_000L)
        events.clear()

        // Losing focus releases every connected pad and stops the shared scroll once.
        gate.blockAll(pads, analog)
        gate.blockAll(pads, analog)
        assertEquals(
            listOf(
                ControllerEvent.ButtonReleased(XboxButton.A),
                ControllerEvent.ButtonReleased(XboxButton.B),
                ControllerEvent.AnalogScroll(0f, 0f),
            ),
            events,
        )
        events.clear()

        // Returning to foreground suppresses buttons and stick deflections still held from another app.
        assertTrue(gate.beginForegroundTick())
        assertFalse(gate.beginForegroundTick())
        pad.suppressHeld(setOf(ControllerDirection.Left), setOf(XboxButton.A))
        padTwo.suppressHeld(emptySet(), setOf(XboxButton.X))
        analog.suppressUntilCentered()

        pad.update(setOf(ControllerDirection.Left), setOf(XboxButton.A), now = 2_000L)
        padTwo.update(emptySet(), setOf(XboxButton.X), now = 2_000L)
        analog.update(0f, 0.9f, now = 2_000L)
        assertTrue(events.isEmpty(), "held inputs fired across pads on return: $events")

        // Releasing and recentering re-arms normal input.
        pad.update(emptySet(), emptySet(), now = 2_100L)
        padTwo.update(emptySet(), emptySet(), now = 2_100L)
        analog.update(0f, 0f, now = 2_100L)
        assertTrue(events.isEmpty())

        padTwo.update(emptySet(), setOf(XboxButton.X), now = 2_200L)
        analog.update(0f, 0.5f, now = 2_200L)
        assertEquals(
            listOf(
                ControllerEvent.ButtonPressed(XboxButton.X),
                ControllerEvent.AnalogScroll(0f, 0.5f),
            ),
            events,
        )
    }

    @Test
    fun linuxForegroundBlocksWhenWindowIsHiddenOrWaylandAppHoldsFocus() {
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = false,
                hasActiveAwtWindow = true,
                ownWindowXids = setOf(0x1001L),
                x11Available = true,
                inputFocusXid = 0x1001L,
                activeWindowXid = 0x1001L,
            ),
        )
        // Wayland-native foreground app (e.g. a Steam game under KDE Plasma 6) yields None or PointerRoot.
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = true,
                ownWindowXids = setOf(0x1001L),
                x11Available = true,
                inputFocusXid = 0L,
                activeWindowXid = 0x1001L,
            ),
        )
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = true,
                ownWindowXids = setOf(0x1001L),
                x11Available = true,
                inputFocusXid = 1L,
                activeWindowXid = 0x1001L,
            ),
        )
    }

    @Test
    fun linuxForegroundStaysTrueDuringEmbeddedPlayerOverlayFocusAndFalseForOtherX11Apps() {
        // Embedded WebKitGTK controls overlay holds X input focus (0x2002), while _NET_ACTIVE_WINDOW
        // still identifies our AWT top-level window (0x1001).
        assertTrue(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = false,
                ownWindowXids = setOf(0x1001L),
                x11Available = true,
                inputFocusXid = 0x2002L,
                activeWindowXid = 0x1001L,
            ),
        )
        // Another X11/XWayland window (e.g. a Proton game) is active.
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = false,
                ownWindowXids = setOf(0x1001L),
                x11Available = true,
                inputFocusXid = 0x9999L,
                activeWindowXid = 0x9999L,
            ),
        )
        // Even if AWT reports stale active state, _NET_ACTIVE_WINDOW pointing at another client wins.
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = true,
                ownWindowXids = setOf(0x1001L),
                x11Available = true,
                inputFocusXid = 0x9999L,
                activeWindowXid = 0x9999L,
            ),
        )
    }

    @Test
    fun linuxForegroundFallsBackCleanlyWhenX11OrNetActiveWindowIsUnavailable() {
        assertTrue(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = true,
                ownWindowXids = emptySet(),
                x11Available = false,
                inputFocusXid = null,
                activeWindowXid = null,
            ),
        )
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = false,
                ownWindowXids = emptySet(),
                x11Available = false,
                inputFocusXid = null,
                activeWindowXid = null,
            ),
        )
        // WM without _NET_ACTIVE_WINDOW falls back to AWT activity and own XID match.
        assertTrue(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = true,
                ownWindowXids = setOf(0x1001L),
                x11Available = true,
                inputFocusXid = 0x1001L,
                activeWindowXid = null,
            ),
        )
        assertFalse(
            DesktopControllerInput.resolveLinuxForeground(
                hasVisibleWindow = true,
                hasActiveAwtWindow = false,
                ownWindowXids = setOf(0x1001L),
                x11Available = true,
                inputFocusXid = 0x9999L,
                activeWindowXid = null,
            ),
        )
    }
}
