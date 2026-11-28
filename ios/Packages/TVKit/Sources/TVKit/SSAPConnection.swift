import Foundation
import os

public struct SSAPConfiguration: Sendable, Equatable {
    public var host: String
    /// 3001 is the secure socket; newer firmware refuses plain ws:// on 3000.
    public var port: Int
    public var secure: Bool
    public var connectTimeout: Duration = .seconds(5)
    public var requestTimeout: Duration = .seconds(6)
    /// Time to press "Allow" on the TV.
    public var pairingTimeout: Duration = .seconds(60)
    /// A TV that powers off vanishes without closing the socket, so silence is the only signal:
    /// ping after `idlePing` of quiet, give up after `deadAfter` with nothing received (not even a pong).
    public var idlePing: Duration = .seconds(5)
    public var deadAfter: Duration = .seconds(12)

    public init(host: String, port: Int = 3001, secure: Bool = true) {
        self.host = host
        self.port = port
        self.secure = secure
    }

    public var url: URL {
        let hostPart = host.contains(":") ? "[\(host)]" : host  // IPv6 literal
        return URL(string: "\(secure ? "wss" : "ws")://\(hostPart):\(port)/")!
    }
}

public enum SSAPEvent: Sendable, Equatable {
    case connected
    case disconnected(TVError)
    /// The TV is showing its "Allow" prompt.
    case pairingPrompt
    case paired
    case unpaired
    case subscription(uri: String, payload: JSONValue)
}

/// The main SSAP socket to the TV (port of `backend/tv/connection.py`).
///
/// One reader task receives every message and hands it to the request waiting for that id, or emits it
/// as a subscription event. A request the TV never answers fails on its own after `requestTimeout`
/// without dropping the connection. Subscriptions are re-sent after every reconnect.
public actor SSAPConnection {
    public nonisolated let configuration: SSAPConfiguration
    /// Connection, pairing and subscription events, in order. One consumer.
    public nonisolated let events: AsyncStream<SSAPEvent>
    private let eventSink: AsyncStream<SSAPEvent>.Continuation
    private let connector: any WebSocketConnector
    private let store: any PairingStore
    private let log = Logger(subsystem: "TVKit", category: "ssap")

    private var socket: (any WebSocketTransport)?
    private var connecting: Task<Void, any Error>?
    private var connectingSocket: (any WebSocketTransport)?
    private var generation = 0
    private var pending: [String: CheckedContinuation<SSAPIncoming, any Error>] = [:]
    private var timeouts: [String: Task<Void, Never>] = [:]
    private var subscriptions: [String: (uri: String, payload: JSONValue?)] = [:]
    private var nextID = 1
    private var holdUntil: ContinuousClock.Instant?
    private var signedManifest = true
    private var lastReceived = ContinuousClock.now
    private var pingInFlight = false
    private var keepAlive: Task<Void, Never>?
    private var clientKey: String?
    private var pin: String?
    private var trust: TVTrust
    public private(set) var lastError: TVError?

    public init(
        configuration: SSAPConfiguration,
        connector: any WebSocketConnector = NWWebSocketConnector(),
        store: any PairingStore
    ) {
        self.configuration = configuration
        self.connector = connector
        self.store = store
        clientKey = store.clientKey(for: configuration.host)
        pin = store.certificatePin(for: configuration.host)
        trust = TVTrust(host: configuration.host, pinnedFingerprint: pin)
        (events, eventSink) = AsyncStream.makeStream(of: SSAPEvent.self, bufferingPolicy: .unbounded)
    }

    deinit {
        eventSink.finish()
    }

    // MARK: State

    public var isConnected: Bool { socket != nil }
    public var isPaired: Bool { clientKey != nil }
    /// True for a short while after the TV was turned off.
    public var isHolding: Bool { holdUntil.map { ContinuousClock.now < $0 } ?? false }

    /// Trust for other connections to the same TV (pointer socket, icons), with the current pin.
    public func currentTrust() -> TVTrust { TVTrust(host: configuration.host, pinnedFingerprint: pin) }

    // MARK: Connect and pair

    /// Connects and authenticates with the stored key. Never shows a pairing prompt: without a key it
    /// throws `.notPaired` (pairing only starts from `pair()`).
    public func connect() async throws {
        try await connect(allowPairing: false)
    }

    /// Shows the "Allow" prompt on the TV and waits (up to `pairingTimeout`) for it to be accepted.
    public func pair() async throws {
        if socket != nil, clientKey != nil { return }
        if let connecting { _ = try? await connecting.value }
        if socket != nil, clientKey != nil { return }
        try await connect(allowPairing: true)
    }

    private func connect(allowPairing: Bool) async throws {
        if socket != nil { return }
        if let connecting {
            try await connecting.value
            return
        }
        if isHolding {
            lastError = .turningOff
            throw TVError.turningOff
        }
        if !allowPairing, clientKey == nil {
            lastError = .notPaired
            throw TVError.notPaired
        }
        let task = Task { try await self.open(allowPairing: allowPairing) }
        connecting = task
        defer { connecting = nil }
        do {
            try await task.value
        } catch {
            let failure = TVError(error)
            lastError = failure
            throw failure
        }
    }

    private func open(allowPairing: Bool) async throws {
        generation += 1
        let attempt = generation
        let trust = TVTrust(host: configuration.host, pinnedFingerprint: pin)
        self.trust = trust

        let s: any WebSocketTransport
        do {
            s = try await connector.connect(to: configuration.url, trust: trust, timeout: configuration.connectTimeout)
        } catch {
            throw trust.rejectedForPinMismatch ? TVError.certificateChanged : TVError(error)
        }
        connectingSocket = s
        defer { connectingSocket = nil }

        do {
            try await register(on: s, allowPairing: allowPairing)
        } catch {
            s.close()
            throw error
        }
        guard attempt == generation else {
            s.close()  // disconnect() was called meanwhile
            throw TVError.connectionLost
        }
        // Trust on first use: pin the certificate the TV presented when pairing succeeded.
        if pin == nil, let fingerprint = trust.observedFingerprint {
            pin = fingerprint
            do { try store.setCertificatePin(fingerprint, for: configuration.host) } catch {
                log.error("Could not save certificate pin: \(String(describing: error), privacy: .public)")
            }
        }

        socket = s
        lastError = nil
        lastReceived = .now
        Task { await self.readLoop(s) }
        keepAlive = Task { await self.keepAliveLoop(s) }
        log.info("Connected to TV")
        for (id, subscription) in subscriptions {
            sendSubscribe(id: id, uri: subscription.uri, payload: subscription.payload, on: s)
        }
        eventSink.yield(.connected)
    }

    /// The pairing handshake, before the reader starts (port of `_register`).
    private func register(on s: any WebSocketTransport, allowPairing: Bool) async throws {
        try await s.send(Registration.message(clientKey: clientKey, signed: signedManifest).encodedString())
        var reply = try await receiveHandshake(s, timeout: configuration.requestTimeout)
        if reply.type == "error", signedManifest {
            log.info("TV rejected the signed manifest, retrying unsigned")
            signedManifest = false
            try await s.send(Registration.message(clientKey: clientKey, signed: false).encodedString())
            reply = try await receiveHandshake(s, timeout: configuration.requestTimeout)
        }

        if reply.type == "response", reply.payload["pairingType"]?.stringValue == "PROMPT" {
            guard allowPairing else {
                // The TV no longer accepts our key and is asking to pair. Forget the key, so the
                // reconnect loop stops; pairing again starts from Settings.
                forgetKey()
                throw TVError.notPaired
            }
            eventSink.yield(.pairingPrompt)
            do {
                reply = try await receiveHandshake(s, timeout: configuration.pairingTimeout)
            } catch is HandshakeTimeout {
                throw TVError.pairingTimedOut(seconds: Int(configuration.pairingTimeout.components.seconds))
            }
        }

        if reply.type == "error" {
            let error = reply.error ?? ""
            let lower = error.lowercased()
            if lower.contains("denied") || lower.contains("reject") || error.contains("403") {
                throw TVError.pairingDeclined
            }
            throw TVError.pairingFailed(error.isEmpty ? "unknown error" : error)
        }
        if reply.type == "registered", let key = reply.payload["client-key"]?.stringValue, key != clientKey {
            clientKey = key
            do { try store.setClientKey(key, for: configuration.host) } catch {
                log.error("Could not save the pairing key: \(String(describing: error), privacy: .public)")
            }
            log.info("Paired with TV, key saved to the Keychain")
            eventSink.yield(.paired)
        }
        guard clientKey != nil else { throw TVError.pairingFailed("TV did not return a client key") }
    }

    private struct HandshakeTimeout: Error {}

    /// The next JSON message, or `HandshakeTimeout` (which also closes the socket).
    private nonisolated func receiveHandshake(_ s: any WebSocketTransport, timeout: Duration) async throws
        -> SSAPIncoming
    {
        let timedOut = OSAllocatedUnfairLock(initialState: false)
        do {
            return try await withThrowingTaskGroup(of: SSAPIncoming.self) { group in
                group.addTask {
                    while true {
                        if case .text(let text) = try await s.receive(), let json = try? JSONValue.decode(text) {
                            return SSAPIncoming(json)
                        }
                    }
                }
                group.addTask {
                    try await Task.sleep(for: timeout)
                    timedOut.withLock { $0 = true }
                    s.close()  // unblocks receive()
                    throw HandshakeTimeout()
                }
                defer { group.cancelAll() }
                return try await group.next()!
            }
        } catch {
            if timedOut.withLock({ $0 }) { throw HandshakeTimeout() }
            throw error
        }
    }

    /// Drops the connection. Pending requests fail; subscriptions are kept for the next connect.
    public func disconnect(reason: TVError = .connectionLost) {
        generation += 1
        connecting?.cancel()
        connectingSocket?.close()
        if let socket { drop(socket, reason: reason) }
    }

    /// Forget this remote: drop the connection and delete the key and pinned certificate.
    /// The next pairing shows the "Allow" prompt again.
    public func unpair() {
        disconnect(reason: .notPaired)
        forgetKey()
        pin = nil
        try? store.setCertificatePin(nil, for: configuration.host)
        signedManifest = true
        lastError = .notPaired
    }

    private func forgetKey() {
        clientKey = nil
        try? store.setClientKey(nil, for: configuration.host)
        eventSink.yield(.unpaired)
    }

    /// Accept whatever certificate the TV presents next (after the user confirmed a certificate change).
    public func trustNewCertificate() {
        pin = nil
        try? store.setCertificatePin(nil, for: configuration.host)
        if lastError == .certificateChanged { lastError = nil }
    }

    /// Refuse to reconnect for a while. A TV that is shutting down stays reachable for several seconds
    /// after turnOff, and a connection made then would just go stale.
    public func holdOff(_ duration: Duration) {
        holdUntil = .now + duration
    }

    public func releaseHold() {
        holdUntil = nil
    }

    // MARK: Reader and keep-alive

    private func readLoop(_ s: any WebSocketTransport) async {
        var reason = TVError.connectionLost
        do {
            while true {
                let message = try await s.receive()
                guard socket === s else { return }
                lastReceived = .now
                guard case .text(let text) = message, let json = try? JSONValue.decode(text) else { continue }
                dispatch(SSAPIncoming(json))
            }
        } catch {
            reason = TVError(error)
        }
        drop(s, reason: reason)
    }

    private func dispatch(_ message: SSAPIncoming) {
        guard let id = message.id else { return }
        if let continuation = pending.removeValue(forKey: id) {
            timeouts.removeValue(forKey: id)?.cancel()
            continuation.resume(returning: message)
            return
        }
        guard let subscription = subscriptions[id] else { return }
        if let failure = message.failure {
            log.warning("Subscription to \(subscription.uri, privacy: .public) failed: \(failure, privacy: .public)")
            return
        }
        eventSink.yield(.subscription(uri: subscription.uri, payload: message.payload))
    }

    private func keepAliveLoop(_ s: any WebSocketTransport) async {
        let tick = min(configuration.idlePing, .seconds(1))
        while !Task.isCancelled {
            do { try await Task.sleep(for: tick) } catch { return }
            guard socket === s else { return }
            let silent = ContinuousClock.now - lastReceived
            if silent > configuration.deadAfter {
                drop(s, reason: .unreachable)
                return
            }
            if silent >= configuration.idlePing, !pingInFlight {
                pingInFlight = true
                Task {
                    if (try? await s.ping()) != nil { self.markReceived(s) }
                    self.pingFinished()
                }
            }
        }
    }

    private func markReceived(_ s: any WebSocketTransport) {
        if socket === s { lastReceived = .now }
    }

    private func pingFinished() {
        pingInFlight = false
    }

    private func drop(_ s: any WebSocketTransport, reason: TVError) {
        guard socket === s else { return }  // already replaced by a newer connection
        socket = nil
        lastError = reason
        keepAlive?.cancel()
        keepAlive = nil
        pingInFlight = false
        s.close()
        let waiting = pending
        pending.removeAll()
        timeouts.values.forEach { $0.cancel() }
        timeouts.removeAll()
        for continuation in waiting.values {
            continuation.resume(throwing: reason)
        }
        log.warning("TV connection lost: \(reason.message, privacy: .public)")
        eventSink.yield(.disconnected(reason))
    }

    // MARK: Requests and subscriptions

    private struct SendFailure: Error {
        let error: TVError
    }

    /// Sends an `ssap://` request and returns the response payload (port of `request()`).
    /// Connects first if needed; a socket found dead while sending is replaced once and the request retried.
    @discardableResult
    public func request(_ uri: String, _ payload: JSONValue? = nil, timeout: Duration? = nil) async throws
        -> JSONValue
    {
        var lastFailure: TVError = .connectionLost
        for _ in 0..<2 {
            try await connect()
            guard let s = socket else { throw lastError ?? .connectionLost }
            let id = "req_\(nextID)"
            nextID += 1
            let text = try SSAPMessage.request(id: id, uri: uri, payload: payload).encodedString()
            let limit = timeout ?? configuration.requestTimeout
            let reply: SSAPIncoming
            do {
                reply = try await withCheckedThrowingContinuation { continuation in
                    pending[id] = continuation
                    timeouts[id] = Task {
                        do { try await Task.sleep(for: limit) } catch { return }
                        self.expire(id, uri: uri)
                    }
                    Task { await self.transmit(text, id: id, on: s) }
                }
            } catch let failure as SendFailure {
                lastFailure = failure.error
                continue  // the socket was dead: reconnect once and retry
            }
            if let failure = reply.failure { throw TVError.tv(failure) }
            return reply.payload
        }
        throw lastFailure
    }

    private func transmit(_ text: String, id: String, on s: any WebSocketTransport) async {
        do {
            try await s.send(text)
        } catch {
            let failure = TVError(error)
            if let continuation = pending.removeValue(forKey: id) {
                timeouts.removeValue(forKey: id)?.cancel()
                continuation.resume(throwing: SendFailure(error: failure))
            }
            drop(s, reason: failure)
        }
    }

    private func expire(_ id: String, uri: String) {
        timeouts[id] = nil
        pending.removeValue(forKey: id)?.resume(throwing: TVError.timeout(uri))
    }

    /// Delivers the value now (once connected) and every time it changes, as `.subscription` events.
    /// Survives reconnects. Returns the subscription id.
    @discardableResult
    public func subscribe(_ uri: String, payload: JSONValue? = nil) -> String {
        let id = "sub_\(nextID)"
        nextID += 1
        subscriptions[id] = (uri, payload)
        if let socket { sendSubscribe(id: id, uri: uri, payload: payload, on: socket) }
        return id
    }

    private func sendSubscribe(id: String, uri: String, payload: JSONValue?, on s: any WebSocketTransport) {
        guard let text = try? SSAPMessage.subscribe(id: id, uri: uri, payload: payload).encodedString() else { return }
        let log = self.log
        Task {
            do { try await s.send(text) } catch {
                log.warning("Could not subscribe to \(uri, privacy: .public)")
            }
        }
    }
}
