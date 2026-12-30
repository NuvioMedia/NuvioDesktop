package com.nuvio.app.features.audiosync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibmpvSpotReaderTest {
    private fun spotRequest(headers: Map<String, String>, audioLanguage: String? = "eng") =
        AudioSyncSpotRequest(
            url = "https://media.example.invalid/stream.mkv",
            headers = headers,
            spotsMs = listOf(1_000L),
            spotMs = 5_000L,
            targetBytes = 1_000_000L,
            maxBytes = 2_000_000L,
            minSpotMs = 2_000L,
            audioLanguage = audioLanguage,
        )

    @Test
    fun routesDedicatedOptionsAndCustomHeaderFields() {
        val config = buildLibmpvHeaderConfig(
            linkedMapOf(
                "user-agent" to "NuvioDesktop/1.0",
                "REFERER" to "https://ref.example.invalid/watch",
                "Authorization" to "Bearer token-123",
                "X-Plex-Token" to "plex-secret",
                "Cookie" to "session=abc; prefs=1,2",
            ),
        )

        assertEquals(
            listOf(
                "user-agent" to "NuvioDesktop/1.0",
                "referrer" to "https://ref.example.invalid/watch",
            ),
            config.options,
        )
        assertEquals(
            listOf(
                "Authorization: Bearer token-123",
                "X-Plex-Token: plex-secret",
                "Cookie: session=abc; prefs=1,2",
            ),
            config.httpHeaderFields,
        )
    }

    @Test
    fun preservesCommasBackslashesAndPropertySyntaxVerbatim() {
        val config = buildLibmpvHeaderConfig(
            linkedMapOf(
                "Cookie" to """a=1, b=2; c=d\e""",
                "X-Trailing-Slash" to """foo\""",
                "X-After-Slash" to "bar",
                "X-Token" to "${'$'}{media-title}",
            ),
        )

        assertTrue(config.options.isEmpty())
        assertEquals(
            listOf(
                """Cookie: a=1, b=2; c=d\e""",
                """X-Trailing-Slash: foo\""",
                "X-After-Slash: bar",
                "X-Token: ${'$'}{media-title}",
            ),
            config.httpHeaderFields,
        )
    }

    @Test
    fun trimsAndSkipsInvalidOrInjectedHeaders() {
        val config = buildLibmpvHeaderConfig(
            linkedMapOf(
                "  User-Agent  " to "  FirstUA  ",
                "user-agent" to "SecondUA",
                "" to "missing-name",
                "X-Empty" to "   ",
                "Bad:Name" to "value",
                "Bad Name" to "value",
                "Bad(Name)" to "value",
                "Bad@Name" to "value",
                "Bad/Name" to "value",
                "Bad;Name" to "value",
                "X-Café" to "non-ascii-name",
                "X-CrLf" to "good\r\nX-Injected: evil",
                "X-Newline" to "line1\nline2",
                "X-Null" to "val\u0000ue",
                "X-Bell" to "val\u0007ue",
                "X-Del" to "val\u007fue",
                "X-Plex_Token.1" to "  ok\tval  ",
                "X-Utf8" to "café",
            ),
        )

        assertEquals(listOf("user-agent" to "SecondUA"), config.options)
        assertEquals(
            listOf(
                "X-Plex_Token.1: ok\tval",
                "X-Utf8: café",
            ),
            config.httpHeaderFields,
        )
    }

    @Test
    fun configureAndLoadAppendsCustomHeadersAfterInitializeAndBeforeLoadfile() {
        val events = mutableListOf<String>()
        val loaded = LibmpvSpotReader.configureAndLoad(
            request = spotRequest(
                headers = linkedMapOf(
                    "User-Agent" to "Nuvio/1.0",
                    "Referer" to "https://ref.example.invalid/",
                    "Authorization" to "Bearer secret",
                    "X-Plex-Token" to "plex-token",
                ),
            ),
            spotStartMs = 1_500L,
            pcmPath = "/tmp/spot.pcm",
            setOption = { name, value ->
                events += "opt:$name=$value"
                0
            },
            initialize = {
                events += "init"
                0
            },
            runCommand = { args ->
                assertTrue(args.isNotEmpty() && args.last() == null)
                events += "cmd:${args.filterNotNull().joinToString("|")}"
                0
            },
        )

        assertTrue(loaded)
        assertTrue(events.none { it.startsWith("opt:http-header-fields-append=") })
        assertTrue("opt:idle=once" in events)
        assertTrue("opt:idle=no" !in events)
        assertTrue("opt:user-agent=Nuvio/1.0" in events)
        assertTrue("opt:referrer=https://ref.example.invalid/" in events)

        val idleIndex = events.indexOf("opt:idle=once")
        val initIndex = events.indexOf("init")
        val authIndex = events.indexOf("cmd:change-list|http-header-fields|append|Authorization: Bearer secret")
        val plexIndex = events.indexOf("cmd:change-list|http-header-fields|append|X-Plex-Token: plex-token")
        val loadIndex = events.indexOf("cmd:loadfile|https://media.example.invalid/stream.mkv")

        assertTrue(idleIndex in 0 until initIndex)
        assertTrue(initIndex > 0)
        assertTrue(authIndex == initIndex + 1)
        assertTrue(plexIndex == initIndex + 2)
        assertTrue(loadIndex == initIndex + 3)
    }

    @Test
    fun configureAndLoadSkipsChangeListWhenNoCustomHeadersExist() {
        val commands = mutableListOf<List<String>>()
        val loaded = LibmpvSpotReader.configureAndLoad(
            request = spotRequest(
                headers = linkedMapOf(
                    "User-Agent" to "Nuvio/1.0",
                    "Referer" to "https://ref.example.invalid/",
                ),
            ),
            spotStartMs = 0L,
            pcmPath = "/tmp/spot.pcm",
            setOption = { _, _ -> 0 },
            initialize = { 0 },
            runCommand = { args ->
                assertTrue(args.isNotEmpty() && args.last() == null)
                commands += args.filterNotNull()
                0
            },
        )

        assertTrue(loaded)
        assertEquals(
            listOf(listOf("loadfile", "https://media.example.invalid/stream.mkv")),
            commands,
        )
    }

    @Test
    fun configureAndLoadAbortsBeforeCommandsWhenInitializeFails() {
        val commands = mutableListOf<List<String?>>()
        val loaded = LibmpvSpotReader.configureAndLoad(
            request = spotRequest(headers = mapOf("Authorization" to "Bearer secret")),
            spotStartMs = 0L,
            pcmPath = "/tmp/spot.pcm",
            setOption = { _, _ -> 0 },
            initialize = { -1 },
            runCommand = { args ->
                commands += args.toList()
                0
            },
        )

        assertFalse(loaded)
        assertTrue(commands.isEmpty())
    }

    @Test
    fun configureAndLoadAbortsBeforeLoadfileWhenHeaderAppendFails() {
        val commands = mutableListOf<List<String>>()
        val loaded = LibmpvSpotReader.configureAndLoad(
            request = spotRequest(
                headers = linkedMapOf(
                    "Authorization" to "Bearer secret",
                    "X-Plex-Token" to "plex-token",
                ),
            ),
            spotStartMs = 0L,
            pcmPath = "/tmp/spot.pcm",
            setOption = { _, _ -> 0 },
            initialize = { 0 },
            runCommand = { args ->
                val list = args.filterNotNull()
                commands += list
                if (list.firstOrNull() == "change-list") -1 else 0
            },
        )

        assertFalse(loaded)
        assertEquals(
            listOf(listOf("change-list", "http-header-fields", "append", "Authorization: Bearer secret")),
            commands,
        )
    }

    @Test
    fun configureAndLoadReturnsFalseWhenLoadfileFails() {
        val loaded = LibmpvSpotReader.configureAndLoad(
            request = spotRequest(headers = emptyMap(), audioLanguage = null),
            spotStartMs = 0L,
            pcmPath = "/tmp/spot.pcm",
            setOption = { _, _ -> 0 },
            initialize = { 0 },
            runCommand = { args -> if (args.firstOrNull() == "loadfile") -1 else 0 },
        )

        assertFalse(loaded)
    }
}
