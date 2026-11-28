package org.prashisalive.tvkit

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of `ProtocolTests.swift`: JSON and message encoding. */
class ProtocolTests {
    @Test fun `JSON round-trips every kind of value`() {
        val value = obj("a" to 1, "b" to 2.5, "c" to "x", "d" to true, "e" to null, "f" to listOf(1, "two"), "g" to mapOf("h" to false))
        val decoded = TVJson.decode(TVJson.encode(value))
        assertEquals(value, decoded)
        assertEquals("two", decoded["f"][1].stringValue)
        assertEquals(1, decoded["a"].intValue)
        assertEquals(2.5, decoded["b"].doubleValue)
    }

    @Test fun `numbers read leniently, as webOS sends them`() {
        assertEquals(85, JsonPrimitive("85").intValue)
        assertEquals(11, JsonPrimitive(11.0).intValue)
        assertNull(JsonPrimitive(1.5).intValue)
        assertNull(JsonPrimitive(true).intValue)
    }

    @Test fun `Python truthiness`() {
        assertFalse(JsonNull.isTruthy)
        assertFalse(JsonPrimitive("").isTruthy)
        assertFalse(JsonPrimitive(0).isTruthy)
        assertTrue(JsonPrimitive("off").isTruthy)
        assertTrue(arr(1).isTruthy)
    }

    @Test fun `display text is like Python str()`() {
        assertEquals("True", JsonPrimitive(true).displayText)
        assertEquals("11", JsonPrimitive(11.0).displayText)
        assertEquals("1.5", JsonPrimitive(1.5).displayText)
        assertNull(JsonNull.displayText)
    }

    @Test fun `requests carry the ssap prefix and omit an absent payload`() {
        val bare = SSAPMessage.request("req_1", "audio/getVolume", null)
        assertEquals(obj("id" to "req_1", "type" to "request", "uri" to "ssap://audio/getVolume"), bare)
        assertNull(bare["payload"])
        val sub = SSAPMessage.subscribe("sub_2", "audio/getVolume", obj("x" to 1))
        assertEquals("subscribe", sub["type"].stringValue)
        assertEquals(obj("x" to 1), sub["payload"])
    }

    @Test fun `incoming errors are recognised both ways the TV reports them`() {
        assertEquals(
            "401 insufficient permissions",
            SSAPIncoming(obj("id" to "1", "type" to "error", "error" to "401 insufficient permissions")).failure,
        )
        assertEquals(
            "nope",
            SSAPIncoming(obj("id" to "1", "type" to "response", "payload" to mapOf("returnValue" to false, "errorText" to "nope"))).failure,
        )
        assertNull(SSAPIncoming(obj("id" to "1", "type" to "response", "payload" to mapOf("returnValue" to true))).failure)
    }

    @Test fun `signed registration matches the Python backend exactly`() {
        val expected = TVJson.decode(Golden.signedRegistration)
        val message = Registration.message(clientKey = null, signed = true)
        assertEquals(TVJson.encodeSorted(expected), TVJson.encodeSorted(message))
        assertEquals(expected, message)
    }

    @Test fun `unsigned registration merges and sorts permissions and carries the key`() {
        val expected = TVJson.decode(Golden.unsignedRegistrationWithKey)
        val message = Registration.message(clientKey = "abc123", signed = false)
        assertEquals(TVJson.encodeSorted(expected), TVJson.encodeSorted(message))
        assertNull(message["payload"]["manifest"]["signatures"])
    }

    @Test fun `pointer messages use the TV's line format`() {
        assertEquals("type:button\nname:VOLUMEUP\n\n", PointerMessage.Button(RemoteButton.VolumeUp).text)
        assertEquals("type:move\ndx:5\ndy:-3\ndown:0\n\n", PointerMessage.Move(5, -3).text)
        assertEquals("type:click\n\n", PointerMessage.Click.text)
        assertEquals("type:scroll\ndx:0\ndy:12\n\n", PointerMessage.Scroll(0, 12).text)
    }

    @Test fun `pointer deltas are clamped like the backend`() {
        assertEquals("type:move\ndx:500\ndy:-500\ndown:0\n\n", PointerMessage.Move(900, -900).text)
        assertEquals("type:scroll\ndx:0\ndy:-200\n\n", PointerMessage.Scroll(0, -999).text)
    }

    @Test fun `consecutive moves merge while they fit`() {
        assertEquals(PointerMessage.Move(4, 3), PointerMessage.Move(3, 4).merged(PointerMessage.Move(1, -1)))
        assertNull(PointerMessage.Move(400, 0).merged(PointerMessage.Move(200, 0)))
        assertEquals(PointerMessage.Scroll(0, 10), PointerMessage.Scroll(0, 5).merged(PointerMessage.Scroll(0, 5)))
        assertNull(PointerMessage.Move(1, 1).merged(PointerMessage.Click))
    }

    @Test fun `button names match the backend's allowed set`() {
        val backend = setOf(
            "UP", "DOWN", "LEFT", "RIGHT", "ENTER", "BACK", "HOME", "MENU", "EXIT", "INFO",
            "MUTE", "VOLUMEUP", "VOLUMEDOWN", "CHANNELUP", "CHANNELDOWN",
            "PLAY", "PAUSE", "STOP", "REWIND", "FASTFORWARD",
            "RED", "GREEN", "YELLOW", "BLUE", "ASTERISK", "CC", "DASH", "GUIDE", "LIST",
            "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
        )
        assertEquals(backend, RemoteButton.entries.map { it.raw }.toSet())
        assertEquals(RemoteButton.Digit7, RemoteButton.digit(7))
    }

    @Test fun `pointer socket path must be a websocket URL`() {
        val url = pointerSocketURL(obj("socketPath" to "wss://10.0.0.2:3001/resources/abc/netinput.pointer.sock"))
        assertEquals("10.0.0.2", URI(url).host)
        assertFailsWith<TVError> { pointerSocketURL(obj("socketPath" to "http://x")) }
        assertFailsWith<TVError> { pointerSocketURL(obj()) }
    }

    @Test fun `a pointer path without a port gets the main socket's port (webOS 4_1)`() {
        // Exactly what the user's VS43UWA2A (webOS 4.1) answered.
        val reply = obj(
            "returnValue" to true,
            "socketPath" to "wss://192.168.1.106/resources/56be4a80811c7912313eefcfc485c72250744e76/netinput.pointer.sock",
        )
        assertEquals(
            "wss://192.168.1.106:3001/resources/56be4a80811c7912313eefcfc485c72250744e76/netinput.pointer.sock",
            pointerSocketURL(reply, mainPort = 3001, mainSecure = true),
        )
        assertEquals(3000, URI(pointerSocketURL(obj("socketPath" to "ws://10.0.0.2/p"), 3001, true)).port)
        assertEquals(51234, URI(pointerSocketURL(obj("socketPath" to "ws://127.0.0.1/p"), 51234, false)).port)
        // A port the TV did give is kept.
        assertEquals(3443, URI(pointerSocketURL(obj("socketPath" to "wss://10.0.0.2:3443/p"), 3001)).port)
    }

    @Test fun `configuration builds the TV URL, IPv6 included`() {
        assertEquals("wss://192.168.1.106:3001/", SSAPConfiguration("192.168.1.106").url)
        assertEquals("ws://127.0.0.1:3000/", SSAPConfiguration("127.0.0.1", port = 3000, secure = false).url)
        assertEquals("wss://[fe80::1]:3001/", SSAPConfiguration("fe80::1").url)
    }
}

/** Port of `TrustTests` (certificate pinning). */
class TrustTests {
    @Test fun `before pairing any certificate from the TV host is accepted and observed`() {
        val trust = TVTrust("10.0.0.2", pinnedFingerprint = null)
        assertTrue(trust.decide("aa"))
        assertEquals("aa", trust.observedFingerprint)
        assertFalse(trust.rejectedForPinMismatch)
    }

    @Test fun `after pairing only the pinned certificate is accepted`() {
        val trust = TVTrust("10.0.0.2", pinnedFingerprint = "aa")
        assertTrue(trust.decide("aa"))
        assertFalse(trust.decide("bb"))
        assertTrue(trust.rejectedForPinMismatch)
    }

    @Test fun `fingerprints are hex SHA-256`() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", TVTrust.fingerprint(ByteArray(0)))
    }

    @Test fun `only the TV host is accepted`() {
        val trust = TVTrust("10.0.0.2", null)
        assertTrue(trust.accepts("10.0.0.2"))
        assertFalse(trust.accepts("10.0.0.3"))
    }

    @Test fun `the trust manager refuses an empty chain`() {
        val trust = TVTrust("10.0.0.2", pinnedFingerprint = null)
        assertFailsWith<java.security.cert.CertificateException> { trust.trustManager.checkServerTrusted(emptyArray(), "RSA") }
    }
}
