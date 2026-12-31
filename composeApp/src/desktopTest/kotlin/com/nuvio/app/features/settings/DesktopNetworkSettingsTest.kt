package com.nuvio.app.features.settings

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.desktop.network.DesktopNetworkSettings
import com.nuvio.app.features.player.desktop.network.NetworkOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopNetworkSettingsTest {
    @Test
    fun playbackNavigationRequiresAnInstalledDesktopPage() {
        val engine = AndroidPlaybackEngine.Auto
        assertFalse(PlaybackSection.Network in visiblePlaybackSections(false, engine, false))
        assertFalse(PlaybackSection.Network in visiblePlaybackSections(true, engine, false, desktopNetworkVisible = true))
        assertTrue(PlaybackSection.Network in visiblePlaybackSections(false, engine, false, desktopNetworkVisible = true))
        assertEquals(SettingsPage.Playback, SettingsPage.PlaybackNetwork.previousPage())
    }

    @Test
    fun localSnapshotSurvivesRestartAndCorruptDataFailsClosed() {
        val store = DesktopStorage.store("nuvio_desktop_network")
        val key = ProfileScopedKey.of("playback")
        val original = store.getString(key)
        try {
            store.remove(key)
            assertFalse(DesktopNetworkSettings.load().active)
            val chosen = NetworkOptions(custom = true, parallel = true, connections = 8, extended = true)
            DesktopNetworkSettings.save(chosen)
            store.clearInMemory()
            assertEquals(chosen, DesktopNetworkSettings.load())
            assertTrue(store.contains(key))
            assertFalse(store.contains("playback"))

            DesktopNetworkSettings.save(chosen.copy(extended = false, chunkKiB = 900))
            assertEquals(chosen.copy(extended = false, connections = 4), DesktopNetworkSettings.load())
            store.putString(key, "{bad json")
            assertEquals(NetworkOptions(), DesktopNetworkSettings.load())
        } finally {
            store.putString(key, original)
        }
    }

    @Test
    fun chunkLabelsUseNominalUnitsWithoutChangingByteChoices() {
        val chunks = NetworkOptions.chunksKiB
        assertEquals(listOf(256, 512, 1024, 2048, 4096, 8192, 16384, 24576,
            32768, 49152, 65536, 98304, 131072), chunks)
        assertEquals(
            listOf("256 KB", "512 KB", "1 MB", "2 MB", "4 MB", "8 MB", "16 MB", "24 MB",
                "32 MB", "48 MB", "64 MB", "96 MB", "128 MB"),
            chunks.map(::networkChunkLabel),
        )
        assertEquals("16 MB", networkChunkLabel(NetworkOptions().chunkKiB))
        assertEquals(16_777_216L, NetworkOptions().chunkKiB.toLong() * 1_024)
    }
}
