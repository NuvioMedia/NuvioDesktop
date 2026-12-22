package com.nuvio.app.features.trakt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TraktSyncStorageTest {
    @Test
    fun snapshotsReplacePlaybackAndClearingAProfilePreservesOtherProfiles() {
        with(TraktSyncStorage) {
            try {
                savePlayback(101, "old")
                saveEpisodeMappings(101, "episodes")
                savePayload(101, "snapshot")
                assertNull(loadPlayback(101))
                assertEquals("episodes", loadEpisodeMappings(101))

                savePlayback(101, "new")
                savePayload(102, "other snapshot")
                savePlayback(102, "other playback")
                saveEpisodeMappings(102, "other episodes")
                removeProfile(101)

                assertNull(loadPayload(101))
                assertNull(loadPlayback(101))
                assertNull(loadEpisodeMappings(101))
                assertEquals("other snapshot", loadPayload(102))
                assertEquals("other playback", loadPlayback(102))
                assertEquals("other episodes", loadEpisodeMappings(102))
            } finally {
                removeProfile(101)
                removeProfile(102)
            }
        }
    }
}
