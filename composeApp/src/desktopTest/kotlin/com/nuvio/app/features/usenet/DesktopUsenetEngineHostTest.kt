package com.nuvio.app.features.usenet

import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopUsenetEngineHostTest {
    @Test
    fun engineStartsFromItsBootstrapRequiresItsTokenAndStops() {
        // Gradle points this at the engine it downloaded for this computer; a computer without one skips the test.
        if (System.getProperty("nuvio.usenet.engine") == null) return
        assertTrue(DesktopUsenetEngineBinary.isAvailable)
        val host = DesktopUsenetEngineHost()
        val token = "a".repeat(48)
        val bootstrap = buildJsonObject {
            put("token", token)
            putJsonArray("certificates") {}
            put("memoryMiB", 128)
            put("nzbCacheDir", Files.createTempDirectory("usenet-nzb").toString())
        }
        val marks = mutableListOf<String>()
        val ready = Json.parseToJsonElement(host.start(bootstrap.toString(), marks::add)).jsonObject
        try {
            assertEquals(1, ready.getValue("protocol").jsonPrimitive.int)
            assertEquals(listOf("sidecar_spawned", "sidecar_bootstrap_sent"), marks)
            assertTrue(host.isRunning())
            val port = ready.getValue("port").jsonPrimitive.int
            assertEquals(200, health(port, token))
            assertEquals(401, health(port, null))
        } finally {
            host.stop()
        }
        assertFalse(host.isRunning())
    }

    private fun health(port: Int, token: String?): Int {
        val connection = URI("http://127.0.0.1:$port/health").toURL().openConnection() as HttpURLConnection
        token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        return try {
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}
