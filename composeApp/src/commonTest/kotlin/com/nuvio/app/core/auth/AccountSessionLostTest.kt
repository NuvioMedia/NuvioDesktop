package com.nuvio.app.core.auth

import com.nuvio.app.core.network.ServerCapabilities
import com.nuvio.app.core.network.ServerConfiguration
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AccountSessionLostTest {
    private fun server(url: String) = ServerConfiguration(
        backendUrl = url,
        publishableKey = "",
        capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = true),
        isCustom = false,
    )

    @Test
    fun aMissingSessionAfterSigningInIsLost() {
        assertTrue(isAccountSessionLost(hadAccountSession = true, server = server("https://server.example")))
    }

    @Test
    fun withoutAServerTheAccountIsNotLost() {
        assertFalse(isAccountSessionLost(hadAccountSession = true, server = server("")))
    }

    @Test
    fun withoutAnEarlierAccountNothingIsLost() {
        assertFalse(isAccountSessionLost(hadAccountSession = false, server = server("https://server.example")))
    }
}
