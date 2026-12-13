package com.nuvio.app.features.settings

import com.nuvio.app.features.player.AndroidPlaybackEngine
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopPlaybackSettingsTest {
    @Test
    fun desktopOnlyOffersPlayerOptionsThatCanBeSaved() {
        val sections = visiblePlaybackSections(ios = false, engine = AndroidPlaybackEngine.Auto, p2pVisible = true)
        assertFalse(PlaybackSection.Player in sections)
        assertTrue(PlaybackSection.Video in sections)
        assertTrue(PlaybackSection.Interface in sections)
        assertTrue(PlaybackSection.P2p in sections)
    }
}
