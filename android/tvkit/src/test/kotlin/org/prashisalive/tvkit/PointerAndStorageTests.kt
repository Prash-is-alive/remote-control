package org.prashisalive.tvkit

import kotlinx.coroutines.test.runTest
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of `PointerSocketTests` in `PointerAndStorageTests.swift`. */
class PointerSocketTests {
    private val trust: suspend () -> TVTrust = { TVTrust("10.0.0.2", null) }

    @Test fun `opens lazily from the path the TV hands out, then reuses the socket`() = runTest {
        val asked = Counter()
        val connector = MockConnector { MockWebSocket() }
        val pointer = PointerSocket(
            connector,
            socketURL = {
                asked.increment()
                "wss://10.0.0.2:3001/resources/abc/netinput.pointer.sock"
            },
            trust = trust,
            dispatcher = testDispatcher(),
        )
        assertFalse(pointer.isOpen())
        pointer.send(PointerMessage.Button(RemoteButton.Home))
        pointer.send(PointerMessage.Move(3, 4))
        assertEquals(1, asked.value)
        assertEquals(listOf("/resources/abc/netinput.pointer.sock"), connector.urls.map { URI(it).path })
        assertEquals(listOf("type:button\nname:HOME\n\n", "type:move\ndx:3\ndy:4\ndown:0\n\n"), connector.sockets[0].sent)
        pointer.close()
    }

    @Test fun `a failed send reopens once`() = runTest {
        val connector = MockConnector { MockWebSocket() }
        val pointer = PointerSocket(connector, { "ws://10.0.0.2:3000/p" }, trust, testDispatcher())
        pointer.send(PointerMessage.Click)
        connector.sockets[0].breakSends()
        pointer.send(PointerMessage.Click)
        assertEquals(2, connector.sockets.size)
        assertEquals(listOf("type:click\n\n"), connector.sockets[1].sent)
        pointer.close()
    }

    @Test fun `a socket the TV closes is reopened on next use`() = runTest {
        val connector = MockConnector { MockWebSocket() }
        val pointer = PointerSocket(connector, { "ws://10.0.0.2:3000/p" }, trust, testDispatcher())
        pointer.send(PointerMessage.Click)
        connector.sockets[0].close() // the drain loop notices
        assertTrue(eventually { !pointer.isOpen() })
        pointer.send(PointerMessage.Button(RemoteButton.Back))
        assertEquals(2, connector.sockets.size)
        pointer.close()
    }

    @Test fun `a failed open is retried once with a fresh path`() = runTest {
        val attempts = Counter()
        val paths = Counter()
        val connector = MockConnector {
            if (attempts.increment() == 1) throw SocketFailure(TVError.Unreachable, "timed out")
            MockWebSocket()
        }
        val pointer = PointerSocket(
            connector,
            socketURL = {
                paths.increment()
                "wss://10.0.0.2:3001/p"
            },
            trust = trust,
            dispatcher = testDispatcher(),
        )
        pointer.send(PointerMessage.Button(RemoteButton.Home))
        assertEquals(2, paths.value) // asked the TV again
        assertEquals(1, connector.sockets.size)
        assertEquals(listOf("type:button\nname:HOME\n\n"), connector.sockets[0].sent)
        assertTrue(pointer.events().any { "retrying after: couldn't open" in it })
        pointer.close()
    }

    @Test fun `two failed opens report the reason`() = runTest {
        val pointer = PointerSocket(
            MockConnector { throw SocketFailure(TVError.Unreachable, "POSIX 61: Connection refused") },
            { "wss://10.0.0.2/p" }, trust, testDispatcher(),
        )
        expectError(TVError.Pointer("couldn't open wss://10.0.0.2:default/… (POSIX 61: Connection refused)")) {
            pointer.send(PointerMessage.Click)
        }
    }

    @Test fun `prewarm opens the socket before the first press`() = runTest {
        val connector = MockConnector { MockWebSocket() }
        val pointer = PointerSocket(connector, { "ws://10.0.0.2:3000/p" }, trust, testDispatcher())
        pointer.prewarm()
        assertTrue(pointer.isOpen())
        assertEquals(1, connector.sockets.size)
        pointer.close()
    }

    @Test fun `the main socket failing to give a path propagates`() = runTest {
        val pointer = PointerSocket(MockConnector { MockWebSocket() }, { throw TVError.NotPaired }, trust, testDispatcher())
        expectError(TVError.NotPaired) { pointer.send(PointerMessage.Click) }
    }
}

/**
 * Port of `StorageTests`. The Keychain test has no counterpart here: the app's Keystore-backed store is an
 * Android class and is tested on a device (instrumented tests in the app module).
 */
class StorageTests {
    @Test fun `in-memory store keeps keys and pins per host`() {
        val store = InMemoryPairingStore(mapOf("a" to "1"))
        assertEquals("1", store.clientKey("a"))
        assertNull(store.clientKey("b"))
        store.setCertificatePin("pin", "a")
        store.setClientKey(null, "a")
        assertNull(store.clientKey("a"))
        assertEquals("pin", store.certificatePin("a"))
    }
}
