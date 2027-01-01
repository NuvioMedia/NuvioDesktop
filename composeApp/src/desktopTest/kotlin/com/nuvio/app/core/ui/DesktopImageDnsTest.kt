package com.nuvio.app.core.ui

import com.nuvio.app.core.network.DesktopIPv4FirstDns
import kotlin.test.Test
import kotlin.test.assertIs

class DesktopImageDnsTest {
    @Test
    fun `desktop image client resolves images through IPv4-first DNS`() {
        assertIs<DesktopIPv4FirstDns>(DesktopImageOkHttpClient.dns)
    }
}
