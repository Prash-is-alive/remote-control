import Foundation

public enum WebSocketMessage: Sendable, Equatable {
    case text(String)
    case data(Data)
}

/// One open WebSocket. `NWWebSocket` is the real one; tests use a scripted mock.
public protocol WebSocketTransport: AnyObject, Sendable {
    /// Sends a text frame.
    func send(_ text: String) async throws
    /// The next text or binary message. Control frames are handled underneath. Throws once the socket is closed.
    func receive() async throws -> WebSocketMessage
    /// Sends a ping and returns when the pong arrives. Callers put their own time limit on it.
    func ping() async throws
    /// Closes the socket (close frame if possible) and fails any pending `receive()`.
    func close()
}

/// Opens WebSockets. Injected so tests can hand back mocks.
public protocol WebSocketConnector: Sendable {
    /// Opens a WebSocket to `url` without an `Origin` header (the TV rejects one with "invalid origin").
    /// `trust` decides about the TV's self-signed certificate on `wss://`.
    func connect(to url: URL, trust: TVTrust, timeout: Duration) async throws -> any WebSocketTransport
}
