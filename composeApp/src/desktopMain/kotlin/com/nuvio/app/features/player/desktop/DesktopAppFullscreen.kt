package com.nuvio.app.features.player.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import co.touchlab.kermit.Logger
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.KeyEvent
import javax.swing.SwingUtilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private object DesktopAppFullscreen {
    private var toggleHandler: ((Window?) -> Unit)? = null
    private var fullscreenStateProvider: ((Window?) -> Boolean)? = null
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun setToggleHandler(
        handler: ((Window?) -> Unit)?,
        isFullscreen: (Window?) -> Boolean,
    ): () -> Unit {
        toggleHandler = handler
        fullscreenStateProvider = isFullscreen
        notifyChanged()
        return {
            if (toggleHandler === handler) {
                toggleHandler = null
                fullscreenStateProvider = null
                notifyChanged()
            }
        }
    }

    fun toggle(window: Window? = null) {
        val handler = toggleHandler ?: return
        if (SwingUtilities.isEventDispatchThread()) {
            handler(window)
            notifyChanged()
        } else {
            SwingUtilities.invokeLater {
                handler(window)
                notifyChanged()
            }
        }
    }

    fun isFullscreen(window: Window? = null): Boolean =
        fullscreenStateProvider?.invoke(window) == true

    private fun notifyChanged() {
        _changes.value += 1
    }
}

internal fun registerDesktopAppFullscreenToggle(
    handler: (Window?) -> Unit,
    isFullscreen: (Window?) -> Boolean,
): () -> Unit =
    DesktopAppFullscreen.setToggleHandler(handler, isFullscreen)

internal fun toggleDesktopAppFullscreen(window: Window? = null) {
    DesktopAppFullscreen.toggle(window)
}

internal fun isDesktopAppFullscreen(window: Window? = null): Boolean =
    DesktopAppFullscreen.isFullscreen(window)

internal val desktopFullscreenChanges: StateFlow<Int>
    get() = DesktopAppFullscreen.changes

internal class DesktopAppFullscreenController(
    private var restoreWindowPlacement: WindowPlacement = WindowPlacement.Floating,
) {
    private val log = Logger.withTag("DesktopAppFullscreen")
    private var windowsFullscreenState by mutableStateOf<WindowsFullscreenState?>(null)

    fun toggle(window: Window, windowState: WindowState) {
        when (DesktopHostOs.current) {
            DesktopHostOs.WINDOWS -> toggleWindowsFullscreen(window, windowState)
            DesktopHostOs.LINUX -> {
                val device = window.graphicsConfiguration?.device
                toggleLinuxFullscreen(windowState, device?.fullScreenWindow === window) { fullscreen ->
                    device?.fullScreenWindow = if (fullscreen) window else null
                }
            }
            else -> toggleComposeFullscreen(window, windowState)
        }
    }

    internal fun toggleLinuxFullscreen(
        windowState: WindowState,
        deviceFullscreen: Boolean,
        setDeviceFullscreen: (Boolean) -> Unit,
    ) {
        val enter = !deviceFullscreen && windowState.placement != WindowPlacement.Fullscreen
        if (enter) restoreWindowPlacement = windowState.placement
        if (deviceFullscreen != enter) setDeviceFullscreen(enter)
        windowState.placement = if (enter) WindowPlacement.Fullscreen else restoreWindowPlacement
    }

    fun dispose(window: Window) {
        exitWindowsFullscreen(window)
    }

    /**
     * Applies a fullscreen state restored from a previous session, before the
     * window has been interacted with. Only acts when [fullscreen] is true;
     * windowed is already the default state for a freshly created window.
     */
    fun applyRestoredFullscreenState(window: Window, windowState: WindowState, fullscreen: Boolean) {
        if (!fullscreen) return
        if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
            SwingUtilities.invokeLater {
                enterWindowsFullscreen(window, windowState)
            }
        } else {
            windowState.placement = WindowPlacement.Fullscreen
        }
    }

    fun isFullscreen(window: Window, windowState: WindowState): Boolean =
        when (DesktopHostOs.current) {
            DesktopHostOs.WINDOWS -> windowsFullscreenState?.window === window
            DesktopHostOs.LINUX -> windowState.placement == WindowPlacement.Fullscreen ||
                window.graphicsConfiguration?.device?.fullScreenWindow === window
            else -> windowState.placement == WindowPlacement.Fullscreen
        }

    private fun toggleComposeFullscreen(window: Window, windowState: WindowState) {
        if (isFullscreen(window, windowState)) {
            if (DesktopHostOs.current == DesktopHostOs.MACOS) {
                applyMacosComposeFullscreenExit(
                    restorePlacement = restoreWindowPlacement,
                    requestNativeFullscreenExit = { requestNativeComposeFullscreenExit(window) },
                    clearComposeFullscreen = {
                        (window as? ComposeWindow)?.placement = WindowPlacement.Floating
                    },
                    setStatePlacement = { placement ->
                        windowState.placement = placement
                    },
                )
            } else {
                windowState.placement = restoreWindowPlacement
            }
        } else {
            restoreWindowPlacement = windowState.placement
                .takeUnless { it == WindowPlacement.Fullscreen }
                ?: WindowPlacement.Floating
            windowState.placement = WindowPlacement.Fullscreen
        }
    }

    private fun requestNativeComposeFullscreenExit(window: Window): Boolean {
        if (DesktopHostOs.current != DesktopHostOs.MACOS) return false
        return runCatching {
            NativePlayerBridge.setMacosWindowFullscreen(
                windowViewPtr = AwtNativeViewResolver.resolveNativeViewPointer(window),
                fullscreen = false,
            )
        }.isSuccess
    }

    private fun toggleWindowsFullscreen(window: Window, windowState: WindowState) {
        if (windowsFullscreenState?.window === window) {
            exitWindowsFullscreen(window, windowState)
        } else {
            enterWindowsFullscreen(window, windowState)
        }
    }

    private fun enterWindowsFullscreen(window: Window, windowState: WindowState) {
        val gc = window.graphicsConfiguration
            ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val screenBounds = gc.bounds
        val transform = gc.defaultTransform
        val scaleX = transform.scaleX
        val scaleY = transform.scaleY

        val wasMaximized = (window as? Frame)?.extendedState == Frame.MAXIMIZED_BOTH ||
            windowState.placement == WindowPlacement.Maximized

        val hwnd = AwtNativeViewResolver.resolveNativeViewPointer(window)
        runCatching {
            NativePlayerBridge.setWindowBorderlessFullscreen(
                windowHwnd = hwnd,
                fullscreen = true,
                x = (screenBounds.x * scaleX).toInt(),
                y = (screenBounds.y * scaleY).toInt(),
                width = (screenBounds.width * scaleX).toInt(),
                height = (screenBounds.height * scaleY).toInt(),
            )
        }.onFailure { error ->
            log.w(error) { "borderless fullscreen unavailable" }
            return
        }
        windowsFullscreenState = WindowsFullscreenState(
            window = window,
            windowHwnd = hwnd,
            wasMaximized = wasMaximized,
        )
        window.toFront()
        window.requestFocus()
    }

    private fun exitWindowsFullscreen(window: Window, windowState: WindowState? = null) {
        val fullscreenState = windowsFullscreenState?.takeIf { it.window === window } ?: return
        NativePlayerBridge.setWindowBorderlessFullscreen(
            windowHwnd = fullscreenState.windowHwnd,
            fullscreen = false,
            x = 0,
            y = 0,
            width = 0,
            height = 0,
        )
        val wasMaximized = fullscreenState.wasMaximized
        windowsFullscreenState = null

        if (window is Frame) {
            if (wasMaximized) {
                window.extendedState = Frame.NORMAL
                window.extendedState = Frame.MAXIMIZED_BOTH
                windowState?.placement = WindowPlacement.Maximized
            } else {
                window.extendedState = Frame.NORMAL
                windowState?.placement = WindowPlacement.Floating
            }
            window.revalidate()
            window.repaint()
        }
    }

    private data class WindowsFullscreenState(
        val window: Window,
        val windowHwnd: Long,
        val wasMaximized: Boolean,
    )
}

/**
 * ComposeWindow does not clear its fullscreen flag when placement is changed directly from
 * Fullscreen to Maximized on macOS. Let AppKit complete its asynchronous fullscreen exit and let
 * Compose's native window listener restore WindowState; writing Maximized during that transition
 * can alter the frame AppKit is restoring. The Compose fallback is only used if the native macOS
 * request cannot be made.
 */
internal fun applyMacosComposeFullscreenExit(
    restorePlacement: WindowPlacement,
    requestNativeFullscreenExit: () -> Boolean,
    clearComposeFullscreen: () -> Unit,
    setStatePlacement: (WindowPlacement) -> Unit,
) {
    if (requestNativeFullscreenExit()) return

    val targetPlacement = restorePlacement
        .takeUnless { it == WindowPlacement.Fullscreen }
        ?: WindowPlacement.Floating
    clearComposeFullscreen()
    setStatePlacement(targetPlacement)
}

internal fun installDesktopAppFullscreenShortcuts(window: Window): () -> Unit {
    val dispatcher = KeyEventDispatcher { event ->
        if (!event.isDesktopAppFullscreenShortcut()) return@KeyEventDispatcher false
        toggleDesktopAppFullscreen(window)
        true
    }
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher)
    return {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dispatcher)
    }
}

private fun KeyEvent.isDesktopAppFullscreenShortcut(): Boolean {
    if (id != KeyEvent.KEY_PRESSED) return false
    if (keyCode == KeyEvent.VK_F11) return true
    if (keyCode != KeyEvent.VK_F) return false
    val modifiers = modifiersEx
    val hasMacFullscreenModifiers =
        modifiers and KeyEvent.META_DOWN_MASK != 0 &&
            modifiers and KeyEvent.CTRL_DOWN_MASK != 0 &&
            modifiers and KeyEvent.ALT_DOWN_MASK == 0
    return hasMacFullscreenModifiers
}
