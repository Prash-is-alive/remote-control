import os
import Foundation
import Testing
@testable import TVKit

/// A scripted TV behind a MockWebSocket: answers register and the requests in `answers`.
func scriptedTV(
    key: String = "key-1",
    prompt: Bool = false,
    rejectSigned: Bool = false,
    answers: @escaping @Sendable (String, JSONValue) -> JSONValue? = { _, _ in [:] },
    answerPings: Bool = true
) -> MockWebSocket {
    MockWebSocket(answerPings: answerPings) { text in
        let message = text.json
        let id = message["id"]?.stringValue ?? ""
        switch message["type"]?.stringValue {
        case "register":
            if rejectSigned, message["payload"]?["manifest"]?["signatures"] != nil {
                return [TVReply.error(id, "invalid signature")]
            }
            if message["payload"]?["client-key"]?.stringValue == key && !prompt {
                return [TVReply.registered(key: key)]
            }
            return prompt ? [TVReply.prompt] : [TVReply.registered(key: key)]
        case "request":
            let uri = (message["uri"]?.stringValue ?? "").replacingOccurrences(of: "ssap://", with: "")
            guard var payload = answers(uri, message["payload"] ?? [:]) else { return [] }  // nil: never answered
            if var object = payload.objectValue, object["returnValue"] == nil {
                object["returnValue"] = true
                payload = .object(object)
            }
            return [TVReply.response(id, payload)]
        default:
            return []
        }
    }
}

@Suite("SSAP connection: pairing handshake")
struct HandshakeTests {
    @Test func `with a stored key it connects without a prompt`() async throws {
        let store = InMemoryPairingStore(clientKeys: ["10.0.0.2": "key-1"])
        let connector = MockConnector { _ in scriptedTV() }
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: connector, store: store)
        try await connection.connect()
        #expect(await connection.isConnected)
        let register = try #require(connector.sockets.first?.sentJSON.first)
        #expect(register["payload"]?["client-key"] == "key-1")
        #expect(connector.urls.first?.absoluteString == "wss://10.0.0.2:3001/")
    }

    @Test func `connect never pairs on its own`() async throws {
        let connector = MockConnector { _ in scriptedTV() }
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: connector, store: InMemoryPairingStore())
        await #expect(throws: TVError.notPaired) { try await connection.connect() }
        #expect(connector.urls.isEmpty)  // no socket opened, so no surprise prompt on the TV
    }

    @Test func `pairing waits for Allow and saves the key`() async throws {
        let store = InMemoryPairingStore()
        let socket = scriptedTV(prompt: true)
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: MockConnector { _ in socket }, store: store)
        let events = Task { () -> [SSAPEvent] in
            var seen: [SSAPEvent] = []
            for await event in connection.events {
                seen.append(event)
                if event == .connected { break }
            }
            return seen
        }
        let pairing = Task { try await connection.pair() }
        #expect(await eventually { socket.sent.count == 1 })
        socket.deliver(TVReply.registered(key: "new-key"))  // the user pressed Allow
        try await pairing.value
        #expect(store.clientKey(for: "10.0.0.2") == "new-key")
        #expect(await connection.isPaired)
        #expect(await events.value == [.pairingPrompt, .paired, .connected])
    }

    @Test func `nobody pressing Allow times out with the backend's message`() async throws {
        let connection = SSAPConnection(
            configuration: testSSAPConfig(), connector: MockConnector { _ in scriptedTV(prompt: true) }, store: InMemoryPairingStore())
        await #expect(throws: TVError.pairingTimedOut(seconds: 0)) { try await connection.pair() }
        #expect(TVError.pairingTimedOut(seconds: 60).message == "Nobody pressed Allow on the TV within 60 seconds")
    }

    @Test(arguments: ["403 User denied access", "Pairing rejected", "access DENIED"])
    func `a declined prompt is reported as declined`(error: String) async throws {
        let socket = scriptedTV(prompt: true)
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: MockConnector { _ in socket }, store: InMemoryPairingStore())
        let pairing = Task { try await connection.pair() }
        #expect(await eventually { socket.sent.count == 1 })
        socket.deliver(TVReply.error("register_0", error))
        await #expect(throws: TVError.pairingDeclined) { try await pairing.value }
    }

    @Test func `other pairing errors keep the TV's text`() async throws {
        let socket = scriptedTV(prompt: true)
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: MockConnector { _ in socket }, store: InMemoryPairingStore())
        let pairing = Task { try await connection.pair() }
        #expect(await eventually { socket.sent.count == 1 })
        socket.deliver(TVReply.error("register_0", "500 internal"))
        await #expect(throws: TVError.pairingFailed("500 internal")) { try await pairing.value }
    }

    @Test func `a rejected signed manifest is retried unsigned`() async throws {
        let socket = scriptedTV(rejectSigned: true)
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: MockConnector { _ in socket }, store: InMemoryPairingStore())
        try await connection.pair()
        let registers = socket.sentJSON
        #expect(registers.count == 2)
        #expect(registers[0]["payload"]?["manifest"]?["signatures"] != nil)
        #expect(registers[1]["payload"]?["manifest"]?["signatures"] == nil)
    }

    @Test func `a TV that returns no key fails pairing`() async throws {
        let socket = MockWebSocket { _ in [try! (["id": "register_0", "type": "registered", "payload": [:]] as JSONValue).encodedString()] }
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: MockConnector { _ in socket }, store: InMemoryPairingStore())
        await #expect(throws: TVError.pairingFailed("TV did not return a client key")) { try await connection.pair() }
    }

    @Test func `a stale key that makes the TV prompt is forgotten instead of prompting again`() async throws {
        let store = InMemoryPairingStore(clientKeys: ["10.0.0.2": "old"])
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: MockConnector { _ in scriptedTV(prompt: true) }, store: store)
        await #expect(throws: TVError.notPaired) { try await connection.connect() }
        #expect(store.clientKey(for: "10.0.0.2") == nil)
        #expect(await !connection.isPaired)
    }

    @Test func `unpair forgets the key and the pinned certificate`() async throws {
        let store = InMemoryPairingStore(clientKeys: ["10.0.0.2": "key-1"])
        try store.setCertificatePin("aa", for: "10.0.0.2")
        let connection = SSAPConnection(configuration: testSSAPConfig(), connector: MockConnector { _ in scriptedTV() }, store: store)
        try await connection.connect()
        await connection.unpair()
        #expect(await !connection.isConnected)
        #expect(store.clientKey(for: "10.0.0.2") == nil)
        #expect(store.certificatePin(for: "10.0.0.2") == nil)
    }

    @Test func `no reconnect while the TV is turning off`() async throws {
        let connector = MockConnector { _ in scriptedTV() }
        let connection = SSAPConnection(
            configuration: testSSAPConfig(), connector: connector, store: InMemoryPairingStore(clientKeys: ["10.0.0.2": "key-1"]))
        await connection.holdOff(.seconds(20))
        await #expect(throws: TVError.turningOff) { try await connection.connect() }
        #expect(connector.urls.isEmpty)
        #expect(await connection.lastError == .turningOff)
        #expect(TVError.turningOff.message == "The TV is turning off")
    }
}

@Suite("SSAP connection: requests and subscriptions")
struct RoutingTests {
    func connected(_ socket: @escaping @Sendable (URL) -> MockWebSocket) async throws -> (SSAPConnection, MockConnector) {
        let connector = MockConnector(make: socket)
        let connection = SSAPConnection(
            configuration: testSSAPConfig(), connector: connector, store: InMemoryPairingStore(clientKeys: ["10.0.0.2": "key-1"]))
        try await connection.connect()
        return (connection, connector)
    }

    @Test func `replies are matched to their request by id, in any order`() async throws {
        let socket = MockWebSocket { text in
            let m = text.json
            guard m["type"] == "register" else { return [] }
            return [TVReply.registered()]
        }
        let (connection, _) = try await connected { _ in socket }
        async let first = connection.request("a/one")
        async let second = connection.request("b/two")
        #expect(await eventually { socket.sent.count == 3 })
        let ids = socket.sentJSON.dropFirst().map { ($0["uri"]!.stringValue!, $0["id"]!.stringValue!) }
        let byURI = Dictionary(uniqueKeysWithValues: ids)
        socket.deliver(TVReply.response(byURI["ssap://b/two"]!, ["n": 2, "returnValue": true]))
        socket.deliver(TVReply.response(byURI["ssap://a/one"]!, ["n": 1, "returnValue": true]))
        #expect(try await first["n"] == 1)
        #expect(try await second["n"] == 2)
    }

    @Test func `TV errors become TVError.tv with the TV's text`() async throws {
        let (connection, _) = try await connected { _ in
            scriptedTV(answers: { uri, _ in
                uri == "fail/returnValue" ? ["returnValue": false, "errorText": "Unknown method"] : nil
            })
        }
        await #expect(throws: TVError.tv("Unknown method")) { try await connection.request("fail/returnValue") }
    }

    @Test func `an unanswered request times out but the connection stays up`() async throws {
        let (connection, _) = try await connected { _ in
            scriptedTV(answers: { uri, _ in uri == "slow/never" ? nil : ["ok": true] })
        }
        await #expect(throws: TVError.timeout("slow/never")) { try await connection.request("slow/never") }
        #expect(await connection.isConnected)
        #expect(try await connection.request("fast/yes")["ok"] == true)
    }

    @Test func `a dropped connection fails waiting requests with the reason`() async throws {
        let socket = scriptedTV(answers: { _, _ in nil })
        let (connection, _) = try await connected { _ in socket }
        let waiting = Task { try await connection.request("never/answers") }
        #expect(await eventually { socket.sent.count == 2 })
        socket.close()  // TV vanished
        await #expect(throws: TVError.connectionLost) { try await waiting.value }
        #expect(await !connection.isConnected)
    }

    @Test func `a socket that is dead when sending is replaced once and the request retried`() async throws {
        let counter = Counter()
        let (connection, connector) = try await connected { _ in
            counter.increment() == 1
                ? MockWebSocket { text in text.json["type"] == "register" ? [TVReply.registered()] : [] }
                : scriptedTV(answers: { _, _ in ["second": true] })
        }
        connector.sockets[0].breakSends()  // half-dead: still open, but sending fails
        #expect(try await connection.request("x/y")["second"] == true)
        #expect(connector.sockets.count == 2)
    }

    @Test func `subscriptions deliver events and are re-sent after a reconnect`() async throws {
        let counter = Counter()
        let connector = MockConnector { _ in
            let n = counter.increment()
            return MockWebSocket { text in
                let m = text.json
                if m["type"] == "register" { return [TVReply.registered()] }
                if m["type"] == "subscribe" { return [TVReply.response(m["id"]!.stringValue!, ["volume": .int(n * 10), "returnValue": true])] }
                return []
            }
        }
        let connection = SSAPConnection(
            configuration: testSSAPConfig(), connector: connector, store: InMemoryPairingStore(clientKeys: ["10.0.0.2": "key-1"]))
        await connection.subscribe("audio/getVolume")
        let seen = OSAllocatedUnfairLockBox<[Int]>([])
        let listener = Task {
            for await case .subscription(let uri, let payload) in connection.events where uri == "audio/getVolume" {
                seen.mutate { $0.append(payload["volume"]?.intValue ?? -1) }
            }
        }
        defer { listener.cancel() }
        try await connection.connect()
        #expect(await eventually { seen.value == [10] })
        connector.sockets[0].close()
        #expect(await eventually { await !connection.isConnected })
        try await connection.connect()
        #expect(await eventually { seen.value == [10, 20] })
    }

    @Test func `failed subscription replies are not delivered`() async throws {
        let connector = MockConnector { _ in
            MockWebSocket { text in
                let m = text.json
                if m["type"] == "register" { return [TVReply.registered()] }
                if m["type"] == "subscribe" { return [TVReply.error(m["id"]!.stringValue!, "401 insufficient permissions")] }
                return []
            }
        }
        let connection = SSAPConnection(
            configuration: testSSAPConfig(), connector: connector, store: InMemoryPairingStore(clientKeys: ["10.0.0.2": "key-1"]))
        await connection.subscribe("audio/getVolume")
        let first = Task { () -> SSAPEvent? in
            for await event in connection.events where event != .connected { return event }
            return nil
        }
        try await connection.connect()
        try await Task.sleep(for: .milliseconds(100))
        first.cancel()
        #expect(await first.value == nil)
    }

    @Test func `a silent TV is pinged, then dropped as unreachable`() async throws {
        let socket = scriptedTV(answerPings: false)
        let (connection, _) = try await connected { _ in socket }
        #expect(await eventually(timeout: .seconds(2)) { await !connection.isConnected })
        #expect(socket.pings >= 1)
        #expect(await connection.lastError == .unreachable)
    }

    @Test func `a TV that answers pings stays connected`() async throws {
        let socket = scriptedTV(answerPings: true)
        let (connection, _) = try await connected { _ in socket }
        try await Task.sleep(for: .milliseconds(700))  // longer than deadAfter
        #expect(await connection.isConnected)
        #expect(socket.pings >= 1)
    }
}

final class Counter: Sendable {
    private let box = OSAllocatedUnfairLockBox(0)
    func increment() -> Int { box.mutate { $0 += 1; return $0 } }
    var value: Int { box.value }
}
final class OSAllocatedUnfairLockBox<T: Sendable>: Sendable {
    private let lock: OSAllocatedUnfairLock<T>
    init(_ value: T) { lock = OSAllocatedUnfairLock(initialState: value) }
    func mutate<R: Sendable>(_ body: @Sendable (inout T) -> R) -> R { lock.withLock(body) }
    var value: T { lock.withLock { $0 } }
}
