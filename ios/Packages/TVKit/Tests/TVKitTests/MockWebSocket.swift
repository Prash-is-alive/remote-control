import Foundation
import os
@testable import TVKit

/// A scripted WebSocket. `onSend` decides what the "TV" answers to each message the client sends.
final class MockWebSocket: WebSocketTransport {
    struct State {
        var inbox: [WebSocketMessage] = []
        var waiter: CheckedContinuation<WebSocketMessage, any Error>?
        var sent: [String] = []
        var closed = false
        var pings = 0
        var sendsFail = false
    }

    private let state = OSAllocatedUnfairLock(initialState: State())
    /// Called for every text the client sends; return the replies to deliver.
    let onSend: @Sendable (String) -> [String]
    let answerPings: Bool

    init(answerPings: Bool = true, onSend: @escaping @Sendable (String) -> [String] = { _ in [] }) {
        self.onSend = onSend
        self.answerPings = answerPings
    }

    /// From now on every send fails, but the socket isn't closed (a half-dead TCP connection).
    func breakSends() {
        state.withLock { $0.sendsFail = true }
    }

    var sent: [String] { state.withLock { $0.sent } }
    var sentJSON: [JSONValue] { sent.compactMap { try? JSONValue.decode($0) } }
    var isClosed: Bool { state.withLock { $0.closed } }
    var pings: Int { state.withLock { $0.pings } }

    /// Delivers a message from the "TV".
    func deliver(_ text: String) {
        let waiter = state.withLock { s -> CheckedContinuation<WebSocketMessage, any Error>? in
            guard !s.closed else { return nil }
            if let w = s.waiter {
                s.waiter = nil
                return w
            }
            s.inbox.append(.text(text))
            return nil
        }
        waiter?.resume(returning: .text(text))
    }

    func deliver(_ json: JSONValue) {
        deliver(try! json.encodedString())
    }

    func send(_ text: String) async throws {
        let failed = state.withLock { $0.closed || $0.sendsFail }
        if failed { throw TVError.connectionLost }
        // Replies first, then record: a test that sees the message in `sent` can rely on the replies
        // already being queued (otherwise a test could inject a message ahead of them).
        for reply in onSend(text) { deliver(reply) }
        state.withLock { $0.sent.append(text) }
    }

    func receive() async throws -> WebSocketMessage {
        try await withCheckedThrowingContinuation { continuation in
            let result = state.withLock { s -> Result<WebSocketMessage, any Error>? in
                if !s.inbox.isEmpty { return .success(s.inbox.removeFirst()) }
                if s.closed { return .failure(TVError.connectionLost) }
                s.waiter = continuation
                return nil
            }
            if let result { continuation.resume(with: result) }
        }
    }

    func ping() async throws {
        state.withLock { $0.pings += 1 }
        if !answerPings { try await Task.sleep(for: .seconds(3600)) }
    }

    func close() {
        let waiter = state.withLock { s -> CheckedContinuation<WebSocketMessage, any Error>? in
            s.closed = true
            defer { s.waiter = nil }
            return s.waiter
        }
        waiter?.resume(throwing: TVError.connectionLost)
    }
}

/// Hands out sockets made by `make`, recording the URLs asked for.
final class MockConnector: WebSocketConnector {
    private let state = OSAllocatedUnfairLock(initialState: (urls: [URL](), sockets: [MockWebSocket]()))
    let make: @Sendable (URL) throws -> MockWebSocket

    init(make: @escaping @Sendable (URL) throws -> MockWebSocket) {
        self.make = make
    }

    var urls: [URL] { state.withLock { $0.urls } }
    var sockets: [MockWebSocket] { state.withLock { $0.sockets } }

    func connect(to url: URL, trust: TVTrust, timeout: Duration) async throws -> any WebSocketTransport {
        state.withLock { $0.urls.append(url) }
        let socket = try make(url)
        state.withLock { $0.sockets.append(socket) }
        return socket
    }
}

/// Builds TV replies.
enum TVReply {
    static func registered(key: String = "key-1") -> String {
        try! (["id": "register_0", "type": "registered", "payload": ["client-key": .string(key)]] as JSONValue).encodedString()
    }

    static let prompt = try! (["id": "register_0", "type": "response", "payload": ["pairingType": "PROMPT", "returnValue": true]] as JSONValue).encodedString()

    static func error(_ id: String, _ text: String) -> String {
        try! (["id": .string(id), "type": "error", "error": .string(text), "payload": [:]] as JSONValue).encodedString()
    }

    static func response(_ id: String, _ payload: JSONValue) -> String {
        try! (["id": .string(id), "type": "response", "payload": payload] as JSONValue).encodedString()
    }
}

extension String {
    var json: JSONValue { (try? JSONValue.decode(self)) ?? .null }
}

/// Polls until `condition` holds (or fails the wait after `timeout`).
func eventually(timeout: Duration = .seconds(3), _ condition: @Sendable () async -> Bool) async -> Bool {
    let deadline = ContinuousClock.now + timeout
    while ContinuousClock.now < deadline {
        if await condition() { return true }
        try? await Task.sleep(for: .milliseconds(10))
    }
    return await condition()
}

/// Fast timeouts for tests.
func testSSAPConfig(host: String = "10.0.0.2") -> SSAPConfiguration {
    var c = SSAPConfiguration(host: host)
    c.connectTimeout = .seconds(2)
    c.requestTimeout = .milliseconds(300)
    c.pairingTimeout = .milliseconds(400)
    c.idlePing = .milliseconds(100)
    c.deadAfter = .milliseconds(400)
    return c
}
