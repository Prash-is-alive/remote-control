import Foundation
import os

/// Remote buttons the TV accepts on the pointer socket (`ALLOWED_BUTTONS` in `backend/api/remote.py`).
public enum RemoteButton: String, Sendable, CaseIterable, Hashable {
    case up = "UP", down = "DOWN", left = "LEFT", right = "RIGHT", enter = "ENTER"
    case back = "BACK", home = "HOME", menu = "MENU", exit = "EXIT", info = "INFO"
    case mute = "MUTE", volumeUp = "VOLUMEUP", volumeDown = "VOLUMEDOWN"
    case channelUp = "CHANNELUP", channelDown = "CHANNELDOWN"
    case play = "PLAY", pause = "PAUSE", stop = "STOP", rewind = "REWIND", fastForward = "FASTFORWARD"
    case red = "RED", green = "GREEN", yellow = "YELLOW", blue = "BLUE"
    case asterisk = "ASTERISK", cc = "CC", dash = "DASH", guide = "GUIDE", list = "LIST"
    case digit0 = "0", digit1 = "1", digit2 = "2", digit3 = "3", digit4 = "4"
    case digit5 = "5", digit6 = "6", digit7 = "7", digit8 = "8", digit9 = "9"

    public static func digit(_ n: Int) -> RemoteButton? { RemoteButton(rawValue: String(n)) }
}

/// One message on the pointer socket, in the TV's line format (`backend/tv/pointer.py`).
/// Deltas are clamped like `backend/api/live.py`: moves to ±500, scrolls to ±200.
public enum PointerMessage: Sendable, Equatable {
    case button(RemoteButton)
    case move(dx: Int, dy: Int)
    case click
    case scroll(dx: Int, dy: Int)

    public var text: String {
        switch self {
        case .button(let button): "type:button\nname:\(button.rawValue)\n\n"
        case .move(let dx, let dy): "type:move\ndx:\(dx.clamped(-500, 500))\ndy:\(dy.clamped(-500, 500))\ndown:0\n\n"
        case .click: "type:click\n\n"
        case .scroll(let dx, let dy): "type:scroll\ndx:\(dx.clamped(-200, 200))\ndy:\(dy.clamped(-200, 200))\n\n"
        }
    }

    /// Two consecutive moves (or scrolls) collapse into one when the sum still fits, so a slow network
    /// sends fewer, bigger moves instead of falling behind the finger.
    public func merged(with next: PointerMessage) -> PointerMessage? {
        switch (self, next) {
        case let (.move(ax, ay), .move(bx, by)) where abs(ax + bx) <= 500 && abs(ay + by) <= 500:
            .move(dx: ax + bx, dy: ay + by)
        case let (.scroll(ax, ay), .scroll(bx, by)) where abs(ax + bx) <= 200 && abs(ay + by) <= 200:
            .scroll(dx: ax + bx, dy: ay + by)
        default:
            nil
        }
    }
}

extension Int {
    func clamped(_ low: Int, _ high: Int) -> Int { Swift.max(low, Swift.min(high, self)) }
}

/// The TV's second "pointer input" socket: buttons, pointer moves, clicks and scrolling.
///
/// Handshake (exactly as the backend): ask the main socket for
/// `com.webos.service.networkinput/getPointerInputSocket`, which returns `socketPath` (a ws:// or wss://
/// URL that changes every session), open a WebSocket to it without an Origin header, and send text frames.
/// Opened lazily, reopened once if a send fails. A drain loop keeps reading so the TV's pings (about every
/// 45 s) are answered; a socket that stops answering is silently ignored by the TV.
public actor PointerSocket {
    private let connector: any WebSocketConnector
    private let socketURL: @Sendable () async throws -> URL
    private let trust: @Sendable () async -> TVTrust
    private var socket: (any WebSocketTransport)?
    private var opening: Task<any WebSocketTransport, any Error>?
    private let log = Logger(subsystem: "TVKit", category: "pointer")
    /// The last few things that happened to the socket, newest last (Settings → Diagnostics).
    public private(set) var events: [String] = []

    private func note(_ text: String) {
        let time = Date.now.formatted(date: .omitted, time: .standard)
        events.append("\(time)  \(text)")
        if events.count > 12 { events.removeFirst(events.count - 12) }
        log.info("\(text, privacy: .public)")
    }

    public init(
        connector: any WebSocketConnector,
        socketURL: @escaping @Sendable () async throws -> URL,
        trust: @escaping @Sendable () async -> TVTrust
    ) {
        self.connector = connector
        self.socketURL = socketURL
        self.trust = trust
    }

    public var isOpen: Bool { socket != nil }

    public func send(_ message: PointerMessage) async throws {
        for attempt in 0..<2 {
            let s: any WebSocketTransport
            do {
                s = try await openIfNeeded()
            } catch TVError.pointer(let detail) where attempt == 0 {
                // Opening the socket itself failed (seen once as a 5 s TLS stall right after an app launch on
                // the TV): ask the TV for a fresh path and try once more before reporting it.
                note("retrying after: \(detail)")
                continue
            }  // other errors (a failing SSAP request, not paired) propagate as is
            do {
                try await s.send(message.text)
                return
            } catch {
                note("send failed: \(Self.detail(error))")
                close(s)
                if attempt == 1 { throw TVError.pointer("sending failed (\(Self.detail(error)))") }
            }
        }
    }

    /// Opens the socket ahead of the first press, so it doesn't wait on a fresh TLS handshake. Errors are
    /// ignored here: the next `send` retries and reports them.
    public func prewarm() async {
        _ = try? await openIfNeeded()
    }

    private func openIfNeeded() async throws -> any WebSocketTransport {
        if let socket { return socket }
        if let opening { return try await opening.value }
        let connector = self.connector
        let socketURL = self.socketURL
        let trust = self.trust
        let task = Task<any WebSocketTransport, any Error> {
            let url = try await socketURL()
            self.note("TV gave \(Self.redacted(url))")
            do {
                return try await connector.connect(to: url, trust: await trust(), timeout: .seconds(5))
            } catch {
                self.note("open failed: \(Self.detail(error))")
                throw TVError.pointer("couldn't open \(Self.redacted(url)) (\(Self.detail(error)))")
            }
        }
        opening = task
        defer { opening = nil }
        let s = try await task.value
        socket = s
        note("opened")
        Task { await self.drain(s) }
        return s
    }

    /// scheme://host:port/…, without the session-specific path.
    static func redacted(_ url: URL) -> String {
        "\(url.scheme ?? "?")://\(url.host ?? "?"):\(url.port.map(String.init) ?? "default")\(url.path.isEmpty ? "" : "/…")"
    }

    static func detail(_ error: any Error) -> String {
        if let failure = error as? SocketFailure { return failure.detail }
        if let tv = error as? TVError { return tv.message }
        return String(describing: error)
    }

    private func drain(_ s: any WebSocketTransport) async {
        do {
            while true { _ = try await s.receive() }
        } catch {
            if socket === s {
                note("closed by the TV (\(Self.detail(error))); reopens on next use")
                close(s)
            }
        }
    }

    private func close(_ s: any WebSocketTransport) {
        s.close()
        if socket === s { socket = nil }
    }

    /// Closes the socket. Called whenever the main connection drops, since the path changes every session.
    public func close() {
        opening?.cancel()
        if let socket { close(socket) }
    }
}

/// Socket path from a `getPointerInputSocket` reply, with a missing port filled in (see `fillingMissingPort`).
public func pointerSocketURL(from payload: JSONValue, mainPort: Int? = nil, mainSecure: Bool = true) throws -> URL {
    guard let path = payload["socketPath"]?.stringValue, let url = URL(string: path),
        let scheme = url.scheme?.lowercased(), scheme == "ws" || scheme == "wss"
    else {
        throw TVError.tv("The TV didn't provide a pointer socket")
    }
    return fillingMissingPort(url, mainPort: mainPort, mainSecure: mainSecure)
}

/// Some webOS versions (seen on webOS 4.x/5) build the URLs they hand out (pointer socket, app and input
/// icons) from the `Host:` header of the main connection. Network.framework sends that header without the
/// port, so the TV answers e.g. `wss://192.168.1.106/resources/…/netinput.pointer.sock` or
/// `https://192.168.1.106/resources/…/SMALL_APP_ICON.png`: ports 443/80, where nothing listens.
/// A missing port becomes the main connection's port when the security matches, otherwise the webOS default
/// (3001 for wss/https, 3000 for ws/http). URLs that carry a port are returned unchanged.
public func fillingMissingPort(_ url: URL, mainPort: Int? = nil, mainSecure: Bool = true) -> URL {
    guard var components = URLComponents(url: url, resolvingAgainstBaseURL: false), components.port == nil,
        let scheme = components.scheme?.lowercased()
    else { return url }
    let secure = scheme == "wss" || scheme == "https"
    guard secure || scheme == "ws" || scheme == "http" else { return url }
    if let mainPort, secure == mainSecure {
        components.port = mainPort
    } else {
        components.port = secure ? 3001 : 3000
    }
    return components.url ?? url
}
