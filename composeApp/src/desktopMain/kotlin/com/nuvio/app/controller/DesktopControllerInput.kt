/*
 * Controller input for desktop.
 *
 * The canonical event model (XboxButton / ControllerDirection / ControllerEvent) comes from
 * NuvioDeck (https://github.com/kllakm/NuvioDeck, GPLv3); the polling backends are adapted to run
 * on this app's supported desktop platforms:
 *
 * - Windows: XInput 1.4 / 1.3 / 9.1.0 (Xbox and XInput-compatible pads).
 * - Linux / macOS: SDL2 GameController API through JNA (Xbox, DualSense, DualShock, Switch Pro).
 *
 * Both backends normalise their input into the same events and feed [ControllerManager], so the
 * spatial focus engine is platform independent.
 *
 * Both XInput and SDL2 report the pad to every process, focused or not, so input is dropped while
 * another application is in front (see [ForegroundGate]).
 */
package com.nuvio.app.controller

import co.touchlab.kermit.Logger
import com.nuvio.app.features.player.desktop.AwtNativeViewResolver
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.NativeLongByReference
import com.sun.jna.ptr.PointerByReference
import java.awt.Frame
import java.awt.Window
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

internal object DesktopControllerInput {
    private val log = Logger.withTag("ControllerInput")

    private const val POLL_INTERVAL_MS = 8L
    private const val FOREGROUND_CHECK_INTERVAL_MS = 100L
    private const val RESCAN_INTERVAL_MS = 1_000L
    private const val REPEAT_FIRST_DELAY_MS = 320L
    private const val REPEAT_INTERVAL_MS = 105L

    /**
     * Left stick -> focus direction. Two thresholds give the stick hysteresis: a direction starts
     * once the axis crosses [STICK_ENTER_DEADZONE] and only stops below [STICK_EXIT_DEADZONE], so a
     * stick resting near the threshold cannot chatter between two items.
     */
    private const val STICK_ENTER_DEADZONE = 0.50f
    private const val STICK_EXIT_DEADZONE = 0.32f
    private const val ANALOG_SCROLL_DEADZONE = 0.28f

    private val started = AtomicBoolean(false)

    @Volatile
    private var running = false

    private var worker: Thread? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
        running = true
        worker = Thread(
            {
                runCatching {
                    when (DesktopHostOs.current) {
                        DesktopHostOs.WINDOWS -> runXInputLoop()
                        DesktopHostOs.LINUX, DesktopHostOs.MACOS -> runSdlLoop()
                        else -> Unit
                    }
                }.onFailure { log.e(it) { "controller poller failed" } }
            },
            "NuvioControllerInput",
        ).apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    fun stop() {
        running = false
        worker?.interrupt()
        worker = null
        started.set(false)
    }

    // ------------------------------------------------------------------ shared state machine

    /**
     * Edge detection + auto-repeat for a single pad.
     *
     * Each connected pad keeps its own state: merging raw button/direction sets before edge
     * detection would let a held input on one pad mask the same input on another, which made a
     * second controller look dead until the first one was touched.
     */
    internal class PadState(
        private val dispatch: (ControllerEvent) -> Unit = ControllerManager::dispatchEvent,
    ) {
        private val heldDirections = HashMap<ControllerDirection, Long>()
        private val repeatAt = HashMap<ControllerDirection, Long>()
        private val heldButtons = HashSet<XboxButton>()

        // Input that was already held when the app came back to the front. It is ignored until
        // released, so a button pressed for another app does not fire here on the way back.
        private val suppressedDirections = HashSet<ControllerDirection>()
        private val suppressedButtons = HashSet<XboxButton>()

        fun update(
            directions: Set<ControllerDirection>,
            buttons: Set<XboxButton>,
            now: Long,
        ) {
            for (direction in ControllerDirection.entries) {
                val pressed = direction in directions
                if (direction in suppressedDirections) {
                    if (!pressed) suppressedDirections.remove(direction)
                    continue
                }
                val previous = heldDirections[direction]
                if (pressed) {
                    if (previous == null) {
                        heldDirections[direction] = now
                        repeatAt[direction] = now + REPEAT_FIRST_DELAY_MS
                        dispatch(ControllerEvent.Navigate(direction, isRepeat = false))
                    } else if (now >= (repeatAt[direction] ?: Long.MAX_VALUE)) {
                        repeatAt[direction] = now + REPEAT_INTERVAL_MS
                        dispatch(ControllerEvent.Navigate(direction, isRepeat = true))
                    }
                } else {
                    heldDirections.remove(direction)
                    repeatAt.remove(direction)
                }
            }

            for (button in XboxButton.entries) {
                val pressed = button in buttons
                if (button in suppressedButtons) {
                    if (!pressed) suppressedButtons.remove(button)
                    continue
                }
                if (pressed && heldButtons.add(button)) {
                    dispatch(ControllerEvent.ButtonPressed(button))
                } else if (!pressed && heldButtons.remove(button)) {
                    dispatch(ControllerEvent.ButtonReleased(button))
                }
            }
        }

        /** Releases every button the app was told is held, so nothing stays pressed, then resets. */
        fun releaseAll() {
            heldButtons.forEach { dispatch(ControllerEvent.ButtonReleased(it)) }
            reset()
        }

        /** Ignores the given held input until it is released. */
        fun suppressHeld(directions: Set<ControllerDirection>, buttons: Set<XboxButton>) {
            reset()
            suppressedDirections += directions
            suppressedButtons += buttons
        }

        fun reset() {
            heldDirections.clear()
            repeatAt.clear()
            heldButtons.clear()
            suppressedDirections.clear()
            suppressedButtons.clear()
        }

        /** Directions currently held from the previous poll, used for stick hysteresis. */
        fun activeDirections(): Set<ControllerDirection> = heldDirections.keys + suppressedDirections
    }

    /** Right-stick scrolling, shared by all pads (the strongest deflection wins). */
    internal class AnalogScrollState(
        private val dispatch: (ControllerEvent) -> Unit = ControllerManager::dispatchEvent,
    ) {
        private var lastSentAt = 0L
        private var waitForCenter = false

        fun update(analogDx: Float, analogDy: Float, now: Long) {
            val moving = abs(analogDx) > 0.01f || abs(analogDy) > 0.01f
            if (waitForCenter) {
                if (!moving) waitForCenter = false
                return
            }
            if (moving) {
                dispatch(ControllerEvent.AnalogScroll(analogDx, analogDy))
                lastSentAt = now
            } else if (now - lastSentAt < 120L) {
                dispatch(ControllerEvent.AnalogScroll(0f, 0f))
            }
        }

        /** Ends a scroll in progress. */
        fun stop() {
            if (lastSentAt != 0L) dispatch(ControllerEvent.AnalogScroll(0f, 0f))
            lastSentAt = 0L
        }

        /** Ignores the stick until it has been back at rest once. */
        fun suppressUntilCentered() {
            waitForCenter = true
        }
    }

    /**
     * Keeps a pad from driving the app while another application is in front, where a game would
     * otherwise also pause, seek or close the player.
     */
    internal class ForegroundGate {
        private var inForeground = true

        fun pauseIfDisabled(pads: Collection<PadState>, analog: AnalogScrollState): Boolean {
            if (controllerInputEnabled) return false
            onBackground(pads, analog)
            if (ControllerManager.isControllerActive.value) ControllerManager.forceDeactivateController()
            return true
        }

        /** Returns whether this poll's input should reach the app. */
        fun allow(
            foreground: Boolean,
            pad: PadState,
            analog: AnalogScrollState,
            directions: Set<ControllerDirection>,
            buttons: Set<XboxButton>,
        ): Boolean {
            if (!foreground) {
                if (inForeground) {
                    pad.releaseAll()
                    analog.stop()
                    inForeground = false
                }
                return false
            }
            if (!inForeground) {
                pad.suppressHeld(directions, buttons)
                analog.suppressUntilCentered()
                inForeground = true
            }
            return true
        }

        /**
         * Transitions the gate into the background, releasing held buttons across every connected
         * pad and stopping right-stick scroll once.
         */
        fun onBackground(pads: Collection<PadState>, analog: AnalogScrollState) {
            if (!inForeground) return
            pads.forEach { it.releaseAll() }
            analog.stop()
            inForeground = false
        }

        /**
         * Transitions the gate back into the foreground. Returns true on the transition tick so
         * each connected pad can suppress inputs that were already held for another app.
         */
        fun onForeground(analog: AnalogScrollState): Boolean {
            if (inForeground) return false
            analog.suppressUntilCentered()
            inForeground = true
            return true
        }
    }

    private fun directionsFromAxes(
        x: Float,
        y: Float,
        active: Set<ControllerDirection> = emptySet(),
    ): Set<ControllerDirection> {
        val result = HashSet<ControllerDirection>(2)
        // Held axes get the lower release threshold so the direction does not flicker at the edge.
        val thresholdX = if (ControllerDirection.Left in active || ControllerDirection.Right in active) {
            STICK_EXIT_DEADZONE
        } else {
            STICK_ENTER_DEADZONE
        }
        val thresholdY = if (ControllerDirection.Up in active || ControllerDirection.Down in active) {
            STICK_EXIT_DEADZONE
        } else {
            STICK_ENTER_DEADZONE
        }
        if (y <= -thresholdY) result += ControllerDirection.Up
        if (y >= thresholdY) result += ControllerDirection.Down
        if (x <= -thresholdX) result += ControllerDirection.Left
        if (x >= thresholdX) result += ControllerDirection.Right
        return result
    }

    private fun sleepQuietly() {
        try {
            Thread.sleep(POLL_INTERVAL_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    // ------------------------------------------------------------------ Windows: XInput

    @Structure.FieldOrder(
        "wButtons",
        "bLeftTrigger",
        "bRightTrigger",
        "sThumbLX",
        "sThumbLY",
        "sThumbRX",
        "sThumbRY",
    )
    class XInputGamepad : Structure() {
        @JvmField var wButtons: Short = 0
        @JvmField var bLeftTrigger: Byte = 0
        @JvmField var bRightTrigger: Byte = 0
        @JvmField var sThumbLX: Short = 0
        @JvmField var sThumbLY: Short = 0
        @JvmField var sThumbRX: Short = 0
        @JvmField var sThumbRY: Short = 0
    }

    @Structure.FieldOrder("dwPacketNumber", "gamepad")
    class XInputState : Structure() {
        @JvmField var dwPacketNumber: Int = 0
        @JvmField var gamepad: XInputGamepad = XInputGamepad()
    }

    interface XInputLibrary : Library {
        fun XInputGetState(dwUserIndex: Int, state: XInputState): Int
    }

    interface User32Library : Library {
        fun GetForegroundWindow(): Pointer?
        fun GetWindowThreadProcessId(hWnd: Pointer, lpdwProcessId: IntByReference): Int
        fun IsIconic(hWnd: Pointer): Boolean
    }

    private val user32: User32Library? by lazy {
        runCatching { Native.load("user32", User32Library::class.java) }
            .onFailure { log.w(it) { "user32 not available - controller input is not limited to the foreground" } }
            .getOrNull()
    }

    private val currentProcessId = ProcessHandle.current().pid()

    /**
     * True when the window in front belongs to this process (the app window, or the player that is
     * embedded in it as a child window) and is not minimised: minimising can leave the app's window
     * as the foreground window until something else is activated. Without user32 the input is never
     * dropped.
     */
    private fun isAppInForeground(): Boolean {
        val library = user32 ?: return true
        val window = runCatching { library.GetForegroundWindow() }.getOrNull() ?: return false
        val processId = IntByReference()
        val thread = runCatching { library.GetWindowThreadProcessId(window, processId) }.getOrDefault(0)
        if (thread == 0) return true
        if (processId.value.toLong() != currentProcessId) return false
        return !runCatching { library.IsIconic(window) }.getOrDefault(false)
    }

    private const val ERROR_DEVICE_NOT_CONNECTED = 1167
    private const val USER_INDEXES = 4

    private const val DPAD_UP = 0x0001
    private const val DPAD_DOWN = 0x0002
    private const val DPAD_LEFT = 0x0004
    private const val DPAD_RIGHT = 0x0008
    private const val BUTTON_START = 0x0010
    private const val BUTTON_BACK = 0x0020
    private const val BUTTON_LEFT_THUMB = 0x0040
    private const val BUTTON_RIGHT_THUMB = 0x0080
    private const val BUTTON_LB = 0x0100
    private const val BUTTON_RB = 0x0200
    private const val BUTTON_A = 0x1000
    private const val BUTTON_B = 0x2000
    private const val BUTTON_X = 0x4000
    private const val BUTTON_Y = 0x8000

    private fun loadXInput(): XInputLibrary? {
        for (name in listOf("xinput1_4", "xinput1_3", "xinput9_1_0")) {
            runCatching { Native.load(name, XInputLibrary::class.java) }
                .onSuccess {
                    log.i { "XInput loaded ($name)" }
                    return it
                }
        }
        log.w { "no XInput DLL found - controller disabled" }
        return null
    }

    private fun runXInputLoop() {
        val xinput = loadXInput() ?: return
        val state = XInputState()
        val input = PadState()
        val pads = listOf(input)
        val analog = AnalogScrollState()
        val gate = ForegroundGate()
        var connectedIndex = -1
        var rescanAt = 0L

        while (running && !Thread.currentThread().isInterrupted) {
            if (gate.pauseIfDisabled(pads, analog)) {
                Thread.sleep(FOREGROUND_CHECK_INTERVAL_MS)
                continue
            }
            val now = System.currentTimeMillis()

            if (connectedIndex == -1) {
                if (now < rescanAt) {
                    runCatching { Thread.sleep((rescanAt - now).coerceIn(1L, RESCAN_INTERVAL_MS)) }
                    continue
                }
                rescanAt = now + RESCAN_INTERVAL_MS
                connectedIndex = (0 until USER_INDEXES).firstOrNull {
                    runCatching { xinput.XInputGetState(it, state) }.getOrDefault(1) == 0
                } ?: -1
                if (connectedIndex == -1) continue
                input.reset()
                ControllerManager.updateConnectedCount(1)
                log.i { "controller connected (xinput $connectedIndex)" }
            }

            val rc = runCatching { xinput.XInputGetState(connectedIndex, state) }
                .getOrDefault(ERROR_DEVICE_NOT_CONNECTED)
            if (rc != 0) {
                if (rc == ERROR_DEVICE_NOT_CONNECTED) {
                    log.i { "controller disconnected" }
                    input.releaseAll()
                    analog.stop()
                    ControllerManager.updateConnectedCount(0)
                    connectedIndex = -1
                }
                sleepQuietly()
                continue
            }

            val pad = state.gamepad
            val buttonsMask = pad.wButtons.toInt() and 0xFFFF
            val thumbLx = pad.sThumbLX / 32768f
            val thumbLy = pad.sThumbLY / 32768f
            val thumbRx = pad.sThumbRX / 32768f
            val thumbRy = pad.sThumbRY / 32768f
            val lt = (pad.bLeftTrigger.toInt() and 0xFF) / 255f
            val rt = (pad.bRightTrigger.toInt() and 0xFF) / 255f

            val directions = HashSet(directionsFromAxes(thumbLx, -thumbLy, input.activeDirections()))
            if (buttonsMask and DPAD_UP != 0) directions += ControllerDirection.Up
            if (buttonsMask and DPAD_DOWN != 0) directions += ControllerDirection.Down
            if (buttonsMask and DPAD_LEFT != 0) directions += ControllerDirection.Left
            if (buttonsMask and DPAD_RIGHT != 0) directions += ControllerDirection.Right

            val buttons = HashSet<XboxButton>()
            if (buttonsMask and BUTTON_A != 0) buttons += XboxButton.A
            if (buttonsMask and BUTTON_B != 0) buttons += XboxButton.B
            if (buttonsMask and BUTTON_X != 0) buttons += XboxButton.X
            if (buttonsMask and BUTTON_Y != 0) buttons += XboxButton.Y
            if (buttonsMask and BUTTON_LB != 0) buttons += XboxButton.LB
            if (buttonsMask and BUTTON_RB != 0) buttons += XboxButton.RB
            if (buttonsMask and BUTTON_START != 0) buttons += XboxButton.Menu
            if (buttonsMask and BUTTON_BACK != 0) buttons += XboxButton.View
            if (buttonsMask and BUTTON_LEFT_THUMB != 0) buttons += XboxButton.LS
            if (buttonsMask and BUTTON_RIGHT_THUMB != 0) buttons += XboxButton.RS
            if (lt >= 0.55f) buttons += XboxButton.LT
            if (rt >= 0.55f) buttons += XboxButton.RT

            // Right stick drives smooth scrolling.
            val ax = thumbRx.takeIf { abs(it) >= ANALOG_SCROLL_DEADZONE } ?: 0f
            val ay = thumbRy.takeIf { abs(it) >= ANALOG_SCROLL_DEADZONE } ?: 0f

            if (gate.allow(isAppInForeground(), input, analog, directions, buttons)) {
                input.update(directions, buttons, now)
                analog.update(ax, -ay, now)
            }
            Thread.sleep(POLL_INTERVAL_MS.coerceAtLeast(1L))
        }
    }

    // ------------------------------------------------------------------ Linux/macOS: SDL2

    interface X11Library : Library {
        fun XOpenDisplay(displayName: String?): Pointer?
        fun XCloseDisplay(display: Pointer): Int
        fun XDefaultRootWindow(display: Pointer): NativeLong
        fun XInternAtom(display: Pointer, atomName: String, onlyIfExists: Int): NativeLong
        fun XGetInputFocus(
            display: Pointer,
            focusReturn: NativeLongByReference,
            revertToReturn: IntByReference,
        ): Int
        fun XGetWindowProperty(
            display: Pointer,
            window: NativeLong,
            property: NativeLong,
            longOffset: NativeLong,
            longLength: NativeLong,
            delete: Int,
            reqType: NativeLong,
            actualTypeReturn: NativeLongByReference,
            actualFormatReturn: IntByReference,
            nitemsReturn: NativeLongByReference,
            bytesAfterReturn: NativeLongByReference,
            propReturn: PointerByReference,
        ): Int
        fun XFree(data: Pointer): Int
    }

    private const val X11_NONE = 0L
    private const val X11_POINTER_ROOT = 1L
    private const val X11_XA_WINDOW = 33L

    internal data class X11FocusSnapshot(
        val inputFocusXid: Long,
        val activeWindowXid: Long?,
    )

    /**
     * Dedicated X11 connection for the controller polling thread so focus queries never touch
     * AWT/GTK Xlib state and never query foreign window XIDs (avoiding BadWindow races).
     */
    internal class LinuxX11ForegroundProbe private constructor(
        private val x11: X11Library,
        private val display: Pointer,
        private val rootWindow: NativeLong,
        private val netActiveWindowAtom: NativeLong,
    ) : AutoCloseable {
        fun query(): X11FocusSnapshot? = runCatching {
            val focusRef = NativeLongByReference()
            val revertRef = IntByReference()
            x11.XGetInputFocus(display, focusRef, revertRef)
            val inputFocusXid = focusRef.value.toLong()

            val activeWindowXid = if (netActiveWindowAtom.toLong() != X11_NONE) {
                readActiveWindowXid()
            } else {
                null
            }
            X11FocusSnapshot(
                inputFocusXid = inputFocusXid,
                activeWindowXid = activeWindowXid,
            )
        }.getOrNull()

        private fun readActiveWindowXid(): Long? {
            val actualType = NativeLongByReference()
            val actualFormat = IntByReference()
            val nitems = NativeLongByReference()
            val bytesAfter = NativeLongByReference()
            val prop = PointerByReference()
            val status = x11.XGetWindowProperty(
                display,
                rootWindow,
                netActiveWindowAtom,
                NativeLong(0L),
                NativeLong(1L),
                0,
                NativeLong(X11_XA_WINDOW),
                actualType,
                actualFormat,
                nitems,
                bytesAfter,
                prop,
            )
            val data = prop.value
            try {
                if (status != 0 || data == null || actualFormat.value != 32 || nitems.value.toLong() < 1L) {
                    return null
                }
                return data.getNativeLong(0).toLong()
            } finally {
                if (data != null) {
                    runCatching { x11.XFree(data) }
                }
            }
        }

        override fun close() {
            runCatching { x11.XCloseDisplay(display) }
        }

        companion object {
            fun open(): LinuxX11ForegroundProbe? {
                val x11 = loadX11() ?: return null
                val display = runCatching { x11.XOpenDisplay(null) }.getOrNull()
                if (display == null) {
                    log.w { "XOpenDisplay failed - falling back to AWT focus detection" }
                    return null
                }
                return runCatching {
                    val root = x11.XDefaultRootWindow(display)
                    val atom = x11.XInternAtom(display, "_NET_ACTIVE_WINDOW", 1)
                    LinuxX11ForegroundProbe(x11, display, root, atom)
                }.onFailure {
                    runCatching { x11.XCloseDisplay(display) }
                }.getOrNull()
            }

            private fun loadX11(): X11Library? {
                for (name in listOf("X11", "libX11.so.6")) {
                    runCatching { Native.load(name, X11Library::class.java) }
                        .onSuccess { return it }
                }
                log.w { "libX11 not found - falling back to AWT focus detection" }
                return null
            }
        }
    }

    /**
     * Resolves whether Nuvio is in the foreground on Linux (native X11 or XWayland).
     *
     * Uses both [inputFocusXid] (`XGetInputFocus`) and [activeWindowXid] (`_NET_ACTIVE_WINDOW`):
     * - Under XWayland, focusing a Wayland-native app drops `XGetInputFocus` to `None` (or a
     *   compositor placeholder window outside [nuvioWindowXids]).
     * - Focus-follows-mouse WMs and gamescope can report `PointerRoot` while Nuvio is active; in
     *   that case we require [awtActive] (and a matching `_NET_ACTIVE_WINDOW` when available) so
     *   they keep working without leaking input on stale `_NET_ACTIVE_WINDOW`.
     * - During embedded Linux video playback, the reparented WebKitGTK controls overlay holds
     *   `XGetInputFocus` (so `awtActive` may be false), while `_NET_ACTIVE_WINDOW` stays on Nuvio's
     *   top-level AWT window XID.
     */
    internal fun resolveLinuxForeground(
        hasVisibleWindow: Boolean,
        awtActive: Boolean,
        nuvioWindowXids: Set<Long>,
        x11Available: Boolean,
        inputFocusXid: Long?,
        activeWindowXid: Long?,
    ): Boolean {
        if (!hasVisibleWindow) return false
        if (!x11Available) return awtActive
        if (inputFocusXid == null || inputFocusXid == X11_NONE) return false
        if (inputFocusXid == X11_POINTER_ROOT) {
            if (!awtActive) return false
            if (activeWindowXid != null) {
                if (activeWindowXid == X11_NONE) return false
                if (nuvioWindowXids.isNotEmpty()) return activeWindowXid in nuvioWindowXids
            }
            return true
        }
        if (activeWindowXid != null) {
            if (activeWindowXid == X11_NONE) return false
            if (nuvioWindowXids.isNotEmpty()) return activeWindowXid in nuvioWindowXids
            return awtActive
        }
        if (nuvioWindowXids.isNotEmpty() && inputFocusXid in nuvioWindowXids) return true
        return awtActive
    }

    private fun isSdlAppInForeground(
        linuxProbe: LinuxX11ForegroundProbe?,
        windowXidCache: IdentityHashMap<Window, Long>,
    ): Boolean {
        val visibleWindows = Window.getWindows().filter { window ->
            window.isShowing && (window !is Frame || (window.extendedState and Frame.ICONIFIED) == 0)
        }
        if (visibleWindows.isEmpty()) {
            windowXidCache.clear()
            return false
        }
        val awtActive = visibleWindows.any { it.isActive }
        if (DesktopHostOs.current != DesktopHostOs.LINUX) return awtActive

        // Prune hidden/disposed windows so recreated AWT peers resolve fresh XIDs,
        // while avoiding repeated reflection lookups for already-seen visible windows.
        windowXidCache.keys.retainAll(visibleWindows.toSet())
        val nuvioXids = HashSet<Long>(visibleWindows.size)
        for (window in visibleWindows) {
            if (!window.isDisplayable) {
                windowXidCache.remove(window)
                continue
            }
            val cached = windowXidCache[window]
            if (cached != null) {
                nuvioXids += cached
                continue
            }
            val resolved = runCatching { AwtNativeViewResolver.resolveNativeViewPointer(window) }
                .getOrNull()
                ?.takeIf { it != 0L }
            if (resolved != null) {
                windowXidCache[window] = resolved
                nuvioXids += resolved
            }
        }
        val snapshot = linuxProbe?.query()
        return resolveLinuxForeground(
            hasVisibleWindow = true,
            awtActive = awtActive,
            nuvioWindowXids = nuvioXids,
            x11Available = snapshot != null,
            inputFocusXid = snapshot?.inputFocusXid,
            activeWindowXid = snapshot?.activeWindowXid,
        )
    }

    interface Sdl2Library : Library {
        fun SDL_Init(flags: Int): Int
        fun SDL_QuitSubSystem(flags: Int)
        fun SDL_PumpEvents()
        fun SDL_NumJoysticks(): Int
        fun SDL_IsGameController(index: Int): Int
        fun SDL_JoystickGetDeviceInstanceID(index: Int): Int
        fun SDL_GameControllerOpen(index: Int): Pointer?
        fun SDL_GameControllerClose(controller: Pointer)
        fun SDL_GameControllerGetAttached(controller: Pointer): Int
        fun SDL_GameControllerUpdate()
        fun SDL_GameControllerGetButton(controller: Pointer, button: Int): Int
        fun SDL_GameControllerGetAxis(controller: Pointer, axis: Int): Short
        fun SDL_GameControllerName(controller: Pointer): String?
    }

    private const val SDL_INIT_JOYSTICK = 0x00000200
    private const val SDL_INIT_GAMECONTROLLER = 0x00002000

    private const val SDL_CONTROLLER_BUTTON_A = 0
    private const val SDL_CONTROLLER_BUTTON_B = 1
    private const val SDL_CONTROLLER_BUTTON_X = 2
    private const val SDL_CONTROLLER_BUTTON_Y = 3
    private const val SDL_CONTROLLER_BUTTON_BACK = 4
    private const val SDL_CONTROLLER_BUTTON_START = 6
    private const val SDL_CONTROLLER_BUTTON_LEFTSTICK = 7
    private const val SDL_CONTROLLER_BUTTON_RIGHTSTICK = 8
    private const val SDL_CONTROLLER_BUTTON_LEFTSHOULDER = 9
    private const val SDL_CONTROLLER_BUTTON_RIGHTSHOULDER = 10
    private const val SDL_CONTROLLER_BUTTON_DPAD_UP = 11
    private const val SDL_CONTROLLER_BUTTON_DPAD_DOWN = 12
    private const val SDL_CONTROLLER_BUTTON_DPAD_LEFT = 13
    private const val SDL_CONTROLLER_BUTTON_DPAD_RIGHT = 14

    private const val SDL_CONTROLLER_AXIS_LEFTX = 0
    private const val SDL_CONTROLLER_AXIS_LEFTY = 1
    private const val SDL_CONTROLLER_AXIS_RIGHTX = 2
    private const val SDL_CONTROLLER_AXIS_RIGHTY = 3
    private const val SDL_CONTROLLER_AXIS_TRIGGERLEFT = 4
    private const val SDL_CONTROLLER_AXIS_TRIGGERRIGHT = 5

    /** SDL reports triggers as 0 (released) to 32767 (fully pulled), unlike the signed stick axes. */
    internal fun sdlTriggerPull(axisValue: Short): Float = axisValue / 32767f

    private fun loadSdl2(): Sdl2Library? {
        val candidates = listOf(
            "SDL2",
            "SDL2-2.0.so.0",
            "libSDL2-2.0.so.0",
            "libSDL2.so",
            "SDL2.dll",
            "libSDL2.dylib",
        )
        for (name in candidates) {
            runCatching { Native.load(name, Sdl2Library::class.java) }
                .onSuccess {
                    log.i { "SDL2 loaded ($name)" }
                    return it
                }
        }
        log.w { "SDL2 not found - controller disabled" }
        return null
    }

    private fun runSdlLoop() {
        val sdl = loadSdl2() ?: return
        if (sdl.SDL_Init(SDL_INIT_JOYSTICK or SDL_INIT_GAMECONTROLLER) != 0) {
            log.w { "SDL_Init failed - controller disabled" }
            return
        }

        // Every attached pad is polled with its own edge-detection state, so an Xbox pad and a
        // DualSense can be connected at the same time without one masking the other's inputs.
        val controllers = LinkedHashMap<Int, Pointer>()
        val padStates = HashMap<Int, PadState>()
        val analog = AnalogScrollState()
        val gate = ForegroundGate()
        val linuxProbe = if (DesktopHostOs.current == DesktopHostOs.LINUX) {
            LinuxX11ForegroundProbe.open()
        } else {
            null
        }
        val windowXidCache = IdentityHashMap<Window, Long>()
        var lastScan = 0L
        var lastForegroundCheckAt = 0L
        var appInForeground = true

        try {
            while (running && !Thread.currentThread().isInterrupted) {
                if (gate.pauseIfDisabled(padStates.values, analog)) {
                    Thread.sleep(FOREGROUND_CHECK_INTERVAL_MS)
                    continue
                }
                val now = System.currentTimeMillis()

                // Pump the SDL queue so hotplug (a second pad connecting after launch) is detected
                // without waiting for input on an already-open controller.
                runCatching { sdl.SDL_PumpEvents() }

                val detached = controllers.entries.filter { (_, pad) ->
                    runCatching { sdl.SDL_GameControllerGetAttached(pad) }.getOrDefault(0) == 0
                }
                if (detached.isNotEmpty()) {
                    detached.forEach { (instanceId, pad) ->
                        runCatching { sdl.SDL_GameControllerClose(pad) }
                        controllers.remove(instanceId)
                        padStates.remove(instanceId)?.releaseAll()
                        log.i { "controller disconnected (instance $instanceId)" }
                    }
                    if (controllers.isEmpty()) analog.stop()
                    ControllerManager.updateConnectedCount(controllers.size)
                }

                if (now - lastScan >= RESCAN_INTERVAL_MS) {
                    lastScan = now
                    sdl.SDL_GameControllerUpdate()
                    val count = sdl.SDL_NumJoysticks()
                    for (index in 0 until max(0, count)) {
                        if (sdl.SDL_IsGameController(index) == 0) continue
                        // Key pads by their stable instance id so re-indexing (a pad disconnecting
                        // and the list shifting) never opens a duplicate handle for the same pad.
                        val instanceId = runCatching { sdl.SDL_JoystickGetDeviceInstanceID(index) }
                            .getOrDefault(-1)
                        val key = if (instanceId >= 0) instanceId else index
                        if (controllers.containsKey(key)) continue
                        val opened = runCatching { sdl.SDL_GameControllerOpen(index) }.getOrNull() ?: continue
                        controllers[key] = opened
                        ControllerManager.updateConnectedCount(controllers.size)
                        padStates[key] = PadState()
                        val name = runCatching { sdl.SDL_GameControllerName(opened) }.getOrNull()
                        log.i { "controller connected (instance $key): ${name ?: "unknown"}" }
                    }
                }

                if (lastForegroundCheckAt == 0L || now - lastForegroundCheckAt >= FOREGROUND_CHECK_INTERVAL_MS) {
                    lastForegroundCheckAt = now
                    appInForeground = isSdlAppInForeground(linuxProbe, windowXidCache)
                }

                if (!appInForeground) {
                    gate.onBackground(padStates.values, analog)
                } else {
                    val returning = gate.onForeground(analog)
                    if (controllers.isNotEmpty()) {
                        sdl.SDL_GameControllerUpdate()

                        var ax = 0f
                        var ay = 0f

                        controllers.forEach { (instanceId, pad) ->
                            val padState = padStates.getOrPut(instanceId) { PadState() }
                            val directions = HashSet<ControllerDirection>()
                            val buttons = HashSet<XboxButton>()

                            fun pressed(button: Int) = sdl.SDL_GameControllerGetButton(pad, button) != 0
                            fun axis(value: Int) = sdl.SDL_GameControllerGetAxis(pad, value) / 32768f
                            fun trigger(value: Int) =
                                sdlTriggerPull(sdl.SDL_GameControllerGetAxis(pad, value))

                            directions += directionsFromAxes(
                                axis(SDL_CONTROLLER_AXIS_LEFTX),
                                axis(SDL_CONTROLLER_AXIS_LEFTY),
                                padState.activeDirections(),
                            )
                            if (pressed(SDL_CONTROLLER_BUTTON_DPAD_UP)) directions += ControllerDirection.Up
                            if (pressed(SDL_CONTROLLER_BUTTON_DPAD_DOWN)) directions += ControllerDirection.Down
                            if (pressed(SDL_CONTROLLER_BUTTON_DPAD_LEFT)) directions += ControllerDirection.Left
                            if (pressed(SDL_CONTROLLER_BUTTON_DPAD_RIGHT)) directions += ControllerDirection.Right

                            if (pressed(SDL_CONTROLLER_BUTTON_A)) buttons += XboxButton.A
                            if (pressed(SDL_CONTROLLER_BUTTON_B)) buttons += XboxButton.B
                            if (pressed(SDL_CONTROLLER_BUTTON_X)) buttons += XboxButton.X
                            if (pressed(SDL_CONTROLLER_BUTTON_Y)) buttons += XboxButton.Y
                            if (pressed(SDL_CONTROLLER_BUTTON_LEFTSHOULDER)) buttons += XboxButton.LB
                            if (pressed(SDL_CONTROLLER_BUTTON_RIGHTSHOULDER)) buttons += XboxButton.RB
                            if (pressed(SDL_CONTROLLER_BUTTON_START)) buttons += XboxButton.Menu
                            if (pressed(SDL_CONTROLLER_BUTTON_BACK)) buttons += XboxButton.View
                            if (pressed(SDL_CONTROLLER_BUTTON_LEFTSTICK)) buttons += XboxButton.LS
                            if (pressed(SDL_CONTROLLER_BUTTON_RIGHTSTICK)) buttons += XboxButton.RS
                            if (trigger(SDL_CONTROLLER_AXIS_TRIGGERLEFT) >= 0.55f) buttons += XboxButton.LT
                            if (trigger(SDL_CONTROLLER_AXIS_TRIGGERRIGHT) >= 0.55f) buttons += XboxButton.RT

                            if (returning) {
                                padState.suppressHeld(directions, buttons)
                            }
                            padState.update(directions, buttons, now)

                            val padAx = axis(SDL_CONTROLLER_AXIS_RIGHTX)
                            val padAy = axis(SDL_CONTROLLER_AXIS_RIGHTY)
                            if (abs(padAx) > abs(ax)) ax = padAx
                            if (abs(padAy) > abs(ay)) ay = padAy
                        }

                        analog.update(
                            ax.takeIf { abs(it) >= ANALOG_SCROLL_DEADZONE } ?: 0f,
                            ay.takeIf { abs(it) >= ANALOG_SCROLL_DEADZONE } ?: 0f,
                            now,
                        )
                    }
                }

                val sleepMs = if (controllers.isEmpty()) 250L else POLL_INTERVAL_MS.coerceAtLeast(1L)
                Thread.sleep(sleepMs)
            }
        } finally {
            runCatching { linuxProbe?.close() }
            controllers.values.forEach { runCatching { sdl.SDL_GameControllerClose(it) } }
            runCatching { sdl.SDL_QuitSubSystem(SDL_INIT_JOYSTICK or SDL_INIT_GAMECONTROLLER) }
        }
    }
}
