package com.nuvio.app.features.addons

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue

class AddonHttpCancellationTest {
    @Test
    fun `httpGetText cancels in-flight request when coroutine is cancelled`() {
        withSlowServer { url, requestReceived ->
            runBlocking {
                val job = launch(Dispatchers.IO) { httpGetText(url) }
                assertTrue(requestReceived.await(5, TimeUnit.SECONDS))
                withTimeout(3_000) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
            }
        }
    }

    @Test
    fun `httpRequestRaw cancels in-flight request when coroutine is cancelled`() {
        withSlowServer { url, requestReceived ->
            runBlocking {
                val job = launch(Dispatchers.IO) {
                    httpRequestRaw(
                        method = "GET",
                        url = url,
                        headers = emptyMap(),
                        body = "",
                        followRedirects = false,
                        maxResponseBodyBytes = 1024,
                    )
                }
                assertTrue(requestReceived.await(5, TimeUnit.SECONDS))
                withTimeout(3_000) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
            }
        }
    }

    private fun withSlowServer(block: (url: String, requestReceived: CountDownLatch) -> Unit) {
        val requestReceived = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.executor = executor
        server.createContext("/slow") { exchange ->
            requestReceived.countDown()
            releaseServer.await(10, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}/slow", requestReceived)
        } finally {
            releaseServer.countDown()
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
