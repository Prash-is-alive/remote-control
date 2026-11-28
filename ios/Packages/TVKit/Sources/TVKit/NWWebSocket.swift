import Foundation
import Network
import Security
import os

/// Opens WebSockets with Network.framework (`NWProtocolWebSocket`).
///
/// * No `Origin` header is sent: Network.framework only sends headers it's given.
/// * Pings from the TV are answered automatically (`autoReplyPing`). The pointer socket relies on this:
///   the TV silently ignores input on a socket that stops answering its pings.
/// * For `wss://`, the TV's self-signed certificate is checked by `TVTrust` in a verify block set on
///   **this connection only**. No session-wide or app-wide trust override exists.
/// * App Transport Security doesn't apply to Network.framework, so the TV sockets need no ATS exception.
public struct NWWebSocketConnector: WebSocketConnector {
    public init() {}

    public func connect(to url: URL, trust: TVTrust, timeout: Duration) async throws -> any WebSocketTransport {
        let socket = NWWebSocket(url: url, trust: trust, timeout: timeout)
        try await socket.start(timeout: timeout)
        return socket
    }
}

final class NWWebSocket: WebSocketTransport, @unchecked Sendable {
    // NWConnection is internally synchronised on `queue`; the only mutable state of our own is behind a lock.
    private let connection: NWConnection
    private let queue: DispatchQueue
    private let trust: TVTrust
    private let closed = OSAllocatedUnfairLock(initialState: false)
    private static let log = Logger(subsystem: "TVKit", category: "websocket")

    init(url: URL, trust: TVTrust, timeout: Duration) {
        let queue = DispatchQueue(label: "TVKit.websocket")
        self.queue = queue
        self.trust = trust

        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true  // pointer moves are tiny and latency-sensitive
        tcp.connectionTimeout = max(1, Int(timeout.components.seconds))

        let parameters: NWParameters
        if url.scheme?.lowercased() == "wss" {
            let tls = NWProtocolTLS.Options()
            let host = url.host ?? ""
            sec_protocol_options_set_verify_block(
                tls.securityProtocolOptions,
                { _, secTrust, complete in
                    let serverTrust = sec_trust_copy_ref(secTrust).takeRetainedValue()
                    complete(trust.evaluate(serverTrust, requestedHost: host))
                },
                queue
            )
            parameters = NWParameters(tls: tls, tcp: tcp)
        } else {
            parameters = NWParameters(tls: nil, tcp: tcp)
        }

        let websocket = NWProtocolWebSocket.Options()
        websocket.autoReplyPing = true
        websocket.maximumMessageSize = 4 << 20
        parameters.defaultProtocolStack.applicationProtocols.insert(websocket, at: 0)

        connection = NWConnection(to: .url(url), using: parameters)
    }

    func start(timeout: Duration) async throws {
        let connection = self.connection
        let trust = self.trust
        let closed = self.closed
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
            let once = ResumeOnce(continuation)
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    once.resume(.success(()))
                case .waiting(let error):
                    // TCP refused, no route, or iOS denied local network access. Fail now instead of
                    // letting Network.framework wait for the path to change.
                    once.resume(.failure(SocketFailure(
                        error: Self.map(error, connection: connection, trust: trust), detail: Self.describe(error))))
                    connection.cancel()
                case .failed(let error):
                    once.resume(.failure(SocketFailure(
                        error: Self.map(error, connection: connection, trust: trust), detail: Self.describe(error))))
                    closed.withLock { $0 = true }
                case .cancelled:
                    once.resume(.failure(SocketFailure(error: .unreachable, detail: "cancelled")))
                    closed.withLock { $0 = true }
                default:
                    break
                }
            }
            connection.start(queue: queue)
            let seconds = Double(timeout.components.seconds) + Double(timeout.components.attoseconds) / 1e18
            queue.asyncAfter(deadline: .now() + seconds) {
                if once.resume(.failure(SocketFailure(error: .unreachable, detail: "timed out"))) { connection.cancel() }
            }
        }
    }

    /// Readable text for an NWError, e.g. "POSIX 61: Connection refused" or "TLS -9807".
    static func describe(_ error: NWError) -> String {
        switch error {
        case .posix(let code): "POSIX \(code.rawValue): \(String(cString: strerror(code.rawValue)))"
        case .tls(let status): "TLS \(status): \((SecCopyErrorMessageString(status, nil) as String?) ?? "")"
        case .dns(let code): "DNS \(code)"
        default: String(describing: error)
        }
    }

    static func map(_ error: NWError, connection: NWConnection, trust: TVTrust) -> TVError {
        if trust.rejectedForPinMismatch { return .certificateChanged }
        if connection.currentPath?.unsatisfiedReason == .localNetworkDenied { return .localNetworkDenied }
        if case .dns(let code) = error, code == DNSServiceErrorType(kDNSServiceErr_PolicyDenied) {
            return .localNetworkDenied
        }
        log.info("WebSocket failed: \(String(describing: error), privacy: .public)")
        return .unreachable
    }

    func send(_ text: String) async throws {
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "text", metadata: [metadata])
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
            connection.send(
                content: Data(text.utf8), contentContext: context, isComplete: true,
                completion: .contentProcessed { error in
                    if let error { continuation.resume(throwing: error) } else { continuation.resume() }
                })
        }
    }

    func receive() async throws -> WebSocketMessage {
        while true {
            let (data, opcode) = try await receiveFrame()
            switch opcode {
            case .text: return .text(String(decoding: data, as: UTF8.self))
            case .binary: return .data(data)
            case .close: throw TVError.connectionLost
            default: continue  // ping/pong/continuation are handled by Network.framework
            }
        }
    }

    private func receiveFrame() async throws -> (Data, NWProtocolWebSocket.Opcode) {
        try await withCheckedThrowingContinuation { continuation in
            connection.receiveMessage { content, context, _, error in
                if let error {
                    continuation.resume(throwing: error)
                    return
                }
                guard
                    let metadata = context?.protocolMetadata(definition: NWProtocolWebSocket.definition)
                        as? NWProtocolWebSocket.Metadata
                else {
                    continuation.resume(throwing: TVError.connectionLost)  // end of stream
                    return
                }
                continuation.resume(returning: (content ?? Data(), metadata.opcode))
            }
        }
    }

    func ping() async throws {
        let queue = self.queue
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
            let once = ResumeOnce(continuation)
            let metadata = NWProtocolWebSocket.Metadata(opcode: .ping)
            metadata.setPongHandler(queue) { error in
                once.resume(error.map { .failure($0) } ?? .success(()))
            }
            let context = NWConnection.ContentContext(identifier: "ping", metadata: [metadata])
            connection.send(
                content: Data(), contentContext: context, isComplete: true,
                completion: .contentProcessed { error in
                    if let error { once.resume(.failure(error)) }
                })
        }
    }

    func close() {
        let first = closed.withLock { wasClosed in
            defer { wasClosed = true }
            return !wasClosed
        }
        guard first else {
            connection.cancel()
            return
        }
        let connection = self.connection
        guard connection.state == .ready else {
            connection.cancel()
            return
        }
        let metadata = NWProtocolWebSocket.Metadata(opcode: .close)
        metadata.closeCode = .protocolCode(.normalClosure)
        let context = NWConnection.ContentContext(identifier: "close", metadata: [metadata])
        connection.send(
            content: nil, contentContext: context, isComplete: true,
            completion: .contentProcessed { _ in connection.cancel() })
        // Don't wait on a TV that has already vanished.
        queue.asyncAfter(deadline: .now() + 0.3) { connection.cancel() }
    }
}

/// Resumes a continuation at most once, from whichever callback gets there first.
final class ResumeOnce<T: Sendable>: Sendable {
    private let continuation: OSAllocatedUnfairLock<CheckedContinuation<T, any Error>?>

    init(_ continuation: CheckedContinuation<T, any Error>) {
        self.continuation = OSAllocatedUnfairLock(initialState: continuation)
    }

    /// Returns true if this call resumed it.
    @discardableResult
    func resume(_ result: Result<T, any Error>) -> Bool {
        let taken = continuation.withLock { stored in
            defer { stored = nil }
            return stored
        }
        taken?.resume(with: result)
        return taken != nil
    }
}
