import Foundation
import Testing
@testable import TVKit

@Suite("JSON and message encoding")
struct ProtocolTests {
    @Test func `JSON round-trips every kind of value`() throws {
        let value: JSONValue = ["a": 1, "b": 2.5, "c": "x", "d": true, "e": nil, "f": [1, "two"], "g": ["h": false]]
        let decoded = try JSONValue.decode(value.encodedString())
        #expect(decoded == value)
        #expect(decoded["f"]?[1]?.stringValue == "two")
        #expect(decoded["a"]?.intValue == 1)
        #expect(decoded["b"]?.doubleValue == 2.5)
    }

    @Test func `numbers read leniently, as webOS sends them`() {
        #expect(JSONValue.string("85").intValue == 85)
        #expect(JSONValue.double(11).intValue == 11)
        #expect(JSONValue.double(1.5).intValue == nil)
        #expect(JSONValue.bool(true).intValue == nil)
    }

    @Test func `Python truthiness`() {
        #expect(!JSONValue.null.isTruthy)
        #expect(!JSONValue.string("").isTruthy)
        #expect(!JSONValue.int(0).isTruthy)
        #expect(JSONValue.string("off").isTruthy)
        #expect(JSONValue.array([1]).isTruthy)
    }

    @Test func `requests carry the ssap prefix and omit an absent payload`() {
        let bare = SSAPMessage.request(id: "req_1", uri: "audio/getVolume", payload: nil)
        #expect(bare == ["id": "req_1", "type": "request", "uri": "ssap://audio/getVolume"])
        #expect(bare["payload"] == nil)
        let sub = SSAPMessage.subscribe(id: "sub_2", uri: "audio/getVolume", payload: ["x": 1])
        #expect(sub["type"] == "subscribe")
        #expect(sub["payload"] == ["x": 1])
    }

    @Test func `incoming errors are recognised both ways the TV reports them`() {
        #expect(SSAPIncoming(["id": "1", "type": "error", "error": "401 insufficient permissions"]).failure == "401 insufficient permissions")
        #expect(SSAPIncoming(["id": "1", "type": "response", "payload": ["returnValue": false, "errorText": "nope"]]).failure == "nope")
        #expect(SSAPIncoming(["id": "1", "type": "response", "payload": ["returnValue": true]]).failure == nil)
    }

    @Test func `signed registration matches the Python backend exactly`() throws {
        let expected = try JSONValue.decode(Golden.signedRegistration)
        #expect(Registration.message(clientKey: nil, signed: true) == expected)
    }

    @Test func `unsigned registration merges and sorts permissions and carries the key`() throws {
        let expected = try JSONValue.decode(Golden.unsignedRegistrationWithKey)
        let message = Registration.message(clientKey: "abc123", signed: false)
        #expect(message == expected)
        #expect(message["payload"]?["manifest"]?["signatures"] == nil)
    }

    @Test func `pointer messages use the TV's line format`() {
        #expect(PointerMessage.button(.volumeUp).text == "type:button\nname:VOLUMEUP\n\n")
        #expect(PointerMessage.move(dx: 5, dy: -3).text == "type:move\ndx:5\ndy:-3\ndown:0\n\n")
        #expect(PointerMessage.click.text == "type:click\n\n")
        #expect(PointerMessage.scroll(dx: 0, dy: 12).text == "type:scroll\ndx:0\ndy:12\n\n")
    }

    @Test func `pointer deltas are clamped like the backend`() {
        #expect(PointerMessage.move(dx: 900, dy: -900).text == "type:move\ndx:500\ndy:-500\ndown:0\n\n")
        #expect(PointerMessage.scroll(dx: 0, dy: -999).text == "type:scroll\ndx:0\ndy:-200\n\n")
    }

    @Test func `consecutive moves merge while they fit`() {
        #expect(PointerMessage.move(dx: 3, dy: 4).merged(with: .move(dx: 1, dy: -1)) == .move(dx: 4, dy: 3))
        #expect(PointerMessage.move(dx: 400, dy: 0).merged(with: .move(dx: 200, dy: 0)) == nil)
        #expect(PointerMessage.scroll(dx: 0, dy: 5).merged(with: .scroll(dx: 0, dy: 5)) == .scroll(dx: 0, dy: 10))
        #expect(PointerMessage.move(dx: 1, dy: 1).merged(with: .click) == nil)
    }

    @Test func `button names match the backend's allowed set`() {
        let backend: Set<String> = [
            "UP", "DOWN", "LEFT", "RIGHT", "ENTER", "BACK", "HOME", "MENU", "EXIT", "INFO",
            "MUTE", "VOLUMEUP", "VOLUMEDOWN", "CHANNELUP", "CHANNELDOWN",
            "PLAY", "PAUSE", "STOP", "REWIND", "FASTFORWARD",
            "RED", "GREEN", "YELLOW", "BLUE", "ASTERISK", "CC", "DASH", "GUIDE", "LIST",
            "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
        ]
        #expect(Set(RemoteButton.allCases.map(\.rawValue)) == backend)
        #expect(RemoteButton.digit(7) == .digit7)
    }

    @Test func `pointer socket path must be a websocket URL`() throws {
        let url = try pointerSocketURL(from: ["socketPath": "wss://10.0.0.2:3001/resources/abc/netinput.pointer.sock"])
        #expect(url.host == "10.0.0.2")
        #expect(throws: TVError.self) { try pointerSocketURL(from: ["socketPath": "http://x"]) }
        #expect(throws: TVError.self) { try pointerSocketURL(from: [:]) }
    }

    @Test func `a pointer path without a port gets the main socket's port (webOS 4.1)`() throws {
        // Exactly what the user's VS43UWA2A (webOS 4.1) answered.
        let reply: JSONValue = ["returnValue": true, "socketPath": "wss://192.168.1.106/resources/56be4a80811c7912313eefcfc485c72250744e76/netinput.pointer.sock"]
        let url = try pointerSocketURL(from: reply, mainPort: 3001, mainSecure: true)
        #expect(url.absoluteString == "wss://192.168.1.106:3001/resources/56be4a80811c7912313eefcfc485c72250744e76/netinput.pointer.sock")
        #expect(try pointerSocketURL(from: ["socketPath": "ws://10.0.0.2/p"], mainPort: 3001, mainSecure: true).port == 3000)
        #expect(try pointerSocketURL(from: ["socketPath": "ws://127.0.0.1/p"], mainPort: 51234, mainSecure: false).port == 51234)
        // A port the TV did give is kept.
        #expect(try pointerSocketURL(from: ["socketPath": "wss://10.0.0.2:3443/p"], mainPort: 3001).port == 3443)
    }

    @Test func `configuration builds the TV URL, IPv6 included`() {
        #expect(SSAPConfiguration(host: "192.168.1.106").url.absoluteString == "wss://192.168.1.106:3001/")
        #expect(SSAPConfiguration(host: "127.0.0.1", port: 3000, secure: false).url.absoluteString == "ws://127.0.0.1:3000/")
        #expect(SSAPConfiguration(host: "fe80::1").url.absoluteString == "wss://[fe80::1]:3001/")
    }
}

@Suite("Certificate pinning")
struct TrustTests {
    @Test func `before pairing any certificate from the TV host is accepted and observed`() {
        let trust = TVTrust(host: "10.0.0.2", pinnedFingerprint: nil)
        #expect(trust.decide(fingerprint: "aa"))
        #expect(trust.observedFingerprint == "aa")
        #expect(!trust.rejectedForPinMismatch)
    }

    @Test func `after pairing only the pinned certificate is accepted`() {
        let trust = TVTrust(host: "10.0.0.2", pinnedFingerprint: "aa")
        #expect(trust.decide(fingerprint: "aa"))
        #expect(!trust.decide(fingerprint: "bb"))
        #expect(trust.rejectedForPinMismatch)
    }

    @Test func `fingerprints are hex SHA-256`() {
        #expect(TVTrust.fingerprint(of: Data()) == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
    }
}
