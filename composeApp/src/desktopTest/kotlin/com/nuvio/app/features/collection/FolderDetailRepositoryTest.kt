package com.nuvio.app.features.collection

import com.nuvio.app.features.addons.AddAddonResult
import com.nuvio.app.features.addons.AddonRepository
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FolderDetailRepositoryTest {
    private val requests = ConcurrentHashMap<String, AtomicInteger>()
    private val held = ConcurrentHashMap<String, CountDownLatch>()
    private val bodies = ConcurrentHashMap<String, String>()
    private val sent = ConcurrentHashMap<String, CountDownLatch>()
    private val executor = Executors.newCachedThreadPool()
    private lateinit var server: HttpServer
    private lateinit var manifestUrl: String

    @BeforeTest
    fun setUp() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.executor = executor
        server.createContext("/") { exchange ->
            val catalogId = exchange.requestURI.path.substringAfterLast('/').removeSuffix(".json")
            val body = if (catalogId == "manifest") {
                MANIFEST
            } else {
                requests.getOrPut(catalogId) { AtomicInteger() }.incrementAndGet()
                held[catalogId]?.await(10, TimeUnit.SECONDS)
                bodies.remove(catalogId) ?: """{"metas":[{"id":"tt-$catalogId","type":"movie","name":"$catalogId"}]}"""
            }.toByteArray()
            runCatching {
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            sent[catalogId]?.countDown()
        }
        server.start()
        manifestUrl = "http://127.0.0.1:${server.address.port}/manifest.json"
        FolderDetailRepository.clear()
        assertIs<AddAddonResult.Success>(runBlocking { AddonRepository.addAddon(manifestUrl) })
        CollectionRepository.setCollections(listOf(collection()))
    }

    @AfterTest
    fun tearDown() {
        held.values.forEach(CountDownLatch::countDown)
        FolderDetailRepository.clear()
        AddonRepository.removeAddon(manifestUrl)
        CollectionRepository.setCollections(emptyList())
        server.stop(0)
        executor.shutdownNow()
    }

    @Test
    fun `reopening a loaded folder restores it without fetching again`() = runBlocking {
        open("both")
        awaitLoaded("both")
        FolderDetailRepository.clear()
        open("second")
        awaitLoaded("second")
        FolderDetailRepository.clear()

        open("both")

        val restored = FolderDetailRepository.uiState.value
        assertEquals("both", restored.folder?.id)
        assertEquals(false, restored.isLoading)
        assertEquals(
            listOf(listOf("tt-one", "tt-two"), listOf("tt-one"), listOf("tt-two")),
            restored.tabs.map { tab -> tab.items.map { it.id } },
        )
        assertEquals(1, requestCount("one"))
        // Once for the "both" folder and once for the "second" folder.
        assertEquals(2, requestCount("two"))
    }

    @Test
    fun `an edited collection is fetched again`() = runBlocking {
        open("first")
        awaitLoaded("first")
        FolderDetailRepository.clear()
        CollectionRepository.setCollections(listOf(collection(title = "Renamed")))

        open("first")
        awaitLoaded("first")

        assertEquals("Renamed", FolderDetailRepository.uiState.value.collectionTitle)
        assertEquals(2, requestCount("one"))
    }

    @Test
    fun `a folder left before it loaded is fetched again`() = runBlocking {
        val gate = hold("one")
        open("first")
        awaitRequest("one", 1)
        FolderDetailRepository.clear()
        gate.countDown()
        held.remove("one")

        open("first")
        awaitLoaded("first")

        assertEquals(listOf("tt-one"), FolderDetailRepository.uiState.value.tabs.single().items.map { it.id })
    }

    @Test
    fun `leaving a folder while it loads does not fail the next folder`() = runBlocking {
        hold("one")
        val gate = hold("two")
        open("first")
        awaitRequest("one", 1)
        FolderDetailRepository.clear()

        open("second")
        awaitRequest("two", 1)
        // Long enough for the cancelled load of the first folder to finish unwinding.
        delay(300)

        val tab = FolderDetailRepository.uiState.value.tabs.single()
        assertNull(tab.error)
        assertTrue(tab.isLoading)

        gate.countDown()
        awaitLoaded("second")
        assertEquals(listOf("tt-two"), FolderDetailRepository.uiState.value.tabs.single().items.map { it.id })
    }

    @Test
    fun `a load from an earlier visit does not fill the reopened folder`() = runBlocking {
        // Parsing this takes long enough that the first load is past its last cancellation check
        // when the folder is closed, so it still runs to completion.
        bodies["one"] = (1..LARGE_CATALOG_SIZE).joinToString(",", """{"metas":[""", "]}") {
            """{"id":"old-$it","type":"movie","name":"Old $it"}"""
        }
        val firstSent = CountDownLatch(1).also { sent["one"] = it }
        open("first")
        assertTrue(firstSent.await(10, TimeUnit.SECONDS))
        delay(100)
        FolderDetailRepository.clear()
        val gate = hold("one")

        open("first")
        awaitRequest("one", 2)
        // The second response is still held, so only the first load could finish the tab.
        val overwritten = withTimeoutOrNull(3_000) {
            FolderDetailRepository.uiState.first { state -> state.tabs.none { it.isLoading } }
        }
        assertNull(overwritten?.tabs?.single()?.items?.size)

        gate.countDown()
        awaitLoaded("first")
        assertEquals(listOf("tt-one"), FolderDetailRepository.uiState.value.tabs.single().items.map { it.id })
    }

    private fun open(folderId: String) = FolderDetailRepository.initialize(COLLECTION_ID, folderId)

    private fun hold(catalogId: String) = CountDownLatch(1).also { held[catalogId] = it }

    private fun requestCount(catalogId: String) = requests[catalogId]?.get() ?: 0

    private suspend fun awaitRequest(catalogId: String, count: Int) = withTimeout(5_000) {
        while (requestCount(catalogId) < count) delay(10)
    }

    private suspend fun awaitLoaded(folderId: String) = withTimeout(5_000) {
        FolderDetailRepository.uiState.first { state ->
            state.folder?.id == folderId && state.tabs.none { it.isLoading }
        }
    }

    private fun collection(title: String = "Collection") = Collection(
        id = COLLECTION_ID,
        title = title,
        folders = listOf(
            CollectionFolder(id = "both", title = "Both", sources = listOf(source("one"), source("two"))),
            CollectionFolder(id = "first", title = "First", sources = listOf(source("one"))),
            CollectionFolder(id = "second", title = "Second", sources = listOf(source("two"))),
        ),
    )

    private fun source(catalogId: String) =
        CollectionSource(addonId = ADDON_ID, type = "movie", catalogId = catalogId)

    private companion object {
        const val COLLECTION_ID = "collection"
        const val LARGE_CATALOG_SIZE = 200_000
        const val ADDON_ID = "test.folders"
        const val MANIFEST = """{"id":"test.folders","version":"1.0.0","name":"Folders","description":"",
            "resources":["catalog"],"types":["movie"],
            "catalogs":[{"type":"movie","id":"one","name":"One"},{"type":"movie","id":"two","name":"Two"}]}"""
    }
}
