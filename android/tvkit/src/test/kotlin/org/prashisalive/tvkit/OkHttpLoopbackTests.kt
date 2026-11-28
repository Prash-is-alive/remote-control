package org.prashisalive.tvkit

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The real [OkHttpWebSocketConnector] against OkHttp's MockWebServer playing the TV over ws:// on 127.0.0.1
 * (counterpart of the Swift loopback tests that drove NWWebSocket). TLS (wss://) is only exercised against the TV.
 */
class OkHttpLoopbackTests {
    private lateinit var server: MockWebServer
    private val tv = ServerTV()
    private val pointerSide = PointerSide()

    /** The main socket: pairs (prompt, then Allow after 50 ms), answers requests and subscriptions. */
    private inner class ServerTV : WebSocketListener() {
        val received = CopyOnWriteArrayList<String>()

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null) // answer the client's close so the server can shut down
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            received += text
            val m = text.json
            val id = m["id"].stringValue.orEmpty()
            when (m["type"].stringValue) {
                "register" -> {
                    val registered = TVReply.registered("loop-key")
                    if (m["payload"]["client-key"].stringValue == "loop-key") {
                        webSocket.send(registered)
                    } else {
                        webSocket.send(TVReply.prompt)
                        Thread {
                            Thread.sleep(50)
                            webSocket.send(registered)
                        }.start()
                    }
                }
                "request" -> {
                    val uri = m["uri"].stringValue.orEmpty().removePrefix("ssap://")
                    val body = if (uri == "com.webos.service.networkinput/getPointerInputSocket") {
                        mapOf("socketPath" to "ws://127.0.0.1/resources/x/netinput.pointer.sock", "returnValue" to true)
                    } else {
                        mapOf("echo" to uri, "returnValue" to true)
                    }
                    webSocket.send(TVReply.response(id, body))
                }
                "subscribe" -> webSocket.send(TVReply.response(id, mapOf("volume" to 7, "returnValue" to true)))
            }
        }
    }

    private class PointerSide : WebSocketListener() {
        val received = CopyOnWriteArrayList<String>()

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            received += text
        }
    }

    @BeforeTest fun start() {
        server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().webSocketUpgrade(tv).build())
        server.enqueue(MockResponse.Builder().webSocketUpgrade(pointerSide).build())
    }

    @AfterTest fun stop() {
        server.close()
    }

    private fun config() = SSAPConfiguration("127.0.0.1", port = server.port, secure = false)

    @Test fun `pairs over a real socket, saves the key, and sends no Origin header`() = runBlocking {
        val store = InMemoryPairingStore()
        val connection = SSAPConnection(config(), OkHttpWebSocketConnector(), store, Dispatchers.Default)
        try {
            connection.pair()
            assertEquals("loop-key", store.clientKey("127.0.0.1"))
            assertTrue(connection.isConnected())
            val request = server.takeRequest()
            assertNull(request.headers["Origin"])
            assertEquals("websocket", request.headers["Upgrade"]?.lowercase())
        } finally {
            connection.shutdown()
        }
    }

    @Test fun `requests, subscriptions and the pointer socket`() = runBlocking {
        val store = InMemoryPairingStore(mapOf("127.0.0.1" to "loop-key"))
        val connection = SSAPConnection(config(), OkHttpWebSocketConnector(), store, Dispatchers.Default)
        val pointer = PointerSocket(
            OkHttpWebSocketConnector(),
            socketURL = {
                pointerSocketURL(connection.request("com.webos.service.networkinput/getPointerInputSocket"), server.port, mainSecure = false)
            },
            trust = { connection.currentTrust() },
        )
        try {
            connection.subscribe("audio/getVolume")
            val volume = launch {
                val event = connection.events.filterIsInstance<SSAPEvent.Subscription>().first()
                assertEquals(7, event.payload["volume"].intValue)
            }
            connection.connect()
            assertEquals("x/y", connection.request("x/y")["echo"].stringValue)
            withTimeout(3_000) { volume.join() }

            pointer.send(PointerMessage.Button(RemoteButton.Home))
            pointer.send(PointerMessage.Move(3, -2))
            assertTrue(eventuallyReal { pointerSide.received.size == 2 })
            assertEquals(listOf("type:button\nname:HOME\n\n", "type:move\ndx:3\ndy:-2\ndown:0\n\n"), pointerSide.received.toList())
            assertTrue(tv.received.any { "getPointerInputSocket" in it })
        } finally {
            pointer.close()
            connection.shutdown()
        }
    }

    @Test fun `nothing listening is reported as unreachable`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        try {
            OkHttpWebSocketConnector().connect("ws://127.0.0.1:$port/", TVTrust("127.0.0.1", null), 2_000)
            fail("connected to a closed port")
        } catch (e: SocketFailure) {
            assertEquals(TVError.Unreachable, e.error)
        }
    }
}
