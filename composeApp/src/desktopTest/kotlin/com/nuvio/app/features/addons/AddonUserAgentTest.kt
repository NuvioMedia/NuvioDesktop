package com.nuvio.app.features.addons

import com.nuvio.app.core.build.AppVersionConfig
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

class AddonUserAgentTest {
    @Test
    fun `addon requests name the desktop app and keep an explicit User-Agent`() {
        val seen = CopyOnWriteArrayList<String?>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            seen += exchange.requestHeaders.getFirst("User-Agent")
            val body = "{}".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/manifest.json"
            runBlocking {
                httpGetText(url)
                httpGetTextWithHeaders(url, mapOf("User-Agent" to "Custom/1.0"))
            }
        } finally {
            server.stop(0)
        }
        assertEquals(listOf<String?>("NuvioDesktop/${AppVersionConfig.DESKTOP_VERSION_NAME}", "Custom/1.0"), seen.toList())
    }
}
