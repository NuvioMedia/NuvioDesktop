package com.nuvio.app

import co.touchlab.kermit.Logger
import com.nuvio.app.features.autosync.AutoSyncPreferencesDesktop
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.SwingWindow
import androidx.compose.ui.configureSwingGlobalsForCompose
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import com.nuvio.app.core.window.DesktopSystemTrayIcon
import com.nuvio.app.core.window.shouldHideWindowToTray
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.core.diagnostics.NativeCrashReporter
import com.nuvio.app.core.diagnostics.SentryInitializer
import com.nuvio.app.core.storage.DesktopClassArchive
import com.nuvio.app.core.storage.DesktopJnaBootstrap
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.ProvideDesktopWindowInsets
import com.nuvio.app.core.ui.platformTouchScroll
import com.nuvio.app.features.discordrpc.DiscordPresenceManager
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.plugins.configureDesktopQuickJsLibrary
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.desktop.DesktopAppFullscreenController
import com.nuvio.app.features.player.desktop.DesktopHostOs
import com.nuvio.app.features.player.desktop.DesktopWindowGeometry
import com.nuvio.app.features.player.desktop.DesktopWindowModeStorage
import com.nuvio.app.features.player.desktop.NativePlayerBridge
import com.nuvio.app.features.player.desktop.applyNativeDesktopWindowChrome
import com.nuvio.app.features.player.desktop.configureMacosWindowBeforePeer
import com.nuvio.app.features.player.desktop.installDesktopAppFullscreenShortcuts
import com.nuvio.app.features.player.desktop.macosTitleBarDoubleClick
import com.nuvio.app.features.player.desktop.MacosAppMenuBar
import com.nuvio.app.features.player.desktop.preloadNativePlayerBridgeAsync
import com.nuvio.app.features.player.desktop.registerDesktopAppFullscreenToggle
import com.nuvio.app.features.player.desktop.trackMaximizedBoundsForCurrentScreen
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.AppIconRepository
import com.nuvio.app.features.settings.DesktopTraySettings
import com.nuvio.app.features.settings.LocalAppIconPreview
import com.nuvio.app.features.settings.LocalDesktopNetworkPage
import com.nuvio.app.features.settings.LocalWindowsPlaybackBufferPage
import com.nuvio.app.features.settings.windowsNetworkPage
import com.nuvio.app.features.settings.windowsPlaybackBufferPage
import com.nuvio.app.features.settings.MacAppIconUpdater
import com.nuvio.app.features.settings.WindowsAppShortcutIconUpdater
import com.nuvio.app.features.settings.applyDesktopRendererPreference
import com.nuvio.app.features.settings.transparentPreviewResource
import com.nuvio.app.features.settings.windowIcons
import com.nuvio.app.features.settings.windowsIconPreview
import java.awt.Desktop
import java.awt.Image
import java.io.IOException
import javax.imageio.ImageIO
import java.awt.Color as AwtColor
import javax.swing.JComponent
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.desktop_tray_open
import nuvio.composeapp.generated.resources.desktop_tray_quit

private val NuvioDesktopNativeBackground = AwtColor(0x0D, 0x0D, 0x0D)
private const val MacosDarkAquaAppearance = "NSAppearanceNameDarkAqua"
private val log = Logger.withTag("DesktopMain")

@OptIn(ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    // Before any native library loads, so a native crash from here on can be
    // reported on the next launch.
    NativeCrashReporter.recordCurrentSession()
    // On Linux, initialize GTK BEFORE AWT/Compose/Skia to prevent GdkDisplayManager
    // type registration conflict (Skiko partially loads GDK without full GTK init).
    if (System.getProperty("os.name", "").lowercase().contains("linux")) {
        runCatching { NativePlayerBridge.initGtkEarly() }
    }
    DesktopClassArchive.prepare()
    applyDesktopRendererPreference()
    SentryInitializer.start()
    DesktopJnaBootstrap.configure()
    configureDesktopQuickJsLibrary()
    configureDesktopChrome()
    configureLinuxSwingGlobalsBeforeAwt()
    installDesktopOpenUriHandler()
    handleDesktopLaunchArgs(args)
    preloadNativePlayerBridgeAsync()
    // Load cached profile data synchronously so the profile color is available
    // on the very first Compose frame (matching Android's SharedPreferences behavior).
    ProfileRepository.loadCachedProfiles()
    AppIconRepository.ensureLoaded()
    AutoSyncPreferencesDesktop.initialize()
    DiscordPresenceManager.start()

    application {
        val appIconState by AppIconRepository.state.collectAsState()
        val closeToTrayEnabled by DesktopTraySettings.closeToTray.collectAsState()
        val trayController = remember { mutableStateOf<DesktopSystemTrayIcon?>(null) }
        val mainWindow = remember { mutableStateOf<ComposeWindow?>(null) }
        val trayOpenLabel = stringResource(Res.string.desktop_tray_open)
        val trayQuitLabel = stringResource(Res.string.desktop_tray_quit)
        val smokePlayerUrl = (
            System.getProperty("nuvio.desktop.smokePlayerUrl")
                ?: System.getenv("NUVIO_DESKTOP_SMOKE_PLAYER_URL")
            )
            ?.takeIf { it.isNotBlank() }
        val wasFullscreenOnLastExit = remember { DesktopWindowModeStorage.loadWasFullscreen() }
        val wasMaximizedOnLastExit = remember { DesktopWindowModeStorage.loadWasMaximized() }
        val savedGeometry = remember { DesktopWindowModeStorage.loadWindowedGeometry() }
        val restoresMaximizedWindowPlacement = DesktopHostOs.current != DesktopHostOs.MACOS
        val windowedPlacement = if (restoresMaximizedWindowPlacement && (wasMaximizedOnLastExit != false || savedGeometry == null)) {
            WindowPlacement.Maximized
        } else {
            WindowPlacement.Floating
        }
        val initialPlacement = if (wasFullscreenOnLastExit && DesktopHostOs.current != DesktopHostOs.WINDOWS) {
            WindowPlacement.Fullscreen
        } else {
            windowedPlacement
        }
        val windowState = rememberWindowState(
            width = savedGeometry?.width?.dp ?: 1280.dp,
            height = savedGeometry?.height?.dp ?: 820.dp,
            position = savedGeometry?.let { WindowPosition.Absolute(x = it.x.dp, y = it.y.dp) }
                ?: WindowPosition.PlatformDefault,
            // Windows fullscreen is emulated natively (see DesktopAppFullscreenController)
            // rather than driven by WindowPlacement, so it's restored separately below.
            placement = initialPlacement,
        )
        val fullscreenController = remember { DesktopAppFullscreenController(windowedPlacement) }
        val quitApplication = {
            P2pStreamingEngine.shutdown()
            DiscordPresenceManager.shutdown()
            SentryInitializer.close()
            exitApplication()
        }
        val closeApplication = {
            val window = mainWindow.value
            if (
                window != null &&
                shouldHideWindowToTray(
                    closeToTrayEnabled = closeToTrayEnabled,
                    trayIconInstalled = trayController.value?.isInstalled == true,
                )
            ) {
                window.isVisible = false
            } else {
                quitApplication()
            }
        }

        SwingWindow(
            onCloseRequest = closeApplication,
            title = if (smokePlayerUrl == null) "Nuvio" else "Nuvio Player Smoke",
            state = windowState,
            icon = remember(appIconState.selected) { windowsIconPreview(appIconState.selected) }
                ?: painterResource(appIconState.selected.transparentPreviewResource),
            init = ::configureMacosWindowBeforePeer,
        ) {
            MacosAppMenuBar(
                onCloseRequest = closeApplication,
                onMinimizeRequest = { windowState.isMinimized = true },
            )
            SideEffect {
                mainWindow.value = window
                window.background = NuvioDesktopNativeBackground
                window.rootPane.background = NuvioDesktopNativeBackground
                window.contentPane.background = NuvioDesktopNativeBackground
                (window.contentPane as? JComponent)?.isOpaque = true
            }
            LaunchedEffect(window, appIconState.selected) {
                val images = appIconState.selected.windowIcons()
                if (images.isNotEmpty()) window.iconImages = images
                WindowsAppShortcutIconUpdater.refreshCachedIcon(appIconState.selected)
            }
            LaunchedEffect(Unit) { MacAppIconUpdater.restoreAfterUpdate(appIconState.selected) }

            LaunchedEffect(window) {
                applyNativeDesktopWindowChrome(window)
                installLinuxExtendedMouseButtons()
                installWindowsTouchScroll()
                // Windows fullscreen is emulated natively and isn't reflected by
                // WindowPlacement, so it must be re-applied once the window peer exists.
                fullscreenController.applyRestoredFullscreenState(window, windowState, wasFullscreenOnLastExit)
            }
            DisposableEffect(
                window,
                appIconState.selected,
                closeToTrayEnabled,
                trayOpenLabel,
                trayQuitLabel,
            ) {
                if (!closeToTrayEnabled || !DesktopTraySettings.isSupported) {
                    onDispose {}
                } else {
                    val image = loadDesktopTrayImage(appIconState.selected.key)
                    if (image == null) {
                        DesktopTraySettings.setCloseToTray(false)
                        onDispose {}
                    } else {
                        val controller = DesktopSystemTrayIcon(
                            image = image,
                            openLabel = trayOpenLabel,
                            quitLabel = trayQuitLabel,
                        )
                        if (
                            controller.install(
                                onOpen = {
                                    windowState.isMinimized = false
                                    window.isVisible = true
                                    window.toFront()
                                    window.requestFocus()
                                },
                                onQuit = quitApplication,
                            )
                        ) {
                            trayController.value = controller
                        } else {
                            DesktopTraySettings.setCloseToTray(false)
                        }
                        onDispose {
                            controller.remove()
                            if (trayController.value === controller) {
                                trayController.value = null
                            }
                        }
                    }
                }
            }
            LaunchedEffect(windowState) {
                // Covers OS-driven placement changes too (e.g. the native macOS
                // green-button fullscreen toggle), not just our own shortcuts.
                if (DesktopHostOs.current != DesktopHostOs.WINDOWS) {
                    snapshotFlow { windowState.placement }
                        .collect { placement ->
                            DesktopWindowModeStorage.saveWasFullscreen(placement == WindowPlacement.Fullscreen)
                        }
                }
            }
            LaunchedEffect(windowState) {
                // Only persist geometry while windowed: fullscreen/native-Windows-fullscreen
                // coordinates aren't a meaningful "windowed position" to restore later.
                snapshotFlow {
                    if (windowState.isMinimized) null else Triple(windowState.placement, windowState.position, windowState.size)
                }.collect { geometry ->
                    val (placement, position, size) = geometry ?: return@collect
                    if (fullscreenController.isFullscreen(window, windowState)) return@collect
                    if (restoresMaximizedWindowPlacement) {
                        DesktopWindowModeStorage.saveWasMaximized(placement == WindowPlacement.Maximized)
                    }
                    if (placement == WindowPlacement.Floating && position.isSpecified) {
                        DesktopWindowModeStorage.saveWindowedGeometry(
                            DesktopWindowGeometry(
                                x = position.x.value,
                                y = position.y.value,
                                width = size.width.value,
                                height = size.height.value,
                            ),
                        )
                    }
                }
            }
            DisposableEffect(window, windowState) {
                val unregisterFullscreenToggle = registerDesktopAppFullscreenToggle(
                    handler = { targetWindow ->
                        if (targetWindow == null || targetWindow === window) {
                            fullscreenController.toggle(window, windowState)
                            DesktopWindowModeStorage.saveWasFullscreen(
                                fullscreenController.isFullscreen(window, windowState),
                            )
                        }
                    },
                    isFullscreen = { targetWindow ->
                        (targetWindow == null || targetWindow === window) &&
                            fullscreenController.isFullscreen(window, windowState)
                    },
                )
                val uninstallFullscreenShortcuts = installDesktopAppFullscreenShortcuts(window)
                val untrackMaximizedBounds = window.trackMaximizedBoundsForCurrentScreen()
                onDispose {
                    fullscreenController.dispose(window)
                    uninstallFullscreenShortcuts()
                    untrackMaximizedBounds()
                    unregisterFullscreenToggle()
                }
            }

            if (smokePlayerUrl == null) {
                ClickableHandCursor(window)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .platformTouchScroll()
                        .macosTitleBarDoubleClick(window = window, windowState = windowState),
                ) {
                    ProvideDesktopWindowInsets(
                        isFullscreen = windowState.placement == WindowPlacement.Fullscreen,
                    ) {
                        CompositionLocalProvider(
                            LocalLaunchIcon provides appIconState.selected,
                            LocalAppIconPreview provides ::windowsIconPreview,
                            LocalDesktopNetworkPage provides if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
                                windowsNetworkPage
                            } else null,
                            LocalWindowsPlaybackBufferPage provides if (DesktopHostOs.current == DesktopHostOs.WINDOWS) {
                                windowsPlaybackBufferPage
                            } else null,
                        ) {
                            MiddleClickAutoscroll { App() }
                        }
                    }
                }
            } else {
                // The player surface reads LocalNuvioPlatformDensity, which only
                // NuvioTheme provides — the bare smoke harness must supply it too.
                NuvioTheme {
                    PlatformPlayerSurface(
                        sourceUrl = smokePlayerUrl,
                        modifier = Modifier.fillMaxSize(),
                        onControllerReady = {},
                        onSnapshot = {},
                        onError = {},
                    )
                }
            }
        }
    }
}

private fun loadDesktopTrayImage(iconKey: String): Image? {
    val path = "icons/app-icon-$iconKey-transparent.png"
    val stream = Thread.currentThread().contextClassLoader.getResourceAsStream(path)
    if (stream == null) {
        log.e { "Missing tray icon resource: $path" }
        return null
    }

    return try {
        val image = stream.use(ImageIO::read)
        if (image == null || image.width <= 0 || image.height <= 0) {
            log.e { "Invalid tray icon image: $path" }
            null
        } else {
            image
        }
    } catch (error: IOException) {
        log.e(error) { "Failed to read tray icon resource: $path" }
        null
    }
}

private fun configureDesktopChrome() {
    if (System.getProperty("os.name").contains("mac", ignoreCase = true)) {
        System.setProperty("apple.awt.application.appearance", MacosDarkAquaAppearance)
        // AWT only installs a window's JMenuBar in the macOS screen menu bar when this is set
        // before AWT starts; otherwise it would be drawn inside our full-window-content window.
        System.setProperty("apple.laf.useScreenMenuBar", "true")
    }
}

// application {} applies Compose's Swing globals, which on Linux include Skiko's
// display-scale detection (it sets sun.java2d.uiScale). AWT reads that property
// once, when its graphics environment starts, and installDesktopOpenUriHandler()
// starts it before application {} runs, which left the UI at 1x on HiDPI Linux
// desktops (#514). Apply the globals before anything touches AWT.
@OptIn(ExperimentalComposeUiApi::class)
private fun configureLinuxSwingGlobalsBeforeAwt() {
    if (DesktopHostOs.current != DesktopHostOs.LINUX) return
    if (System.getProperty("compose.application.configure.swing.globals") != "true") return
    // Skiko's detection overwrites sun.java2d.uiScale, so keep an explicitly
    // set scale (the documented #514 workaround) working by skipping it.
    configureSwingGlobalsForCompose(
        useAutoDpiOnLinux = System.getProperty("sun.java2d.uiScale") == null &&
            System.getProperty("skiko.linux.autodpi", "true") == "true",
    )
}

private fun installDesktopOpenUriHandler() {
    if (!Desktop.isDesktopSupported()) return
    val desktop = runCatching { Desktop.getDesktop() }.getOrNull() ?: return
    if (!desktop.isSupported(Desktop.Action.APP_OPEN_URI)) return

    runCatching {
        desktop.setOpenURIHandler { event ->
            event.uri
                ?.toString()
                ?.trim()
                ?.takeIf(::isDesktopAppUrl)
                ?.let(::handleAppUrl)
        }
    }
}

private fun handleDesktopLaunchArgs(args: Array<String>) {
    args.asSequence()
        .map(String::trim)
        .filter(::isDesktopAppUrl)
        .forEach(::handleAppUrl)
}

private fun isDesktopAppUrl(value: String): Boolean =
    value.startsWith("nuvio://", ignoreCase = true) ||
        value.startsWith("stremio://", ignoreCase = true)
