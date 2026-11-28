import Foundation
import Network
import os
import Testing
@testable import TVKit

/// The raw HTTP upgrade request NWWebSocket sends: the pointer socket's path must be kept, and there must be
/// no Origin header (the TV rejects one with "invalid origin").
@Suite("WebSocket upgrade request")
struct HandshakeCapture {
    @Test func `keeps the URL path and sends no Origin header`() async throws {
        let listener = try NWListener(using: .tcp, on: .any)
        let queue = DispatchQueue(label: "cap")
        let captured = OSAllocatedUnfairLock<String?>(initialState: nil)
        listener.newConnectionHandler = { c in
            c.start(queue: queue)
            c.receive(minimumIncompleteLength: 1, maximumLength: 8192) { data, _, _, _ in
                captured.withLock { $0 = String(decoding: data ?? Data(), as: UTF8.self) }
                c.cancel()
            }
        }
        let ready = OSAllocatedUnfairLock(initialState: false)
        listener.stateUpdateHandler = { if case .ready = $0 { ready.withLock { $0 = true } } }
        listener.start(queue: queue)
        while !ready.withLock({ $0 }) { try await Task.sleep(for: .milliseconds(10)) }
        let port = listener.port!.rawValue
        let url = URL(string: "ws://127.0.0.1:\(port)/resources/abc123/netinput.pointer.sock")!
        _ = try? await NWWebSocketConnector().connect(to: url, trust: TVTrust(host: "127.0.0.1", pinnedFingerprint: nil), timeout: .seconds(2))
        try await Task.sleep(for: .milliseconds(200))
        listener.cancel()
        let request = try #require(captured.withLock { $0 })
        #expect(request.hasPrefix("GET /resources/abc123/netinput.pointer.sock HTTP/1.1\r\n"))
        #expect(!request.lowercased().contains("\norigin:"))
        #expect(request.lowercased().contains("upgrade: websocket"))
    }
}
