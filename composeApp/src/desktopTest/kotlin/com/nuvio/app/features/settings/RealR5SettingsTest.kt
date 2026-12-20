package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.desktop.WindowsPlaybackBufferPreferences
import com.nuvio.app.features.player.desktop.WindowsPlaybackBuffers
import com.nuvio.app.features.player.desktop.network.DesktopNetworkSettings
import com.nuvio.app.features.player.desktop.network.NetworkOptions
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

class RealR5SettingsTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private fun title(res: StringResource, vararg args: Any) = runBlocking {
        if (args.isEmpty()) getString(res) else getString(res, *args)
    }
    private fun snapshot(name: String) {
        val dest = System.getenv("R5_SNAPSHOT_DIR") ?: return
        val bitmap = compose.onRoot().captureToImage().asSkiaBitmap()
        val png = Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.PNG)!!.bytes
        Files.write(Path.of(dest).resolve(name), png)
    }
    private fun setProgress(label: String, value: Float) = compose.onNodeWithContentDescription(label)
        .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
    private fun autoSwitch(label: String) = compose.onNode(
        hasContentDescription(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
    )
    private fun switchState(label: String, state: ToggleableState) =
        autoSwitch(label).assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, state))
    private fun range(label: String) = compose.onNodeWithContentDescription(label).fetchSemanticsNode()
        .config[SemanticsProperties.ProgressBarRangeInfo].range
    private fun arrowLeft(label: String) = compose.onNodeWithContentDescription(label)
        .performSemanticsAction(SemanticsActions.RequestFocus).performKeyInput { pressKey(Key.DirectionLeft) }

    @Test
    fun realMenuLinksStableTimeSlidersAndWritesExactCapacityBytes() {
        DesktopNetworkSettings.save(NetworkOptions())
        assertFalse(DesktopNetworkSettings.load().parallel)
        assertEquals(2, DesktopNetworkSettings.load().connections)
        val nl = Locale.getDefault().language == "nl"
        val warning = title(Res.string.settings_desktop_network_high_count_warning)
        val path = folder.root.toPath().resolve("test-buffers.properties")
        val store = DesktopStorage.Store(path)
        store.putString("limits_v2", "v2:1024:50:0:5:0")
        fun reload() = WindowsPlaybackBufferPreferences(DesktopStorage.Store(path)).load()
        val prefs = WindowsPlaybackBufferPreferences(store)
        compose.setContent {
            NuvioTheme {
                // R5_FIXTURE_THEME_OVERRIDE: emulate the user's chosen red accent; production does not set it here.
                MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = Color(0xFFE53935))) {
                var page by remember { mutableStateOf(SettingsPage.Playback) }
                val reportMemory = remember {
                    { _: Long -> longArrayOf(34_258_000_000L,14_424_000_000L,4_275_000_000L) }
                }
                CompositionLocalProvider(
                    LocalDesktopNetworkPage provides windowsNetworkPage,
                    LocalWindowsBufferMemoryReader provides reportMemory,
                    LocalWindowsPlaybackBufferPage provides { tablet -> WindowsPlaybackBufferPreferencePage(tablet,prefs) },
                ) {
                    Column(Modifier.fillMaxSize()) {
                        TextButton(onClick = { page=SettingsPage.Playback }) { Text("Fixture: playback") }
                        LazyColumn(Modifier.weight(1f)) { playbackSettingsContent(false,page) { page=it } }
                    }
                }
                }
            }
        }
        compose.onNodeWithText(title(SettingsPage.PlaybackNetwork.titleRes)).performScrollTo().performClick()
        compose.onNodeWithText(title(Res.string.settings_desktop_network_custom)).performScrollTo().performClick()
        compose.onNodeWithText(title(Res.string.settings_desktop_network_parallel)).performScrollTo().performClick()
        val count = title(Res.string.settings_desktop_network_count)
        val chunk = title(Res.string.settings_desktop_network_chunk)
        val removed = title(Res.string.settings_desktop_network_extended)
        compose.onNodeWithText(removed).assertDoesNotExist()
        assertEquals(2f..16f, range(count))
        assertEquals(2, DesktopNetworkSettings.load().connections)
        compose.onNodeWithText(warning).assertDoesNotExist()
        compose.onNodeWithText(count).performScrollTo().assertIsDisplayed()
        setProgress(count,8f)
        assertTrue(DesktopNetworkSettings.load().extended)
        assertEquals(8, DesktopNetworkSettings.load().connections)
        compose.onNodeWithText(warning).assertIsDisplayed()
        compose.onNodeWithText(chunk).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("16 MB").assertExists()
        assertEquals(16*1024,DesktopNetworkSettings.load().chunkKiB)
        snapshot("Netwerk-16MB-Linux.png")
        compose.onNodeWithText("Fixture: playback").performClick()
        val networkStore = DesktopStorage.store("nuvio_desktop_network")
        val key = ProfileScopedKey.of("playback")
        fun legacy(raw: Int, extended: Boolean) =
            """{"custom":true,"parallel":true,"connections":$raw,"extended":$extended}"""
        val cappedOld = legacy(12, false)
        networkStore.putString(key,cappedOld)
        compose.onNodeWithText(title(SettingsPage.PlaybackNetwork.titleRes)).performScrollTo().performClick()
        assertEquals(4,DesktopNetworkSettings.load().connections)
        assertEquals(cappedOld,networkStore.getString(key))
        assertEquals(4f, compose.onNodeWithContentDescription(count).fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current)
        compose.onNodeWithText(warning).assertDoesNotExist()
        setProgress(count,16f)
        assertEquals(16,DesktopNetworkSettings.load().connections)
        assertTrue(DesktopNetworkSettings.load().extended)
        compose.onNodeWithText("Fixture: playback").performClick()
        compose.onNodeWithText(title(SettingsPage.PlaybackNetwork.titleRes)).performScrollTo().performClick()
        assertEquals(16f, compose.onNodeWithContentDescription(count).fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current)
        compose.onNodeWithText("Fixture: playback").performClick()
        networkStore.putString(key,legacy(8, true))
        compose.onNodeWithText(title(SettingsPage.PlaybackNetwork.titleRes)).performScrollTo().performClick()
        assertEquals(8,DesktopNetworkSettings.load().connections)
        assertEquals(8f, compose.onNodeWithContentDescription(count).fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current)
        compose.onNodeWithText(removed).assertDoesNotExist()
        compose.onNodeWithText("Fixture: playback").performClick()
        val bufferEntry = title(SettingsPage.PlaybackBuffer.titleRes)
        compose.onNodeWithText(bufferEntry).performScrollTo().performClick()
        val maximum = title(Res.string.settings_playback_buffer_max)
        val minimum = title(Res.string.settings_playback_buffer_min)
        assertEquals(if (nl) "Maximale buffer" else "Max Buffer", maximum)
        assertEquals(if (nl) "Minimale buffer" else "Min Buffer", minimum)
        assertEquals(if (nl) "Gewenste buffergrootte" else "Target Buffer Size",
            title(Res.string.settings_playback_buffer_target))
        assertEquals(if (nl) "Buffer voor terugspoelen" else "Back Buffer",
            title(Res.string.settings_playback_buffer_back))
        compose.onNodeWithText(maximum).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(0,reload().maxAheadSeconds); assertEquals(5,reload().minAheadSeconds) }
        assertEquals(0f..1200f,range(maximum))
        assertEquals(0f..1200f,range(minimum))
        setProgress(maximum,90f)
        val automatic = title(Res.string.settings_desktop_buffers_auto)
        val standard = title(Res.string.settings_desktop_buffers_standard)
        val endLabel = title(Res.string.settings_desktop_buffers_seconds,1200)
        switchState(automatic, ToggleableState.Off).assertExists()
        compose.onNodeWithText(standard).assertDoesNotExist()
        compose.onNodeWithText(endLabel).assertDoesNotExist()
        setProgress(minimum,1200f)
        // The current values are still visible. The fixed endpoint labels are gone.
        compose.onAllNodesWithText(endLabel).assertCountEquals(2)
        compose.runOnIdle {
            assertEquals(1200,reload().maxAheadSeconds)
            assertEquals(1200,reload().minAheadSeconds)
        }
        arrowLeft(minimum)
        compose.runOnIdle { assertEquals(1199,reload().minAheadSeconds); assertEquals(1200,reload().maxAheadSeconds) }
        arrowLeft(maximum)
        arrowLeft(maximum)
        compose.runOnIdle { assertEquals(1199,reload().maxAheadSeconds); assertEquals(1199,reload().minAheadSeconds) }
        setProgress(minimum,5f)
        compose.runOnIdle { assertEquals(1199,reload().maxAheadSeconds); assertEquals(5,reload().minAheadSeconds) }
        setProgress(maximum,90f)
        compose.onNodeWithContentDescription(minimum).performTouchInput { swipe(center,centerRight,durationMillis=400) }
        compose.runOnIdle {
            assertTrue(reload().minAheadSeconds>=1000)
            assertEquals(reload().minAheadSeconds,reload().maxAheadSeconds)
        }
        assertEquals(0f..1200f,range(maximum))
        assertEquals(0f..1200f,range(minimum))
        setProgress(minimum,5f)
        setProgress(maximum,95f)
        val manual = title(Res.string.settings_desktop_buffers_manual)
        val shownBudget = title(Res.string.settings_desktop_buffers_safe_limit,if (nl) "4.275 MB" else "4,275 MB")
        val target = title(Res.string.settings_playback_buffer_target)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(shownBudget).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(target).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(title(Res.string.settings_desktop_buffers_safe_note)).assertDoesNotExist()
        compose.onNodeWithText(title(Res.string.settings_desktop_buffers_memory_snapshot,
            "14.424 MB", "34.258 MB"), substring = true).assertDoesNotExist()
        compose.onNodeWithText(endLabel).assertDoesNotExist()
        compose.onNodeWithText(manual).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(1_073_741_824L,reload().requestedForwardBytes) }
        setProgress(manual,10f)
        compose.runOnIdle { assertEquals(275_000_000L,reload().requestedForwardBytes) }
        switchState(automatic, ToggleableState.Off).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("275 MB").assertCountEquals(1)
        snapshot("Buffer-handmatig-Linux.png")
        autoSwitch(automatic).performTouchInput { click(center) }
        switchState(automatic, ToggleableState.On).assertIsDisplayed()
        compose.onNodeWithText(manual).assertDoesNotExist()
        compose.onNodeWithText("275 MB").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(reload().autoForward)
            assertEquals(275_000_000L,reload().requestedForwardBytes)
        }
        snapshot("Buffer-automatisch-Linux.png")
        compose.onNodeWithText("Fixture: playback").performClick()
        compose.onNodeWithText(bufferEntry).performScrollTo().performClick()
        switchState(automatic, ToggleableState.On).performScrollTo().assertIsDisplayed().performClick()
        switchState(automatic, ToggleableState.Off).assertIsDisplayed()
        compose.onNodeWithText(manual).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("275 MB").assertCountEquals(1)
        compose.runOnIdle {
            assertFalse(reload().autoForward)
            assertEquals(275_000_000L,reload().requestedForwardBytes)
        }
        setProgress(manual,79f)
        compose.runOnIdle { assertEquals(2_000_000_000L,reload().requestedForwardBytes) }
        setProgress(manual,78f)
        compose.runOnIdle { assertEquals(1_975_000_000L,reload().requestedForwardBytes) }
        val rewind = title(Res.string.settings_playback_buffer_back)
        compose.onNodeWithText(rewind).performScrollTo().performClick()
        compose.onNodeWithText("50 MB").performClick()
        compose.runOnIdle { assertEquals(50_000_000L,reload().requestedBackBytes) }
        snapshot("Buffer-RAM-limiet-Linux.png")
        compose.onNodeWithText("Fixture: playback").performClick()
        compose.onNodeWithText(bufferEntry).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(95,reload().maxAheadSeconds); assertEquals(5,reload().minAheadSeconds)
            assertEquals(1_975_000_000L,reload().requestedForwardBytes)
            assertEquals(50_000_000L,reload().requestedBackBytes)
        }
        compose.onNodeWithText(title(Res.string.settings_desktop_buffers_reset)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(WindowsPlaybackBuffers.defaults,reload()) }
        compose.onNodeWithText(automatic).assertExists()
        switchState(automatic, ToggleableState.Off).assertExists()
        compose.onNodeWithText(standard).assertExists()
        assertEquals(0f..1200f,range(maximum))
        assertEquals(0f..1200f,range(minimum))
        compose.onNodeWithText(endLabel).assertDoesNotExist()
    }
}
