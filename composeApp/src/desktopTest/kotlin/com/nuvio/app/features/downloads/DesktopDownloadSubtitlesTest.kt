package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.SubtitleAddonRequest
import com.nuvio.app.features.player.desktop.toMpvPath
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopDownloadSubtitlesTest {
    @Test
    fun downloadKeepsItsAddonSubtitlesUntilItIsRemoved() {
        val subtitleText = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val origin = "http://127.0.0.1:${server.address.port}"
        mapOf(
            "/subtitles.json" to """{"subtitles":[{"id":"1","url":"$origin/english.srt","lang":"eng"}]}""",
            "/english.srt" to subtitleText,
            "/video.mkv" to "complete video",
        ).forEach { (path, body) ->
            server.createContext(path) { exchange ->
                val bytes = body.encodeToByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()

        val fileName = "nuvio subtitles test-${System.nanoTime()}.mkv"
        val completed = CompletableFuture<String>()
        try {
            DownloadsPlatformDownloader.start(
                request = DownloadPlatformRequest(
                    DownloadItem(
                        id = "subtitles-test",
                        contentType = "series",
                        parentMetaId = "tt0000000",
                        parentMetaType = "series",
                        videoId = "tt0000000:1:2",
                        title = "Subtitles test",
                        streamTitle = "Subtitles test",
                        providerName = "test",
                        sourceUrl = "$origin/video.mkv",
                        subtitleRequests = listOf(SubtitleAddonRequest("$origin/subtitles.json", "test", "Test")),
                        fileName = fileName,
                        status = DownloadStatus.Downloading,
                        createdAtEpochMs = 0L,
                        updatedAtEpochMs = 0L,
                    ),
                ),
                onProgress = { _, _ -> },
                onSuccess = { uri, _ -> completed.complete(uri) },
                onFailure = { completed.completeExceptionally(AssertionError(it)) },
                onPaused = { completed.completeExceptionally(AssertionError("download paused")) },
            )
            val videoUri = completed.get(15, TimeUnit.SECONDS)

            val subtitle = DownloadSubtitles.localSubtitles(videoUri).single()
            assertEquals("en", subtitle.language)
            assertEquals(subtitleText, File(subtitle.url.toMpvPath()).readText())

            assertTrue(DownloadsPlatformDownloader.removeFile(videoUri))
            assertTrue(DownloadsPlatformDownloader.removePartialFile(fileName))
            assertFalse(File("${File(URI(videoUri)).path}.subtitles").exists())
        } finally {
            server.stop(0)
            DownloadsPlatformDownloader.removePartialFile(fileName)
        }
    }
}
