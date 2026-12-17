package com.nuvio.app.features.profiles

import kotlin.test.Test
import kotlin.test.assertEquals

class ProfileRepositoryTest {
    @Test
    fun updatingProfilePreservesPrimaryPluginInheritance() {
        val profiles = listOf(
            NuvioProfile(
                profileIndex = 1,
                name = "Main",
                usesPrimaryPlugins = true,
            ),
            NuvioProfile(
                profileIndex = 2,
                name = "Other",
                usesPrimaryPlugins = false,
            ),
        )

        val payloads = buildUpdatedProfilePayloads(
            profiles = profiles,
            profileIndex = 1,
            name = "Renamed",
            avatarColorHex = "#123456",
        )

        assertEquals(true, payloads.first { it.profileIndex == 1 }.usesPrimaryPlugins)
        assertEquals("Renamed", payloads.first { it.profileIndex == 1 }.name)
        assertEquals(false, payloads.first { it.profileIndex == 2 }.usesPrimaryPlugins)
    }
}
