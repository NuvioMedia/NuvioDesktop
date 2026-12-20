package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.desktop.network.DesktopNetworkSettings
import com.nuvio.app.features.player.desktop.network.NetworkOptions
import com.nuvio.app.features.player.desktop.network.SpeedReport
import com.nuvio.app.features.player.desktop.network.SpeedSample
import com.nuvio.app.features.player.desktop.network.SpeedStage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopNetworkPageTest {
    @get:Rule
    val compose = createComposeRule()

    private fun label(id: StringResource) = runBlocking { getString(id) }
    private fun row(id: StringResource) = compose.onNodeWithText(label(id))

    @Test
    fun searchOnlyOffersNetworkOnHostsThatProvideThePage() {
        var installed by mutableStateOf(false)
        var networkKeys = emptyList<String>()
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalDesktopNetworkPage provides if (installed) windowsNetworkPage else null) {
                    networkKeys = settingsSearchEntries(
                        isTablet = true, pluginsEnabled = true, notificationsEnabled = false,
                        externalPlayerSupported = true, supportersContributorsPageEnabled = true,
                        accountDeletionEnabled = false, personalMediaAddonCopyEnabled = false,
                        liquidGlassNativeTabBarSupported = false, switchProfileAvailable = false,
                        checkForUpdatesAvailable = true,
                    ).filter { it.target == SettingsSearchTarget.Page(SettingsPage.PlaybackNetwork) }.map { it.key }
                }
            }
        }
        compose.runOnIdle {
            assertTrue(networkKeys.isEmpty())
            installed = true
        }
        compose.runOnIdle {
            assertTrue("playback-network-count" in networkKeys)
            assertTrue("playback-network-chunk" in networkKeys)
            assertTrue("playback-network-general" in networkKeys)
            assertTrue("playback-network-last-stream" in networkKeys)
        }
    }

    @Test
    fun playbackOpensNetworkAndResetKeepsTheCustomSwitch() {
        val store = DesktopStorage.store("nuvio_desktop_network")
        val key = ProfileScopedKey.of("playback")
        val original = store.getString(key)
        try {
            store.remove(key)
            var page by mutableStateOf(SettingsPage.Playback)
            var installed by mutableStateOf(false)
            compose.setContent {
                NuvioTheme {
                    CompositionLocalProvider(LocalDesktopNetworkPage provides if (installed) windowsNetworkPage else null) {
                        LazyColumn { playbackSettingsContent(false, page) { page = it } }
                    }
                }
            }
            row(Res.string.settings_playback_page_network).assertDoesNotExist()
            compose.runOnIdle { installed = true }
            row(Res.string.settings_playback_page_network).performScrollTo().performClick()
            row(Res.string.settings_desktop_network_parallel).assertDoesNotExist()
            row(Res.string.settings_desktop_network_custom).performScrollTo().performClick()
            row(Res.string.settings_desktop_network_count).assertDoesNotExist()
            row(Res.string.settings_desktop_network_parallel).performScrollTo().performClick()
            row(Res.string.settings_desktop_network_extended).assertDoesNotExist()
            compose.onNodeWithContentDescription(label(Res.string.settings_desktop_network_count))
                .performSemanticsAction(SemanticsActions.SetProgress) { it(8f) }
            compose.onNodeWithContentDescription(label(Res.string.settings_desktop_network_chunk))
                .performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
            compose.runOnIdle {
                assertEquals(NetworkOptions(true, true, 8, 8192, true), DesktopNetworkSettings.load())
            }
            row(Res.string.settings_desktop_network_custom).performScrollTo().performClick()
            row(Res.string.settings_desktop_network_count).assertDoesNotExist()
            row(Res.string.settings_desktop_network_custom).performScrollTo().performClick()
            compose.onNodeWithText(networkChunkLabel(8192)).assertExists()
            row(Res.string.settings_desktop_network_reset).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(NetworkOptions(custom = true), DesktopNetworkSettings.load()) }
        } finally {
            store.putString(key, original)
        }
    }

    @Test
    fun separateNormalAndChunkedMeasurementsNeverChangePlaybackOptions() {
        val original = DesktopNetworkSettings.load()
        var width by mutableStateOf(800.dp)
        var calls = 0
        compose.setContent {
            NuvioTheme {
                Box(Modifier.width(width)) {
                    DesktopNetworkTests(
                        isTablet = true,
                        streamAvailable = true,
                        general = { update ->
                            update(SpeedReport(SpeedStage.DONE, latencyMs = 12.0, downloadMbps = 90.0))
                        },
                        lastStream = { update ->
                            calls++
                            val samples = listOf(SpeedSample(1, null, 25.0)) +
                                listOf(1, 4, 8, 16).map { SpeedSample(it, 16384, 30.0 + it) }
                            update(SpeedReport(SpeedStage.DONE, samples = samples))
                        },
                    )
                }
            }
        }
        compose.runOnIdle { assertEquals(0, calls) }
        row(Res.string.settings_desktop_network_general).performClick()
        compose.onNodeWithText("%.1f ms".format(12.0)).assertExists()
        compose.onNodeWithText("%.1f Mbps".format(90.0)).assertExists()
        row(Res.string.settings_desktop_network_last).performClick()
        compose.onAllNodesWithText("1").assertCountEquals(2)
        compose.onAllNodesWithText(networkChunkLabel(16384)).assertCountEquals(4)
        for (rate in listOf(25.0, 31.0, 34.0, 38.0, 46.0)) {
            compose.onNodeWithText("%.1f Mbps".format(rate)).assertExists()
        }
        compose.runOnIdle { width = 360.dp }
        val count = label(Res.string.settings_desktop_network_count)
        val chunk = label(Res.string.settings_desktop_network_chunk)
        compose.onNodeWithText("$count: 1  ·  $chunk: —").assertExists()
        compose.onNodeWithText("$count: 1  ·  $chunk: ${networkChunkLabel(16384)}").assertExists()
        compose.runOnIdle {
            assertEquals(1, calls)
            assertEquals(original, DesktopNetworkSettings.load())
        }
    }

    @Test
    fun missingStreamIsDisabledAndUnsupportedRangesKeepTheNormalMeasurement() {
        var available by mutableStateOf(false)
        compose.setContent {
            NuvioTheme {
                DesktopNetworkTests(
                    isTablet = false,
                    streamAvailable = available,
                    general = { error("Not requested") },
                    lastStream = { update ->
                        update(SpeedReport(SpeedStage.UNSUPPORTED, samples = listOf(SpeedSample(1, null, 27.5))))
                    },
                )
            }
        }
        row(Res.string.settings_desktop_network_last).assertIsNotEnabled()
        row(Res.string.settings_desktop_network_no_stream).assertExists()
        compose.runOnIdle { available = true }
        row(Res.string.settings_desktop_network_last).performClick()
        compose.onNodeWithText("%.1f Mbps".format(27.5)).assertExists()
        row(Res.string.settings_desktop_network_unsupported).assertExists()
    }

    @Test
    fun externalPlayerDisablesTheNetworkOptions() {
        compose.setContent {
            NuvioTheme { windowsNetworkPage.content(false, true) }
        }
        row(Res.string.settings_desktop_network_custom).assertIsNotEnabled()
        row(Res.string.settings_desktop_network_external).assertExists()
        row(Res.string.settings_desktop_network_reset).assertDoesNotExist()
    }

    @Test
    fun expiredStreamDisablesRetestingUntilAnotherStreamIsPlayed() {
        compose.setContent {
            NuvioTheme {
                DesktopNetworkTests(
                    isTablet = false,
                    streamAvailable = true,
                    general = { error("Not requested") },
                    lastStream = { update -> update(SpeedReport(SpeedStage.NO_STREAM)) },
                )
            }
        }
        row(Res.string.settings_desktop_network_last).performClick()
        row(Res.string.settings_desktop_network_last).assertIsNotEnabled()
        row(Res.string.settings_desktop_network_no_stream).assertExists()
        row(Res.string.settings_desktop_network_last_decimal_description).assertDoesNotExist()
    }

    @Test
    fun measurementsDoNotOverlapAndCancelOnButtonOrPageExit() {
        var visible by mutableStateOf(true)
        var cancelled = 0
        compose.setContent {
            NuvioTheme {
                if (visible) {
                    DesktopNetworkTests(
                        isTablet = false,
                        streamAvailable = true,
                        general = { update ->
                            try {
                                update(SpeedReport(SpeedStage.LATENCY))
                                awaitCancellation()
                            } finally {
                                cancelled++
                            }
                        },
                        lastStream = { error("Another test is in progress") },
                    )
                }
            }
        }
        row(Res.string.settings_desktop_network_general).performClick()
        row(Res.string.settings_desktop_network_testing_latency).assertExists()
        row(Res.string.settings_desktop_network_last).assertIsNotEnabled()
        row(Res.string.action_cancel).performClick()
        row(Res.string.settings_desktop_network_cancelled).assertExists()
        compose.runOnIdle { assertEquals(1, cancelled) }
        row(Res.string.settings_desktop_network_general).performClick()
        compose.runOnIdle { visible = false }
        compose.runOnIdle { assertEquals(2, cancelled) }
    }
}
