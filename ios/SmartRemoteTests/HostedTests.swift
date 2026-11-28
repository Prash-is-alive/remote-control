import Darwin
import Foundation
import Network
import Testing
import TVKit
import TVKitFake

/// Tests that need to run inside the app: the app's keychain access group and the app's Info.plist (ATS).
@Suite("Inside the app", .serialized)
struct HostedTests {
    @Test func `Keychain store saves, updates, reads and deletes`() throws {
        let store = KeychainPairingStore(service: "SmartRemoteTests.\(UUID().uuidString)")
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

    @Test func `the pairing key survives in the Keychain for the next connection`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let store = KeychainPairingStore(service: "SmartRemoteTests.\(UUID().uuidString)")
        let config = SSAPConfiguration(host: "127.0.0.1", port: Int(tv.port), secure: false)
        let first = SSAPConnection(configuration: config, store: store)
        try await first.pair()
        await first.disconnect()
        #expect(store.clientKey(for: "127.0.0.1") == "fake-client-key")

        let second = SSAPConnection(configuration: config, store: store)  // like the next app launch
        #expect(await second.isPaired)
        try await second.connect()  // no prompt: the stored key is accepted
        #expect(tv.state.registrations.count == 2)
        #expect(tv.state.registrations[1]["payload"]?["client-key"] == "fake-client-key")
        try store.setClientKey(nil, for: "127.0.0.1")
    }

    /// ATS: TV icons come over plain HTTP from the TV's IP. The app's only ATS key is
    /// NSAllowsLocalNetworking; this checks a cleartext load from a LAN IP literal passes under it.
    @Test(.enabled(if: lanIPv4() != nil, "needs a LAN interface"))
    func `cleartext HTTP to a LAN IP passes App Transport Security`() async throws {
        let ip = try #require(lanIPv4())
        let server = try await TinyHTTPServer.start()
        defer { server.stop() }
        let loader = IconLoader(trust: TVTrust(host: ip, pinnedFingerprint: nil))
        let data = try await loader.data(for: URL(string: "http://\(ip):\(server.port)/icon.png")!)
        #expect(data == Data("PNG!".utf8))
    }
}

/// The first non-loopback IPv4 address (the Mac's, when running in the simulator).
func lanIPv4() -> String? {
    var list: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&list) == 0, let first = list else { return nil }
    defer { freeifaddrs(list) }
    for pointer in sequence(first: first, next: { $0.pointee.ifa_next }) {
        let entry = pointer.pointee
        guard let addr = entry.ifa_addr, addr.pointee.sa_family == sa_family_t(AF_INET),
            String(cString: entry.ifa_name).hasPrefix("en")
        else { continue }
        var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        guard getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else {
            continue
        }
        let text = String(decoding: host.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
        if !text.hasPrefix("169.254.") { return text }
    }
    return nil
}

/// Answers every request with a 4-byte "image".
final class TinyHTTPServer: Sendable {
    let port: UInt16
    private let listener: NWListener

    private init(listener: NWListener, port: UInt16) {
        self.listener = listener
        self.port = port
    }

    static func start() async throws -> TinyHTTPServer {
        let listener = try NWListener(using: .tcp)
        let queue = DispatchQueue(label: "TinyHTTPServer")
        listener.newConnectionHandler = { connection in
            connection.start(queue: queue)
            connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { _, _, _, _ in
                let response = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: 4\r\nConnection: close\r\n\r\nPNG!"
                connection.send(content: Data(response.utf8), completion: .contentProcessed { _ in connection.cancel() })
            }
        }
        let port: UInt16 = try await withCheckedThrowingContinuation { continuation in
            let resumed = OSAllocatedUnfairLockFlag()
            listener.stateUpdateHandler = { state in
                switch state {
                case .ready: if resumed.set() { continuation.resume(returning: listener.port?.rawValue ?? 0) }
                case .failed(let error): if resumed.set() { continuation.resume(throwing: error) }
                default: break
                }
            }
            listener.start(queue: queue)
        }
        return TinyHTTPServer(listener: listener, port: port)
    }

    func stop() { listener.cancel() }
}

import os
final class OSAllocatedUnfairLockFlag: Sendable {
    private let lock = OSAllocatedUnfairLock(initialState: false)
    /// Returns true the first time only.
    func set() -> Bool { lock.withLock { was in defer { was = true }; return !was } }
}
