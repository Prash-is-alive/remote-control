import Foundation
import os

public struct TVConfiguration: Sendable, Equatable {
    public var host: String
    public var mac: String?
    public var port: Int
    public var secure: Bool

    public init(host: String, mac: String? = nil, port: Int = 3001, secure: Bool = true) {
        self.host = host
        self.mac = mac
        self.port = port
        self.secure = secure
    }
}

/// Timing constants (backend `StatusHub` and `LGWebOSTV`). Tests shorten them.
public struct TVTiming: Sendable {
    public var reconnectMin: Duration = .seconds(5)
    public var reconnectMax: Duration = .seconds(30)
    /// After Wake-on-LAN, retry this often for `wakingFor`, so the TV shows up as soon as it's on.
    public var wakingInterval: Duration = .seconds(2)
    public var wakingFor: Duration = .seconds(60)
    /// Seconds the TV takes to shut down and leave the network.
    public var powerOffGrace: Duration = .seconds(20)
    /// How long to wait for a power-state answer before assuming "off".
    public var powerProbeTimeout: Duration = .seconds(2)
    public var ssap: @Sendable (inout SSAPConfiguration) -> Void = { _ in }

    public init() {}
}

/// High-level TV control (port of `backend/tv/client.py` + `services/status.py`).
///
/// Owns the SSAP connection and the pointer socket, keeps the live status, and runs the reconnect loop
/// while the app is in the foreground (`startMaintaining()` / `stopMaintaining()`).
public actor TVController {
    public static let powerStateURI = "com.webos.service.tvpower/power/getPowerState"

    /// Live status snapshots, emitted on every change. One consumer.
    public nonisolated let statusUpdates: AsyncStream<TVStatus>
    private let statusSink: AsyncStream<TVStatus>.Continuation

    private let store: any PairingStore
    private let connector: any WebSocketConnector
    private let waker: any WakeOnLANSending
    private let timing: TVTiming
    private let log = Logger(subsystem: "TVKit", category: "controller")

    private var configuration: TVConfiguration?
    private var connection: SSAPConnection?
    private var pointer: PointerSocket?
    private var icons: IconLoader?
    private var eventsTask: Task<Void, Never>?
    private var maintainTask: Task<Void, Never>?
    private var kicked = false
    private var wakingUntil: ContinuousClock.Instant?
    private var names: [String: String] = [:]
    private var iconURLs: [String: URL] = [:]
    private var status = TVStatus()

    public init(
        store: any PairingStore,
        connector: any WebSocketConnector = NWWebSocketConnector(),
        waker: any WakeOnLANSending = UDPWakeOnLANSender(),
        timing: TVTiming = TVTiming()
    ) {
        self.store = store
        self.connector = connector
        self.waker = waker
        self.timing = timing
        (statusUpdates, statusSink) = AsyncStream.makeStream(of: TVStatus.self, bufferingPolicy: .bufferingNewest(1))
    }

    public var currentStatus: TVStatus { status }
    public var currentConfiguration: TVConfiguration? { configuration }

    private func emit() {
        statusSink.yield(status)
    }

    // MARK: Configuration

    /// Points the controller at a TV (or at nothing). Changing the host drops the old connection.
    public func configure(_ newConfiguration: TVConfiguration?) async {
        if let old = configuration, let new = newConfiguration, old.host == new.host, old.port == new.port,
            old.secure == new.secure
        {
            configuration = new  // only the MAC changed
            return
        }
        eventsTask?.cancel()
        await pointer?.close()
        await connection?.disconnect(reason: .connectionLost)
        configuration = newConfiguration
        names = [:]
        iconURLs = [:]
        status = TVStatus()
        connection = nil
        pointer = nil
        icons = nil

        guard let newConfiguration else {
            emit()
            return
        }
        var ssap = SSAPConfiguration(host: newConfiguration.host, port: newConfiguration.port, secure: newConfiguration.secure)
        timing.ssap(&ssap)
        let connection = SSAPConnection(configuration: ssap, connector: connector, store: store)
        self.connection = connection
        pointer = PointerSocket(
            connector: connector,
            socketURL: { [port = newConfiguration.port, secure = newConfiguration.secure] in
                try pointerSocketURL(
                    from: try await connection.request("com.webos.service.networkinput/getPointerInputSocket"),
                    mainPort: port, mainSecure: secure)
            },
            trust: { await connection.currentTrust() })
        icons = IconLoader(trust: await connection.currentTrust())
        await connection.subscribe("audio/getVolume")
        await connection.subscribe(Foreground.uri, payload: Foreground.payload)
        await connection.subscribe(Self.powerStateURI)
        status.configured = true
        status.paired = await connection.isPaired
        eventsTask = Task { [events = connection.events] in
            for await event in events {
                guard !Task.isCancelled else { return }
                await self.handle(event, from: connection)
            }
        }
        emit()
        kick()
    }

    private func requireConnection() throws -> SSAPConnection {
        guard let connection else { throw TVError.notConfigured }
        return connection
    }

    // MARK: Events

    private func handle(_ event: SSAPEvent, from source: SSAPConnection) async {
        guard source === connection else { return }
        switch event {
        case .connected:
            status.connected = true
            status.lastError = nil
            status.awaitingAllow = false
            status.paired = true
            emit()
            icons = IconLoader(trust: await source.currentTrust())
            Task { await self.learnMAC(from: source) }
        case .disconnected(let reason):
            await pointer?.close()  // its address changes every session
            status.connected = false
            status.lastError = reason
            status.awaitingAllow = false
            if reason.meansTVIsOff || reason == .connectionLost {
                status.power = .off
            }
            status.appID = nil
            status.appTitle = nil
            emit()
        case .pairingPrompt:
            status.awaitingAllow = true
            emit()
        case .paired:
            status.paired = true
            emit()
        case .unpaired:
            status.paired = false
            emit()
        case .subscription(let uri, let payload):
            switch uri {
            case "audio/getVolume":
                status.applyVolume(payload)
                emit()
            case Self.powerStateURI:
                status.applyPower(payload)
                emit()
            case Foreground.uri:
                await applyForeground(payload)
            default:
                break
            }
        }
    }

    private func applyForeground(_ payload: JSONValue) async {
        let appID = Foreground.appID(from: payload)
        status.appID = appID
        status.appTitle = appID.flatMap(cachedName)
        emit()
        if let appID, status.appTitle == nil {
            let title = await appName(appID)
            if status.appID == appID {
                status.appTitle = title
                emit()
            }
        }
    }

    private func cachedName(_ appID: String) -> String? {
        appID == Foreground.homeAppID ? "Home screen" : names[appID]
    }

    /// Display name for an appId (app or input). Loads the lists once if needed.
    public func appName(_ appID: String) async -> String? {
        if let name = cachedName(appID) { return name }
        if (try? await listApps()) != nil, let name = names[appID] { return name }
        _ = try? await listInputs()
        return names[appID]
    }

    /// Reads the TV's own MAC addresses, so Wake-on-LAN works without typing one in.
    private func learnMAC(from source: SSAPConnection) async {
        guard let info = try? await source.request("com.webos.service.connectionmanager/getinfo") else { return }
        let wired = info["wiredInfo"]
        let wifi = info["wifiInfo"]
        let wiredUp = wired?["state"]?.stringValue == "connected"
        let mac = (wiredUp ? wired : wifi)?["macAddress"]?.stringValue ?? wired?["macAddress"]?.stringValue
            ?? wifi?["macAddress"]?.stringValue
        if let mac = mac.flatMap(WakeOnLAN.normalizedMAC), status.reportedMAC != mac {
            status.reportedMAC = mac
            emit()
        }
    }

    // MARK: Reconnect loop

    /// Keeps the connection alive while the app is in the foreground. Only reconnects once paired, so it
    /// never shows a pairing prompt on its own.
    public func startMaintaining() {
        kick()
        guard maintainTask == nil else { return }
        maintainTask = Task { await self.maintain() }
    }

    /// Stops the loop and closes the sockets cleanly (app going to the background).
    public func stopMaintaining() async {
        maintainTask?.cancel()
        maintainTask = nil
        await pointer?.close()
        await connection?.disconnect(reason: .connectionLost)
        // Show it at once; the disconnected event that follows changes nothing more.
        if status.connected {
            status.connected = false
            status.appID = nil
            status.appTitle = nil
            emit()
        }
    }

    /// Connect now instead of waiting for the next retry.
    public func kick() {
        kicked = true
    }

    private func maintain() async {
        var delay = timing.reconnectMin
        while !Task.isCancelled {
            if let connection {
                if await connection.isConnected {
                    delay = timing.reconnectMin
                } else if await connection.isPaired, await !connection.isHolding {
                    do {
                        try await connection.connect()
                        delay = timing.reconnectMin
                    } catch {
                        let failure = TVError(error)
                        if connection === self.connection {
                            status.lastError = failure
                            if failure.meansTVIsOff { status.power = .off }  // as far as the remote is concerned
                            if failure == .notPaired { status.paired = false }
                            emit()
                        }
                        delay = min(delay * 2, timing.reconnectMax)
                    }
                }
            }
            let waking = wakingUntil.map { ContinuousClock.now < $0 } ?? false
            await nap(waking ? timing.wakingInterval : delay)
        }
    }

    /// Sleeps for `duration`, or less if `kick()` is called.
    private func nap(_ duration: Duration) async {
        let deadline = ContinuousClock.now + duration
        let slice = min(duration, .milliseconds(200))
        while !kicked, ContinuousClock.now < deadline, !Task.isCancelled {
            try? await Task.sleep(for: slice)
        }
        kicked = false
    }

    // MARK: Pairing

    public func pair() async throws {
        let connection = try requireConnection()
        try await connection.pair()
        status.paired = true
        emit()
    }

    public func unpair() async {
        await pointer?.close()
        await connection?.unpair()
        status = TVStatus()
        status.configured = configuration != nil
        emit()
    }

    public func trustNewCertificate() async {
        await connection?.trustNewCertificate()
        if status.lastError == .certificateChanged { status.lastError = nil }
        emit()
        kick()
    }

    /// Connects now (Reconnect button, app returning to the foreground).
    public func reconnect() async throws {
        kick()
        try await requireConnection().connect()
    }

    // MARK: Requests

    @discardableResult
    public func request(_ uri: String, _ payload: JSONValue? = nil, timeout: Duration? = nil) async throws -> JSONValue {
        try await requireConnection().request(uri, payload, timeout: timeout)
    }

    // MARK: Power and screen

    public func powerState(timeout: Duration? = nil) async throws -> String? {
        try await request(Self.powerStateURI, timeout: timeout)["state"]?.stringValue
    }

    /// Turn off if on (or screen off), otherwise wake. Returns true if the TV is now turning on.
    ///
    /// Only a clear "on" answer counts as on: a TV that doesn't answer within the probe timeout is off or
    /// shutting down, and waking a TV that is already on is harmless.
    public func togglePower() async throws -> (turningOn: Bool, wake: WakeReport?) {
        let connection = try requireConnection()
        if await connection.isHolding {  // pressed again right after turning off
            await connection.releaseHold()
            return (true, try wake())
        }
        var state: String?
        if (try? await connection.connect()) != nil {
            state = try? await connection.request(Self.powerStateURI, timeout: timing.powerProbeTimeout)["state"]?.stringValue
        }
        if let state, PowerStates.screenOn.contains(state) || PowerStates.screenOff.contains(state) {
            try await powerOff()
            return (false, nil)
        }
        if await connection.isConnected {
            await connection.disconnect(reason: .unreachable)  // stale socket from before the TV went off
        }
        return (true, try wake())
    }

    public func powerOff() async throws {
        let connection = try requireConnection()
        try await connection.request("system/turnOff")
        // The TV keeps answering for a few seconds, then vanishes without closing the socket:
        // drop the connection now and don't reconnect until it has really gone.
        await connection.holdOff(timing.powerOffGrace)
        await connection.disconnect(reason: .turningOff)
        // Show it at once rather than waiting for the disconnected event.
        status.connected = false
        status.power = .off
        status.appID = nil
        status.appTitle = nil
        emit()
    }

    /// Sends the Wake-on-LAN packet and polls for the TV for a minute.
    @discardableResult
    public func wake() throws -> WakeReport {
        guard let configuration else { throw TVError.notConfigured }
        guard let mac = configuration.mac ?? status.reportedMAC, !mac.isEmpty else { throw TVError.noMACAddress }
        let report = try waker.wake(mac: mac, tvIP: configuration.host)
        log.info("Sent Wake-on-LAN (unicast: \(report.unicastSent), broadcast: \(report.broadcastSent))")
        wakingUntil = .now + timing.wakingFor
        kick()
        return report
    }

    /// Picture on or off; sound keeps playing while it's off. The TV answers "500 Application error" when
    /// asked for the state it's already in, so only send a request that changes something.
    public func setScreen(on: Bool) async throws {
        let state = try? await powerState()
        if let state, on ? PowerStates.screenOn.contains(state) : PowerStates.screenOff.contains(state) { return }
        try await request("com.webos.service.tvpower/power/" + (on ? "turnOnScreen" : "turnOffScreen"))
    }

    // MARK: Volume, buttons, pointer

    public func setVolume(_ level: Int) async throws {
        try await request("audio/setVolume", ["volume": .int(level.clamped(0, 100))])
    }

    public func send(_ message: PointerMessage) async throws {
        guard let pointer else { throw TVError.notConfigured }
        try await pointer.send(message)
    }

    /// Step-by-step check of everything a button press goes through, for Settings → Run diagnosis.
    /// Sends nothing visible to the TV: at most a zero-distance pointer move.
    public func runDiagnostics() async -> [String] {
        var log: [String] = []
        func add(_ line: String) { log.append(line) }
        add("Smart Remote diagnosis \(Date.now.formatted(.iso8601))")
        guard let configuration, let connection else {
            add("No TV configured")
            return log
        }
        add("TV: \(configuration.host) port \(configuration.port) secure \(configuration.secure) mac \(configuration.mac ?? status.reportedMAC ?? "none")")
        add("Status: connected=\(status.connected) paired=\(status.paired) power=\(status.power.map(\.rawValue) ?? "?") app=\(status.appID ?? "-") lastError=\(status.lastError?.message ?? "none")")
        for port: UInt16 in [3000, 3001] {
            let result = await TVDiscovery.isReachable(host: configuration.host, port: port, timeout: .seconds(2))
            add("TCP \(port): \(result)")
        }

        // Main socket
        do {
            try await connection.connect()
            add("Main socket: connected")
            let volume = try await connection.request("audio/getVolume", timeout: .seconds(4))
            add("audio/getVolume: \((try? volume.encodedString(sortedKeys: true)) ?? "?")")
        } catch {
            add("Main socket FAILED: \(PointerSocket.detail(error))")
            return log
        }
        let trust = await connection.currentTrust()
        add("Pinned cert: \(trust.pinnedFingerprint.map { String($0.prefix(16)) + "…" } ?? "none")")

        // Pointer socket, step by step
        let reply: JSONValue
        do {
            reply = try await connection.request("com.webos.service.networkinput/getPointerInputSocket", timeout: .seconds(4))
            add("getPointerInputSocket reply: \((try? reply.encodedString(sortedKeys: true)) ?? "?")")
        } catch {
            add("getPointerInputSocket FAILED: \(PointerSocket.detail(error))")
            return log + (await pointer?.events ?? []).map { "event: " + $0 }
        }
        guard let url = try? pointerSocketURL(from: reply, mainPort: configuration.port, mainSecure: configuration.secure) else {
            add("socketPath missing or not a ws/wss URL")
            return log
        }
        if reply["socketPath"]?.stringValue.flatMap({ URLComponents(string: $0)?.port }) == nil {
            add("TV left out the port; using \(url.port.map(String.init) ?? "?")")
        }
        add("Pointer URL: scheme=\(url.scheme ?? "?") host=\(url.host ?? "?") port=\(url.port.map(String.init) ?? "default") path=\(url.path)")

        var candidates = [url]
        // Also try the other scheme/port pairing, to learn which one the TV accepts.
        if var components = URLComponents(url: url, resolvingAgainstBaseURL: false) {
            let secure = url.scheme?.lowercased() == "wss"
            components.scheme = secure ? "ws" : "wss"
            components.port = secure ? 3000 : 3001
            if let other = components.url { candidates.append(other) }
        }
        for (index, candidate) in candidates.enumerated() {
            let label = index == 0 ? "as given" : "alternative \(candidate.scheme ?? "")://…:\(candidate.port ?? 0)"
            let probeTrust = await connection.currentTrust()
            do {
                let socket = try await connector.connect(to: candidate, trust: probeTrust, timeout: .seconds(5))
                add("Pointer open (\(label)): OK; cert fp \(probeTrust.observedFingerprint.map { String($0.prefix(16)) + "…" } ?? "n/a")")
                do {
                    try await socket.send(PointerMessage.move(dx: 0, dy: 0).text)
                    add("  send zero move: OK")
                } catch {
                    add("  send zero move FAILED: \(PointerSocket.detail(error))")
                }
                // Does the TV keep it open? Read for 2 s.
                let outcome = await withTaskGroup(of: String.self) { group in
                    group.addTask {
                        do {
                            let message = try await socket.receive()
                            return "TV sent \(message)"
                        } catch {
                            return "TV closed it: \(PointerSocket.detail(error))"
                        }
                    }
                    group.addTask {
                        try? await Task.sleep(for: .seconds(2))
                        return "still open after 2 s"
                    }
                    let first = await group.next() ?? "?"
                    socket.close()
                    group.cancelAll()
                    return first
                }
                add("  \(outcome)")
            } catch {
                add("Pointer open (\(label)) FAILED: \(PointerSocket.detail(error)); pin mismatch=\(probeTrust.rejectedForPinMismatch) observed fp \(probeTrust.observedFingerprint.map { String($0.prefix(16)) + "…" } ?? "n/a")")
            }
        }

        // The app's own pointer path, end to end.
        do {
            try await send(.move(dx: 0, dy: 0))
            add("App pointer path (PointerSocket.send): OK")
        } catch {
            add("App pointer path FAILED: \(TVError(error).message)")
        }
        add("Recent pointer events:")
        for line in await pointer?.events ?? [] { add("  " + line) }
        return log
    }

    /// Recent pointer-socket events, for Settings → Diagnostics.
    public func pointerEvents() async -> [String] {
        await pointer?.events ?? []
    }

    public func press(_ button: RemoteButton) async throws {
        try await send(.button(button))
    }

    // MARK: Keyboard (the TV's focused text field)

    public func insertText(_ text: String) async throws {
        try await request("com.webos.service.ime/insertText", ["text": .string(text), "replace": 0])
    }

    public func deleteCharacters(_ count: Int) async throws {
        try await request("com.webos.service.ime/deleteCharacters", ["count": .int(count.clamped(0, 500))])
    }

    public func sendEnter() async throws {
        try await request("com.webos.service.ime/sendEnterKey")
    }

    /// A live-typing edit, applied in order: delete, insert, Enter.
    public func apply(_ edit: KeyboardEdit, enter: Bool = false) async throws {
        if edit.delete > 0 { try await deleteCharacters(edit.delete) }
        if !edit.insert.isEmpty { try await insertText(edit.insert) }
        if enter { try await sendEnter() }
    }

    public static let toastMaxCharacters = 200

    /// Shows a short message in the corner of the TV screen.
    public func showToast(_ message: String) async throws {
        let text = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { throw TVError.invalidInput("Type a message first") }
        try await request("system.notifications/createToast", ["message": .string(String(text.prefix(Self.toastMaxCharacters)))])
    }

    // MARK: Apps and inputs

    public func listApps() async throws -> [TVApp] {
        let apps = TVApp.list(from: try await request("com.webos.applicationManager/listLaunchPoints"))
        for app in apps {
            names[app.id] = app.title
            iconURLs[app.id] = app.iconURL
        }
        return apps
    }

    public func foregroundAppID() async throws -> String? {
        Foreground.appID(from: try await request(Foreground.uri, Foreground.payload))
    }

    public func launch(_ appID: String, contentID: String? = nil, params: JSONValue? = nil) async throws {
        var payload: [String: JSONValue] = ["id": .string(appID)]
        if let contentID { payload["contentId"] = .string(contentID) }
        if let params { payload["params"] = params }
        try await request("system.launcher/launch", .object(payload))
    }

    /// Plays a pasted YouTube link. Returns the video id.
    @discardableResult
    public func playYouTube(_ link: String) async throws -> String {
        guard let videoID = YouTubeLink.videoID(from: link) else {
            throw TVError.invalidInput("That doesn't look like a YouTube video link")
        }
        try await launch(YouTubeLink.appID, params: YouTubeLink.launchParams(videoID: videoID))
        return videoID
    }

    public func listInputs() async throws -> [TVInput] {
        let inputs = TVInput.list(from: try await request("tv/getExternalInputList"))
        for input in inputs {
            iconURLs[input.id] = input.iconURL
            if let appID = input.appID { names[appID] = input.label }
        }
        return inputs
    }

    public func switchInput(_ inputID: String) async throws {
        try await request("tv/switchInput", ["inputId": .string(inputID)])
    }

    /// App or input icon. The TV serves them over self-signed HTTPS (or plain HTTP), see `IconLoader`.
    public func icon(for itemID: String) async throws -> Data {
        if iconURLs[itemID] == nil { _ = try? await listApps() }
        if iconURLs[itemID] == nil { _ = try? await listInputs() }
        guard let url = iconURLs[itemID], let icons else { throw TVError.tv("No icon for \(itemID)") }
        return try await icons.data(for: url)
    }

    // MARK: About TV

    public func info() async throws -> TVInfo {
        let connection = try requireConnection()
        let host = configuration?.host ?? ""
        let mac = configuration?.mac ?? status.reportedMAC
        return try await TVInfo.gather(
            request: { uri, payload in try await connection.request(uri, payload, timeout: .seconds(5)) },
            ip: host, mac: mac,
            appName: { appID in await self.appName(appID) })
    }

    // MARK: TV-side sleep timer (experimental)

    /// The TV's own sleep-timer setting, if it exposes one over SSAP. There is no documented API: this reads
    /// `settings/getSystemSettings` (category `time`, key `sleepTimer`) and returns nil when the TV doesn't
    /// report it.
    public func tvSleepTimerSetting() async -> JSONValue? {
        let reply = try? await request(
            "settings/getSystemSettings", ["category": "time", "keys": ["sleepTimer"]], timeout: .seconds(3))
        guard let value = reply?["settings"]?["sleepTimer"], !value.isNull else { return nil }
        return value
    }

    /// Tries to set the TV's own sleep timer and confirms it by reading the value back.
    /// Returns false (and changes nothing the app relies on) if the TV refuses or ignores it.
    public func setTVSleepTimer(minutes: Int?) async -> Bool {
        guard await tvSleepTimerSetting() != nil else { return false }
        let value: JSONValue = minutes.map { .string(String($0)) } ?? "off"
        do {
            try await request(
                "settings/setSystemSettings", ["category": "time", "settings": ["sleepTimer": value]], timeout: .seconds(3))
        } catch {
            log.info("TV refused setSystemSettings sleepTimer: \(TVError(error).message, privacy: .public)")
            return false
        }
        return await tvSleepTimerSetting() == value
    }
}
