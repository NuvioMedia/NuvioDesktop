package com.nuvio.app.core.storage

import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopAccountDataCleanerTest {
    @Test
    fun clearStoresDeletesAccountStoresAndPreservesDownloadsAndDeviceSettings() {
        val rootDir = Files.createTempDirectory("nuvio-wipe-test")
        try {
            val loadedAccount = listOf("nuvio_auth", "nuvio_library", "nuvio_trakt_auth").associateWith { name ->
                DesktopStorage.Store(rootDir.resolve("$name.properties")).apply { putString("token", "secret") }
            }
            val unloadedAccount = listOf("nuvio_calendar", "server_credentials").onEach { name ->
                Files.writeString(rootDir.resolve("$name.properties"), "k=v\n")
            }

            val preservedFiles = listOf(
                "downloads/movie.mkv",
                "downloads/movie.mkv.subtitles/tr.srt",
                "audiosync/asr/model.onnx",
                "subtitle-fonts/CustomFont.ttf",
            ).map { rel ->
                rootDir.resolve(rel).also {
                    Files.createDirectories(it.parent)
                    Files.writeString(it, "keep")
                }
            }
            val deviceStores = listOf("nuvio_downloads", "server_configuration", "nuvio_window_state", "nuvio_updater")
                .associateWith { name ->
                    DesktopStorage.Store(rootDir.resolve("$name.properties")).apply { putString("k", "keep") }
                }

            val activeStores = loadedAccount + deviceStores
            DesktopStorage.clearStores(PlatformLocalAccountDataCleaner.accountStoreNames, root = rootDir, activeStores = activeStores)

            loadedAccount.forEach { (name, store) ->
                assertNull(store.getString("token"))
                assertFalse(rootDir.resolve("$name.properties").exists())
            }
            unloadedAccount.forEach { name -> assertFalse(rootDir.resolve("$name.properties").exists()) }
            preservedFiles.forEach { file -> assertTrue(file.exists()) }
            deviceStores.forEach { (name, store) ->
                assertEquals("keep", store.getString("k"))
                assertTrue(rootDir.resolve("$name.properties").exists())
            }

            val authStore = loadedAccount.getValue("nuvio_auth")
            assertSame(authStore, activeStores["nuvio_auth"])
            authStore.putBoolean("signed_out_notice", true)
            assertEquals(true, DesktopStorage.Store(rootDir.resolve("nuvio_auth.properties")).getBoolean("signed_out_notice"))
        } finally {
            rootDir.toFile().deleteRecursively()
        }
    }
}
