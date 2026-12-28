package com.nuvio.app.core.ui

import com.nuvio.app.core.network.DesktopIPv4FirstDns
import kotlin.test.Test
import kotlin.test.assertTrue

class PlatformImageLoaderDnsTest {
    @Test
    fun `desktop image OkHttpClient uses IPv4-first DNS`() {
        assertTrue(DesktopImageOkHttpClient.dns is DesktopIPv4FirstDns)
    }
}
