package org.prashisalive.tvkit

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of `HandshakeTests` in `ConnectionTests.swift`, on virtual time. */
class HandshakeTests {
    @Test fun `with a stored key it connects without a prompt`() = runTest {
        val connector = MockConnector { scriptedTV() }
        connection(connector).use { c ->
            c.connect()
            assertTrue(c.isConnected())
            val register = connector.sockets.first().sentJSON.first()
            assertEquals("key-1", register["payload"]["client-key"].stringValue)
            assertEquals("wss://10.0.0.2:3001/", connector.urls.first())
        }
    }

    @Test fun `connect never pairs on its own`() = runTest {
        val connector = MockConnector { scriptedTV() }
        connection(connector, store = InMemoryPairingStore()).use { c ->
            expectError(TVError.NotPaired) { c.connect() }
            assertTrue(connector.urls.isEmpty()) // no socket opened, so no surprise prompt on the TV
        }
    }

    @Test fun `pairing waits for Allow and saves the key`() = runTest {
        val store = InMemoryPairingStore()
        val socket = scriptedTV(prompt = true)
        connection(MockConnector { socket }, store = store).use { c ->
            val seen = mutableListOf<SSAPEvent>()
            backgroundScope.launch { c.events.collect { seen += it } }
            val pairing = async { c.pair() }
            assertTrue(eventually { socket.sent.size == 1 })
            socket.deliver(TVReply.registered(key = "new-key")) // the user pressed Allow
            pairing.await()
            assertEquals("new-key", store.clientKey("10.0.0.2"))
            assertTrue(c.isPaired())
            assertTrue(eventually { SSAPEvent.Connected in seen })
            assertEquals(listOf(SSAPEvent.PairingPrompt, SSAPEvent.Paired, SSAPEvent.Connected), seen.take(3))
        }
    }

    @Test fun `nobody pressing Allow times out with the backend's message`() = runTest {
        connection(MockConnector { scriptedTV(prompt = true) }, store = InMemoryPairingStore()).use { c ->
            expectError(TVError.PairingTimedOut(0)) { c.pair() }
        }
        assertEquals("Nobody pressed Allow on the TV within 60 seconds", TVError.PairingTimedOut(60).message)
    }

    @Test fun `a declined prompt is reported as declined`() = runTest {
        for (error in listOf("403 User denied access", "Pairing rejected", "access DENIED")) {
            val socket = scriptedTV(prompt = true)
            connection(MockConnector { socket }, store = InMemoryPairingStore()).use { c ->
                val pairing = async { runCatching { c.pair() } }
                assertTrue(eventually { socket.sent.size == 1 })
                socket.deliver(TVReply.error("register_0", error))
                assertEquals(TVError.PairingDeclined, pairing.await().exceptionOrNull(), error)
            }
        }
    }

    @Test fun `other pairing errors keep the TV's text`() = runTest {
        val socket = scriptedTV(prompt = true)
        connection(MockConnector { socket }, store = InMemoryPairingStore()).use { c ->
            val pairing = async { runCatching { c.pair() } }
            assertTrue(eventually { socket.sent.size == 1 })
            socket.deliver(TVReply.error("register_0", "500 internal"))
            assertEquals(TVError.PairingFailed("500 internal"), pairing.await().exceptionOrNull())
        }
    }

    @Test fun `a rejected signed manifest is retried unsigned`() = runTest {
        val socket = scriptedTV(rejectSigned = true)
        connection(MockConnector { socket }, store = InMemoryPairingStore()).use { c ->
            c.pair()
            val registers = socket.sentJSON.filter { it["type"].stringValue == "register" }
            assertEquals(2, registers.size)
            assertNotNull(registers[0]["payload"]["manifest"]["signatures"])
            assertNull(registers[1]["payload"]["manifest"]["signatures"])
        }
    }

    @Test fun `a TV that returns no key fails pairing`() = runTest {
        val socket = MockWebSocket { listOf(TVJson.encode(obj("id" to "register_0", "type" to "registered", "payload" to emptyMap<String, Any>()))) }
        connection(MockConnector { socket }, store = InMemoryPairingStore()).use { c ->
            expectError(TVError.PairingFailed("TV did not return a client key")) { c.pair() }
        }
    }

    @Test fun `a stale key that makes the TV prompt is forgotten instead of prompting again`() = runTest {
        val store = InMemoryPairingStore(mapOf("10.0.0.2" to "old"))
        connection(MockConnector { scriptedTV(prompt = true) }, store = store).use { c ->
            expectError(TVError.NotPaired) { c.connect() }
            assertNull(store.clientKey("10.0.0.2"))
            assertFalse(c.isPaired())
        }
    }

    @Test fun `unpair forgets the key and the pinned certificate`() = runTest {
        val store = InMemoryPairingStore(mapOf("10.0.0.2" to "key-1"))
        store.setCertificatePin("aa", "10.0.0.2")
        connection(MockConnector { scriptedTV() }, store = store).use { c ->
            c.connect()
            c.unpair()
            assertFalse(c.isConnected())
            assertNull(store.clientKey("10.0.0.2"))
            assertNull(store.certificatePin("10.0.0.2"))
        }
    }

    @Test fun `no reconnect while the TV is turning off`() = runTest {
        val connector = MockConnector { scriptedTV() }
        connection(connector).use { c ->
            c.holdOff(20_000)
            expectError(TVError.TurningOff) { c.connect() }
            assertTrue(connector.urls.isEmpty())
            assertEquals(TVError.TurningOff, c.lastError)
        }
        assertEquals("The TV is turning off", TVError.TurningOff.message)
    }

    @Test fun `the hold ends after its time`() = runTest {
        connection(MockConnector { scriptedTV() }).use { c ->
            c.holdOff(1_000)
            assertTrue(c.isHolding())
            delay(1_001)
            assertFalse(c.isHolding())
            c.connect()
            assertTrue(c.isConnected())
        }
    }
}

/** Port of `RoutingTests` in `ConnectionTests.swift`: requests and subscriptions. */
class RoutingTests {
    @Test fun `replies are matched to their request by id, in any order`() = runTest {
        val socket = MockWebSocket { text -> if (text.json["type"].stringValue == "register") listOf(TVReply.registered()) else emptyList() }
        connection(MockConnector { socket }).use { c ->
            c.connect()
            val first = async { c.request("a/one") }
            val second = async { c.request("b/two") }
            assertTrue(eventually { socket.sentJSON.count { it["type"].stringValue == "request" } == 2 })
            val byURI = socket.sentJSON.filter { it["type"].stringValue == "request" }
                .associate { it["uri"].stringValue!! to it["id"].stringValue!! }
            socket.deliver(TVReply.response(byURI.getValue("ssap://b/two"), mapOf("n" to 2, "returnValue" to true)))
            socket.deliver(TVReply.response(byURI.getValue("ssap://a/one"), mapOf("n" to 1, "returnValue" to true)))
            assertEquals(1, first.await()["n"].intValue)
            assertEquals(2, second.await()["n"].intValue)
        }
    }

    @Test fun `TV errors become TVError_TV with the TV's text`() = runTest {
        val connector = MockConnector {
            scriptedTV(answers = { uri, _ -> if (uri == "fail/returnValue") mapOf("returnValue" to false, "errorText" to "Unknown method") else null })
        }
        connection(connector).use { c ->
            expectError(TVError.TV("Unknown method")) { c.request("fail/returnValue") }
        }
    }

    @Test fun `an unanswered request times out but the connection stays up`() = runTest {
        val connector = MockConnector { scriptedTV(answers = { uri, _ -> if (uri == "slow/never") null else mapOf("ok" to true) }) }
        connection(connector).use { c ->
            c.connect()
            expectError(TVError.Timeout("slow/never")) { c.request("slow/never") }
            assertTrue(c.isConnected())
            assertEquals(JsonPrimitive(true), c.request("fast/yes")["ok"])
        }
    }

    @Test fun `a dropped connection fails waiting requests with the reason`() = runTest {
        val socket = scriptedTV(answers = { _, _ -> null })
        connection(MockConnector { socket }).use { c ->
            c.connect()
            val waiting = async { runCatching { c.request("never/answers") } }
            assertTrue(eventually { socket.sentJSON.any { it["uri"].stringValue == "ssap://never/answers" } })
            socket.close() // TV vanished
            assertEquals(TVError.ConnectionLost, waiting.await().exceptionOrNull())
            assertFalse(c.isConnected())
        }
    }

    @Test fun `a socket that is dead when sending is replaced once and the request retried`() = runTest {
        val counter = Counter()
        val connector = MockConnector {
            if (counter.increment() == 1) {
                MockWebSocket { text -> if (text.json["type"].stringValue == "register") listOf(TVReply.registered()) else emptyList() }
            } else {
                scriptedTV(answers = { _, _ -> mapOf("second" to true) })
            }
        }
        connection(connector).use { c ->
            c.connect()
            connector.sockets[0].breakSends() // half-dead: still open, but sending fails
            assertEquals(JsonPrimitive(true), c.request("x/y")["second"])
            assertEquals(2, connector.sockets.size)
        }
    }

    @Test fun `subscriptions deliver events and are re-sent after a reconnect`() = runTest {
        val counter = Counter()
        val connector = MockConnector {
            val n = counter.increment()
            MockWebSocket { text ->
                val m = text.json
                when (m["type"].stringValue) {
                    "register" -> listOf(TVReply.registered())
                    "subscribe" -> listOf(TVReply.response(m["id"].stringValue!!, mapOf("volume" to n * 10, "returnValue" to true)))
                    "request" -> listOf(TVReply.response(m["id"].stringValue!!, mapOf("returnValue" to true))) // keep-alive
                    else -> emptyList()
                }
            }
        }
        connection(connector).use { c ->
            c.subscribe("audio/getVolume")
            val seen = mutableListOf<Int>()
            backgroundScope.launch {
                c.events.filterIsInstance<SSAPEvent.Subscription>().collect {
                    if (it.uri == "audio/getVolume") seen += it.payload["volume"].intValue ?: -1
                }
            }
            c.connect()
            assertTrue(eventually { seen == listOf(10) })
            connector.sockets[0].close()
            assertTrue(eventually { !c.isConnected() })
            c.connect()
            assertTrue(eventually { seen == listOf(10, 20) })
        }
    }

    @Test fun `failed subscription replies are not delivered`() = runTest {
        val connector = MockConnector {
            MockWebSocket { text ->
                val m = text.json
                when (m["type"].stringValue) {
                    "register" -> listOf(TVReply.registered())
                    "subscribe" -> listOf(TVReply.error(m["id"].stringValue!!, "401 insufficient permissions"))
                    else -> emptyList()
                }
            }
        }
        connection(connector).use { c ->
            c.subscribe("audio/getVolume")
            val seen = mutableListOf<SSAPEvent>()
            backgroundScope.launch { c.events.collect { if (it != SSAPEvent.Connected) seen += it } }
            c.connect()
            delay(100)
            assertTrue(seen.isEmpty(), "$seen")
        }
    }

    @Test fun `a silent TV is pinged, then dropped as unreachable`() = runTest {
        val socket = scriptedTV(answerPings = false)
        connection(MockConnector { socket }).use { c ->
            c.connect()
            assertTrue(eventually(2_000) { !c.isConnected() })
            assertTrue(socket.pings >= 1)
            assertEquals(TVError.Unreachable, c.lastError)
        }
    }

    @Test fun `a TV that answers pings stays connected`() = runTest {
        val socket = scriptedTV(answerPings = true)
        connection(MockConnector { socket }).use { c ->
            c.connect()
            delay(700) // longer than deadAfter
            assertTrue(c.isConnected())
            assertTrue(socket.pings >= 1)
        }
    }

    @Test fun `keep-alive pings ask for the power state and only after silence`() = runTest {
        val socket = scriptedTV()
        connection(MockConnector { socket }).use { c ->
            c.connect()
            delay(50)
            assertEquals(0, socket.pings) // idlePing is 100 ms
            delay(200)
            val ping = socket.sentJSON.first { it["id"].stringValue?.startsWith("ping_") == true }
            assertEquals("ssap://${SSAPConnection.POWER_STATE_URI}", ping["uri"].stringValue)
        }
    }
}
