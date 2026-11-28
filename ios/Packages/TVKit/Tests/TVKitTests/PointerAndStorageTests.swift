import Foundation
import Security
import Testing
@testable import TVKit

@Suite("Pointer socket")
struct PointerSocketTests {
    @Test func `opens lazily from the path the TV hands out, then reuses the socket`() async throws {
        let asked = Counter()
        let connector = MockConnector { _ in MockWebSocket() }
        let pointer = PointerSocket(
            connector: connector,
            socketURL: {
                _ = asked.increment()
                return URL(string: "wss://10.0.0.2:3001/resources/abc/netinput.pointer.sock")!
            },
            trust: { TVTrust(host: "10.0.0.2", pinnedFingerprint: nil) })
        #expect(await !pointer.isOpen)
        try await pointer.send(.button(.home))
        try await pointer.send(.move(dx: 3, dy: 4))
        #expect(asked.value == 1)
        #expect(connector.urls.map(\.path) == ["/resources/abc/netinput.pointer.sock"])
        #expect(connector.sockets[0].sent == ["type:button\nname:HOME\n\n", "type:move\ndx:3\ndy:4\ndown:0\n\n"])
    }

    @Test func `a failed send reopens once`() async throws {
        let connector = MockConnector { _ in MockWebSocket() }
        let pointer = PointerSocket(
            connector: connector, socketURL: { URL(string: "ws://10.0.0.2:3000/p")! },
            trust: { TVTrust(host: "10.0.0.2", pinnedFingerprint: nil) })
        try await pointer.send(.click)
        connector.sockets[0].breakSends()
        try await pointer.send(.click)
        #expect(connector.sockets.count == 2)
        #expect(connector.sockets[1].sent == ["type:click\n\n"])
    }

    @Test func `a socket the TV closes is reopened on next use`() async throws {
        let connector = MockConnector { _ in MockWebSocket() }
        let pointer = PointerSocket(
            connector: connector, socketURL: { URL(string: "ws://10.0.0.2:3000/p")! },
            trust: { TVTrust(host: "10.0.0.2", pinnedFingerprint: nil) })
        try await pointer.send(.click)
        connector.sockets[0].close()  // the drain loop notices
        #expect(await eventually { await !pointer.isOpen })
        try await pointer.send(.button(.back))
        #expect(connector.sockets.count == 2)
    }

    @Test func `a failed open is retried once with a fresh path`() async throws {
        let attempts = Counter()
        let paths = Counter()
        let connector = MockConnector { _ in
            if attempts.increment() == 1 { throw SocketFailure(error: .unreachable, detail: "timed out") }
            return MockWebSocket()
        }
        let pointer = PointerSocket(
            connector: connector,
            socketURL: {
                _ = paths.increment()
                return URL(string: "wss://10.0.0.2:3001/p")!
            },
            trust: { TVTrust(host: "10.0.0.2", pinnedFingerprint: nil) })
        try await pointer.send(.button(.home))
        #expect(paths.value == 2)  // asked the TV again
        #expect(connector.sockets.count == 1)
        #expect(connector.sockets[0].sent == ["type:button\nname:HOME\n\n"])
        #expect(await pointer.events.contains { $0.contains("retrying after: couldn't open") })
    }

    @Test func `two failed opens report the reason`() async {
        let pointer = PointerSocket(
            connector: MockConnector { _ in throw SocketFailure(error: .unreachable, detail: "POSIX 61: Connection refused") },
            socketURL: { URL(string: "wss://10.0.0.2/p")! },
            trust: { TVTrust(host: "10.0.0.2", pinnedFingerprint: nil) })
        await #expect(throws: TVError.pointer("couldn't open wss://10.0.0.2:default/… (POSIX 61: Connection refused)")) {
            try await pointer.send(.click)
        }
    }

    @Test func `prewarm opens the socket before the first press`() async {
        let connector = MockConnector { _ in MockWebSocket() }
        let pointer = PointerSocket(
            connector: connector, socketURL: { URL(string: "ws://10.0.0.2:3000/p")! },
            trust: { TVTrust(host: "10.0.0.2", pinnedFingerprint: nil) })
        await pointer.prewarm()
        #expect(await pointer.isOpen)
        #expect(connector.sockets.count == 1)
    }

    @Test func `the main socket failing to give a path propagates`() async {
        let pointer = PointerSocket(
            connector: MockConnector { _ in MockWebSocket() }, socketURL: { throw TVError.notPaired },
            trust: { TVTrust(host: "10.0.0.2", pinnedFingerprint: nil) })
        await #expect(throws: TVError.notPaired) { try await pointer.send(.click) }
    }
}

@Suite("Pairing key storage")
struct StorageTests {
    @Test func `in-memory store keeps keys and pins per host`() throws {
        let store = InMemoryPairingStore(clientKeys: ["a": "1"])
        #expect(store.clientKey(for: "a") == "1")
        #expect(store.clientKey(for: "b") == nil)
        try store.setCertificatePin("pin", for: "a")
        try store.setClientKey(nil, for: "a")
        #expect(store.clientKey(for: "a") == nil)
        #expect(store.certificatePin(for: "a") == "pin")
    }

    /// The data-protection keychain needs a signed host with a keychain entitlement. That's true for the
    /// iOS simulator test host; a plain `swift test` on macOS has none and gets errSecMissingEntitlement.
    static var keychainAvailable: Bool {
        let store = KeychainPairingStore(service: "TVKitTests.probe")
        do {
            try store.setClientKey("probe", for: "probe")
            try store.setClientKey(nil, for: "probe")
            return true
        } catch {
            return false
        }
    }

    @Test(.enabled(if: keychainAvailable, "needs a keychain entitlement: runs in the app-hosted SmartRemoteTests"))
    func `keychain store saves, updates, reads and deletes`() throws {
        let store = KeychainPairingStore(service: "TVKitTests.\(UUID().uuidString)")
        let host = "192.168.1.106"
        #expect(store.clientKey(for: host) == nil)
        try store.setClientKey("first", for: host)
        #expect(store.clientKey(for: host) == "first")
        try store.setClientKey("second", for: host)
        #expect(store.clientKey(for: host) == "second")
        try store.setCertificatePin("abcd", for: host)
        #expect(store.certificatePin(for: host) == "abcd")
        #expect(store.clientKey(for: "other") == nil)
        try store.setClientKey(nil, for: host)
        try store.setCertificatePin(nil, for: host)
        #expect(store.clientKey(for: host) == nil)
        #expect(store.certificatePin(for: host) == nil)
        try store.setClientKey(nil, for: host)  // deleting twice is fine
    }
}
