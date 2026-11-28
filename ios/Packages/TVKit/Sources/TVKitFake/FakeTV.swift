import Foundation
import Network
import os
import TVKit

/// A fake LG webOS TV: a real WebSocket server on 127.0.0.1 that speaks enough SSAP for the app and the
/// tests. It pairs, answers requests, pushes subscription updates, hands out a pointer socket and records
/// what it was sent. Plain ws:// only (no TLS).
public final class FakeTV: Sendable {
    public struct Options: Sendable {
        public var clientKey = "fake-client-key"
        /// What happens when a remote without the right key registers.
        public var pairing: Pairing = .accept(after: .milliseconds(50))
        /// Reply to the signed manifest with an error, like some firmware does.
        public var rejectSignedManifest = false
        /// Requests the TV never answers.
        public var ignoredURIs: Set<String> = []
        public var answerPings = true
        public var modelName = "OLED55C1 (demo)"

        public enum Pairing: Sendable {
            case accept(after: Duration)
            case decline(after: Duration)
            case ignore
        }

        public init() {}
    }

    public struct State: Sendable {
        public var power = "Active"
        public var volume = 12
        public var muted = false
        public var foreground = "netflix"
        public var homeShowing = false
        public var text = ""
        public var toasts: [String] = []
        public var requests: [String] = []
        public var registrations: [JSONValue] = []
        public var pointerMessages: [String] = []
        public var clientHeaders: [[String: String]] = []
        public var subscriptions: [String: [String]] = [:]  // uri -> subscription ids
        public var silent = false
    }

    public let port: UInt16
    public let pointerPort: UInt16
    public let options: Options
    private let listener: NWListener
    private let pointerListener: NWListener
    private let queue: DispatchQueue
    private let lock: OSAllocatedUnfairLock<Internal>

    struct Internal: Sendable {
        var state = State()
        var connections: [ObjectIdentifier: NWConnection] = [:]
        var options: Options
    }

    public var state: State { lock.withLock { $0.state } }

    public static let apps: [JSONValue] = [
        ["id": "netflix", "title": "Netflix", "bgColor": "#000000"],
        ["id": "youtube.leanback.v4", "title": "YouTube", "bgColor": "#282828"],
        ["id": "amazon", "title": "Prime Video", "bgColor": "#1A242F"],
        ["id": "com.webos.app.browser", "title": "Web Browser", "systemApp": true],
        ["id": "spotify-beehive", "title": "Spotify", "bgColor": "#121212"],
        ["id": "com.webos.app.livetv", "title": "Live TV", "systemApp": true],
        ["id": "com.webos.app.photovideo", "title": "Photo & Video", "systemApp": true],
        ["id": "com.webos.app.music", "title": "Music", "systemApp": true],
    ]
    public static let inputs: [JSONValue] = [
        ["id": "HDMI_1", "label": "HDMI 1", "connected": true, "appId": "com.webos.app.hdmi1"],
        ["id": "HDMI_2", "label": "HDMI 2", "connected": false, "appId": "com.webos.app.hdmi2"],
        ["id": "HDMI_3", "label": "PlayStation", "connected": true, "appId": "com.webos.app.hdmi3"],
        ["id": "AV_1", "label": "AV", "connected": false, "appId": "com.webos.app.externalinput.av1"],
    ]

    private let headerSink: OSAllocatedUnfairLock<[[String: String]]>

    private init(
        options: Options, listener: NWListener, pointerListener: NWListener, port: UInt16, pointerPort: UInt16,
        queue: DispatchQueue, headerSink: OSAllocatedUnfairLock<[[String: String]]>
    ) {
        self.headerSink = headerSink
        self.options = options
        self.listener = listener
        self.pointerListener = pointerListener
        self.port = port
        self.pointerPort = pointerPort
        self.queue = queue
        lock = OSAllocatedUnfairLock(initialState: Internal(options: options))
    }

    public static func start(options: Options = Options()) async throws -> FakeTV {
        let queue = DispatchQueue(label: "TVKitFake")
        let headerSink = OSAllocatedUnfairLock<[[String: String]]>(initialState: [])
        let main = try makeListener(queue: queue, answerPings: options.answerPings, headers: headerSink)
        let pointer = try makeListener(queue: queue, answerPings: true, headers: nil)
        let port = try await ready(main, queue: queue)
        let pointerPort = try await ready(pointer, queue: queue)
        let tv = FakeTV(
            options: options, listener: main, pointerListener: pointer, port: port, pointerPort: pointerPort,
            queue: queue, headerSink: headerSink)
        main.newConnectionHandler = { [weak tv] connection in tv?.accept(connection, pointer: false) }
        pointer.newConnectionHandler = { [weak tv] connection in tv?.accept(connection, pointer: true) }
        return tv
    }

    private static func makeListener(
        queue: DispatchQueue, answerPings: Bool, headers: OSAllocatedUnfairLock<[[String: String]]>?
    ) throws -> NWListener {
        let websocket = NWProtocolWebSocket.Options()
        websocket.autoReplyPing = false  // answered by hand, so a test can make the TV go silent
        websocket.setClientRequestHandler(queue) { _, additionalHeaders in
            headers?.withLock { $0.append(Dictionary(additionalHeaders.map { ($0.name.lowercased(), $0.value) }, uniquingKeysWith: { a, _ in a })) }
            return NWProtocolWebSocket.Response(status: .accept, subprotocol: nil)
        }
        let parameters = NWParameters(tls: nil)
        parameters.defaultProtocolStack.applicationProtocols.insert(websocket, at: 0)
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: .any)
        parameters.allowLocalEndpointReuse = true
        return try NWListener(using: parameters)
    }

    private static func ready(_ listener: NWListener, queue: DispatchQueue) async throws -> UInt16 {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<UInt16, any Error>) in
            let once = OSAllocatedUnfairLock(initialState: false)
            listener.stateUpdateHandler = { state in
                let resume: (Result<UInt16, any Error>) -> Void = { result in
                    if once.withLock({ done in defer { done = true }; return !done }) { continuation.resume(with: result) }
                }
                switch state {
                case .ready: resume(.success(listener.port?.rawValue ?? 0))
                case .failed(let error): resume(.failure(error))
                default: break
                }
            }
            listener.newConnectionHandler = { $0.cancel() }  // replaced once the FakeTV exists
            listener.start(queue: queue)
        }
    }

    public func stop() {
        listener.cancel()
        pointerListener.cancel()
        closeAllConnections()
    }

    /// Drops every client socket, like a TV that just closed its sockets.
    public func closeAllConnections() {
        let connections = lock.withLock { s in
            defer { s.connections.removeAll() }
            return Array(s.connections.values)
        }
        connections.forEach { $0.cancel() }
    }

    /// Stops answering anything, pings included: a TV that lost power without closing the socket.
    public func goSilent() {
        lock.withLock { $0.state.silent = true }
    }

    public var clientHeaders: [[String: String]] { headerSink.withLock { $0 } }

    public func update(_ change: @Sendable (inout State) -> Void) {
        lock.withLock { change(&$0.state) }
        pushAll()
    }

    // MARK: Connections

    private func accept(_ connection: NWConnection, pointer: Bool) {
        let key = ObjectIdentifier(connection)
        lock.withLock { $0.connections[key] = connection }
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled: self?.lock.withLock { _ = $0.connections.removeValue(forKey: key) }
            default: break
            }
        }
        connection.start(queue: queue)
        receive(on: connection, pointer: pointer)
    }

    private func receive(on connection: NWConnection, pointer: Bool) {
        connection.receiveMessage { [weak self] content, context, _, error in
            guard let self, error == nil else { return }
            let metadata = context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata
            let silent = lock.withLock { $0.state.silent }
            switch metadata?.opcode {
            case .ping?:
                if !silent && (pointer || options.answerPings) { send(content ?? Data(), opcode: .pong, on: connection) }
            case .text?:
                let text = String(decoding: content ?? Data(), as: UTF8.self)
                if !silent {
                    if pointer { handlePointer(text) } else { handle(text, on: connection) }
                }
            case .close?:
                connection.cancel()
                return
            default:
                break
            }
            receive(on: connection, pointer: pointer)
        }
    }

    private func send(_ data: Data, opcode: NWProtocolWebSocket.Opcode, on connection: NWConnection) {
        let metadata = NWProtocolWebSocket.Metadata(opcode: opcode)
        let context = NWConnection.ContentContext(identifier: "fake", metadata: [metadata])
        connection.send(content: data, contentContext: context, isComplete: true, completion: .idempotent)
    }

    private func reply(_ json: JSONValue, on connection: NWConnection) {
        guard let data = try? json.encodedData() else { return }
        send(data, opcode: .text, on: connection)
    }

    // MARK: SSAP

    private func handle(_ text: String, on connection: NWConnection) {
        guard let message = try? JSONValue.decode(text) else { return }
        let id = message["id"]?.stringValue ?? ""
        let type = message["type"]?.stringValue
        let uri = (message["uri"]?.stringValue ?? "").replacingOccurrences(of: "ssap://", with: "")
        let payload = message["payload"] ?? [:]

        switch type {
        case "register":
            let off = lock.withLock { s in
                s.state.registrations.append(message)
                return s.state.power == "Power Off"
            }
            if off {
                connection.cancel()  // a TV that is off doesn't answer
                return
            }
            register(id: id, payload: payload, on: connection)
        case "subscribe":
            lock.withLock { $0.state.subscriptions[uri, default: []].append(id) }
            if let value = subscriptionPayload(uri) { reply(["id": .string(id), "type": "response", "payload": value], on: connection) }
        case "request":
            lock.withLock { $0.state.requests.append(uri) }
            if options.ignoredURIs.contains(uri) { return }
            let result = respond(uri: uri, payload: payload)
            switch result {
            case .success(let body):
                var body = body.objectValue ?? [:]
                body["returnValue"] = true
                reply(["id": .string(id), "type": "response", "payload": .object(body)], on: connection)
            case .failure(let error):
                reply(["id": .string(id), "type": "error", "error": .string(error.text), "payload": [:]], on: connection)
            }
            pushAll()
            if uri == "system/turnOff" {
                after(.milliseconds(300)) { self.closeAllConnections() }  // the TV leaves the network
            }
        default:
            break
        }
    }

    private func register(id: String, payload: JSONValue, on connection: NWConnection) {
        let signed = payload["manifest"]?["signatures"] != nil
        if signed && options.rejectSignedManifest {
            reply(["id": .string(id), "type": "error", "error": "500 Application error: invalid signature", "payload": [:]], on: connection)
            return
        }
        let registered: JSONValue = ["id": .string(id), "type": "registered", "payload": ["client-key": .string(options.clientKey)]]
        if payload["client-key"]?.stringValue == options.clientKey {
            reply(registered, on: connection)
            return
        }
        reply(["id": .string(id), "type": "response", "payload": ["pairingType": "PROMPT", "returnValue": true]], on: connection)
        switch options.pairing {
        case .accept(let delay):
            after(delay) { self.reply(registered, on: connection) }
        case .decline(let delay):
            after(delay) {
                self.reply(["id": .string(id), "type": "error", "error": "403 User denied access", "payload": [:]], on: connection)
            }
        case .ignore:
            break
        }
    }

    private func after(_ delay: Duration, _ work: @escaping @Sendable () -> Void) {
        let seconds = Double(delay.components.seconds) + Double(delay.components.attoseconds) / 1e18
        queue.asyncAfter(deadline: .now() + seconds, execute: work)
    }

    struct Failure: Error {
        let text: String
    }

    private func respond(uri: String, payload: JSONValue) -> Result<JSONValue, Failure> {
        lock.withLock { s -> Result<JSONValue, Failure> in
            switch uri {
            case "com.webos.service.networkinput/getPointerInputSocket":
                return .success(["socketPath": .string("ws://127.0.0.1:\(pointerPort)/resources/fake/netinput.pointer.sock")])
            case TVController.powerStateURI:
                return .success(["state": .string(s.state.power)])
            case "system/turnOff":
                s.state.power = "Power Off"
                return .success([:])
            case "com.webos.service.tvpower/power/turnOffScreen":
                if s.state.power == "Screen Off" { return .failure(Failure(text: "500 Application error")) }
                s.state.power = "Screen Off"
                return .success([:])
            case "com.webos.service.tvpower/power/turnOnScreen":
                if s.state.power == "Active" { return .failure(Failure(text: "500 Application error")) }
                s.state.power = "Active"
                return .success([:])
            case "audio/getVolume":
                return .success(volumePayload(s.state))
            case "audio/setVolume":
                s.state.volume = payload["volume"]?.intValue ?? s.state.volume
                return .success([:])
            case "audio/getSoundOutput":
                return .success(["soundOutput": "tv_speaker"])
            case "com.webos.applicationManager/listLaunchPoints":
                return .success(["launchPoints": .array(Self.apps)])
            case Foreground.uri:
                return .success(foregroundPayload(s.state))
            case "system.launcher/launch":
                s.state.foreground = payload["id"]?.stringValue ?? s.state.foreground
                s.state.homeShowing = false
                return .success([:])
            case "tv/getExternalInputList":
                return .success(["devices": .array(Self.inputs)])
            case "com.webos.service.eim/getAllInputStatus":
                return .success(["devices": .array(Self.inputs)])
            case "tv/switchInput":
                let id = payload["inputId"]?.stringValue
                if let input = Self.inputs.first(where: { $0["id"]?.stringValue == id }) {
                    s.state.foreground = input["appId"]?.stringValue ?? s.state.foreground
                    s.state.homeShowing = false
                }
                return .success([:])
            case "com.webos.service.ime/insertText":
                s.state.text += payload["text"]?.stringValue ?? ""
                return .success([:])
            case "com.webos.service.ime/deleteCharacters":
                s.state.text = String(s.state.text.unicodeScalars.dropLast(payload["count"]?.intValue ?? 0))
                return .success([:])
            case "com.webos.service.ime/sendEnterKey":
                s.state.text = ""
                return .success([:])
            case "system.notifications/createToast":
                s.state.toasts.append(payload["message"]?.stringValue ?? "")
                return .success(["toastId": "1"])
            case "com.webos.service.update/getCurrentSWInformation":
                return .success(["product_name": "webOSTV 6.0", "major_ver": "03", "minor_ver": "21.30", "country": "IN", "language_code": "en-IN"])
            case "system/getSystemInfo":
                return .success(["modelName": .string(options.modelName), "receiverType": "dvb"])
            case "config/getConfigs":
                return .success(["configs": [
                    "tv.model.TVBrandName": "LG", "tv.model.moduleInchType": "55", "tv.model.displayType": "OLED DISPLAY",
                    "tv.model.supportHDR": true, "tv.model.supportDolbyVisionHDR": true, "tv.model.supportVRR": "vrr_on",
                    "tv.model.serialnumber": "DEMO000000", "tv.nyx.firmwareVersion": "03.21.30", "tv.model.supportWol": true,
                    "tv.model.instantBoot": "quickStartPlus",
                ]])
            case "com.webos.service.connectionmanager/getinfo":
                return .success(["wiredInfo": ["macAddress": "aa:bb:cc:00:11:22", "state": "disconnected"],
                                 "wifiInfo": ["macAddress": "aa:bb:cc:00:11:23", "state": "connected"]])
            case "settings/getSystemSettings":
                let key = payload["keys"]?[0]?.stringValue ?? ""
                let values: [String: JSONValue] = ["deviceName": "Living room TV", "backlight": 80]
                return .success(["settings": .object(values[key].map { [key: $0] } ?? [:])])
            default:
                return .failure(Failure(text: "404 no such service or method"))
            }
        }
    }

    private func volumePayload(_ state: State) -> JSONValue {
        ["volumeStatus": ["volume": .int(state.volume), "muteStatus": .bool(state.muted)]]
    }

    private func foregroundPayload(_ state: State) -> JSONValue {
        var windows: [JSONValue] = [["appId": .string(state.foreground), "windowType": "_WEBOS_WINDOW_TYPE_CARD"]]
        if state.homeShowing { windows.append(["appId": .string(Foreground.homeAppID), "windowType": "_WEBOS_WINDOW_TYPE_HOME"]) }
        return ["foregroundAppInfo": .array(windows)]
    }

    private func subscriptionPayload(_ uri: String) -> JSONValue? {
        let state = lock.withLock { $0.state }
        switch uri {
        case "audio/getVolume": return volumePayload(state)
        case Foreground.uri: return foregroundPayload(state)
        case TVController.powerStateURI: return ["state": .string(state.power)]
        default: return nil
        }
    }

    /// Sends every subscriber the current values (the real TV only sends changes; resending is harmless).
    private func pushAll() {
        let (subscriptions, connections, silent) = lock.withLock { ($0.state.subscriptions, Array($0.connections.values), $0.state.silent) }
        guard !silent else { return }
        for (uri, ids) in subscriptions {
            guard let payload = subscriptionPayload(uri) else { continue }
            for id in ids {
                for connection in connections {
                    reply(["id": .string(id), "type": "response", "payload": payload], on: connection)
                }
            }
        }
    }

    // MARK: Pointer socket

    private func handlePointer(_ text: String) {
        lock.withLock { s in
            s.state.pointerMessages.append(text)
            guard text.hasPrefix("type:button") else { return }
            let name = text.split(separator: "\n").first { $0.hasPrefix("name:") }?.dropFirst(5) ?? ""
            switch name {
            case "VOLUMEUP": s.state.volume = min(100, s.state.volume + 1); s.state.muted = false
            case "VOLUMEDOWN": s.state.volume = max(0, s.state.volume - 1)
            case "MUTE": s.state.muted.toggle()
            case "HOME": s.state.homeShowing = true
            case "BACK": s.state.homeShowing = false
            default: break
            }
        }
        pushAll()
    }
}
