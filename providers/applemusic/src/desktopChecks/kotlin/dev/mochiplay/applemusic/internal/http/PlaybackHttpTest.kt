package dev.mochiplay.applemusic.internal.http

import com.sun.net.httpserver.HttpServer
import dev.mochiplay.applemusic.ampapi.boundedBody
import dev.mochiplay.applemusic.schedule.RequestGate
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.*

class PlaybackHttpTest {
    @Test fun cancelledPreloadCannotBlockFreshRequests() = checkCancellation(gated = false)
    @Test fun cancelledLookupReleasesTheRequestSlot() = checkCancellation(gated = true)

    private fun checkCancellation(gated: Boolean) = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val workers = Executors.newCachedThreadPool()
        val client = KtorAmHttpClient()
        val gate = RequestGate(1, 100, 4)
        val blocked = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        server.executor = workers
        server.createContext("/") { exchange ->
            exchange.use {
                val song = it.requestURI.path.removePrefix("/")
                val stall = song == "B" && calls.incrementAndGet() == 1
                it.sendResponseHeaders(200, 2)
                it.responseBody.write(song[0].code)
                it.responseBody.flush()
                if (stall) {
                    blocked.complete(Unit)
                    release.await(10, TimeUnit.SECONDS)
                }
                it.responseBody.write('!'.code)
            }
        }
        server.start()
        suspend fun open(song: String): String {
            val req = AmRequest(url = "http://127.0.0.1:${server.address.port}/$song")
            val response = if (gated) gate.execute(client, req) else client.execute(req)
            return try { response.boundedBody().decodeToString() } finally { response.close() }
        }
        try {
            assertEquals("A!", open("A"))
            val preload = async(Dispatchers.IO) { open("B") }
            withTimeout(5000) { blocked.await() }
            // The response headers and first byte arrive, but EOF is not yet available.
            delay(150)
            withTimeout(2000) {
                preload.cancelAndJoin()
                assertEquals(0, gate.inFlight)
                assertEquals("A!", open("A"))
                assertEquals("B!", open("B"))
                assertEquals("A!", open("A"))
            }
            Unit
        } finally {
            release.countDown()
            server.stop(0)
            client.close()
            workers.shutdownNow()
        }
    }
}
