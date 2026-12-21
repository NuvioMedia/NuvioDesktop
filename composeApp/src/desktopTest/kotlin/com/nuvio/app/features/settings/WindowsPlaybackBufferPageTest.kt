package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.desktop.WindowsBufferMode
import com.nuvio.app.features.player.desktop.WindowsPlaybackBufferPreferences
import com.nuvio.app.features.player.desktop.WindowsPlaybackBuffers
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsPlaybackBufferPageTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private fun label(resource: StringResource, vararg args: Any) = runBlocking {
        getString(resource, *args)
    }

    @Test
    fun desktopNavigationIncludesNativeBufferOnlyWhenAProviderIsInstalled() {
        val baseline = visiblePlaybackSections(ios = false, engine = AndroidPlaybackEngine.Auto, p2pVisible = true)
        val enabled = baseline.withWindowsPlaybackBuffers(true)
        assertEquals(baseline, baseline.withWindowsPlaybackBuffers(false))
        assertEquals(baseline, enabled.filterNot { it == PlaybackSection.Buffer })
        assertEquals(1, enabled.count { it == PlaybackSection.Buffer })
        assertEquals(enabled, enabled.withWindowsPlaybackBuffers(true))
    }

    @Test
    fun playbackEntryOpensRealControlsAndPreferencesAreSavedAndReset() {
        val path = folder.root.toPath().resolve("windows-buffers.properties")
        val preferences = WindowsPlaybackBufferPreferences(DesktopStorage.Store(path))
        val memoryReads = AtomicInteger()
        compose.setContent {
            NuvioTheme {
                var page by remember { mutableStateOf(SettingsPage.Playback) }
                CompositionLocalProvider(
                    LocalWindowsBufferMemoryReader provides { _: Long ->
                        memoryReads.incrementAndGet()
                        longArrayOf(16_000_000_000L, 10_000_000_000L, 2_000_000_000L)
                    },
                    LocalWindowsPlaybackBufferPage provides { tablet ->
                    WindowsPlaybackBufferPreferencePage(tablet, preferences)
                }) {
                    LazyColumn(Modifier.fillMaxSize()) { playbackSettingsContent(false, page) { page = it } }
                }
            }
        }
        val forward = label(Res.string.settings_desktop_buffers_manual)
        val back = label(Res.string.settings_playback_buffer_back)
        val reset = label(Res.string.settings_desktop_buffers_reset)
        compose.onNodeWithText(label(SettingsPage.PlaybackBuffer.titleRes)).performScrollTo().performClick()
        compose.onNodeWithText(label(Res.string.settings_desktop_buffers_section)).assertIsDisplayed()
        compose.onNodeWithText(reset).assertIsNotEnabled()
        val mode = label(Res.string.settings_desktop_buffer_mode)
        fun select(description: StringResource) {
            compose.onNodeWithText(mode).performScrollTo().performClick()
            compose.onNodeWithText(label(description)).performClick()
        }
        compose.onNodeWithContentDescription(forward).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, memoryReads.get()) }
        select(Res.string.settings_desktop_buffer_mode_custom_description)
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(forward).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(forward).performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
        compose.onNodeWithText(back).performScrollTo().performClick()
        compose.onNodeWithText(wholeWindowsBufferSize(0)).performClick()
        compose.runOnIdle {
            val saved = WindowsPlaybackBufferPreferences(DesktopStorage.Store(path)).load()
            assertEquals(WindowsBufferMode.CUSTOM, saved.mode)
            assertEquals(175_000_000L, saved.requestedForwardBytes)
            assertEquals(0L, saved.requestedBackBytes)
        }
        select(Res.string.settings_desktop_buffer_mode_auto_description)
        compose.onNodeWithContentDescription(forward).assertDoesNotExist()
        select(Res.string.settings_desktop_buffer_mode_default_description)
        compose.onNodeWithContentDescription(forward).assertDoesNotExist()
        select(Res.string.settings_desktop_buffer_mode_custom_description)
        compose.runOnIdle {
            assertEquals(175_000_000L, preferences.load().requestedForwardBytes)
        }
        compose.onNodeWithText(reset).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(reset).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(WindowsPlaybackBuffers.defaults, WindowsPlaybackBufferPreferences(DesktopStorage.Store(path)).load())
        }
    }

    @Test
    fun searchFindsTheWindowsBufferSettingsWithoutAdvertisingAndroidOrDiskCache() {
        lateinit var entries: List<SettingsSearchEntry>
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalWindowsPlaybackBufferPage provides { _: Boolean -> }) {
                    val results = settingsSearchEntries(
                        isTablet = false,
                        pluginsEnabled = false,
                        notificationsEnabled = false,
                        externalPlayerSupported = true,
                        supportersContributorsPageEnabled = false,
                        accountDeletionEnabled = false,
                        personalMediaAddonCopyEnabled = false,
                        liquidGlassNativeTabBarSupported = false,
                        switchProfileAvailable = false,
                        checkForUpdatesAvailable = false,
                    )
                    SideEffect { entries = results }
                }
            }
        }
        val windowsDescription = label(Res.string.settings_desktop_buffers_page_description)
        compose.runOnIdle {
            val matches = entries.filter { it.target == SettingsSearchTarget.Page(SettingsPage.PlaybackBuffer) }
                .associateBy { it.key }
            assertEquals(
                setOf(
                    "playback-page-Buffer", "playback-windows-buffer-mode",
                    "playback-windows-buffer-forward", "playback-windows-buffer-back",
                    "playback-windows-buffer-min", "playback-windows-buffer-max",
                ),
                matches.keys,
            )
            assertEquals(windowsDescription, matches.getValue("playback-page-Buffer").description)
        }
    }

    @Test
    fun noWindowsProviderDoesNotShowAnAndroidBufferRowOnDesktop() {
        compose.setContent {
            NuvioTheme {
                LazyColumn(Modifier.fillMaxSize()) { playbackSettingsContent(false, SettingsPage.Playback) {} }
            }
        }
        compose.onNodeWithText(label(Res.string.settings_desktop_buffers_section)).assertDoesNotExist()
        compose.onNodeWithText(label(SettingsPage.PlaybackBuffer.titleRes)).assertDoesNotExist()
    }
}
