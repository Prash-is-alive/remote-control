import Observation
import SwiftUI
import TVKit
import TVKitFake
import UserNotifications
import os

enum SheetRoute: String, Identifiable {
    case menu, apps, inputs, numpad
    var id: String { rawValue }
}

enum MenuDestination: Hashable {
    case keyboard, youtube, message, playback, sleep, tvButtons, about, settings
}

/// The connection banner (port of `state/connection.js`): it never flickers between messages.
enum Banner: Equatable {
    case connecting
    case failed(String)
    /// Tappable, in the accent colour.
    case action(String)
    /// Tappable, in the danger colour.
    case problem(String)
}

struct ToastMessage: Equatable, Identifiable {
    let id = UUID()
    let text: String
}

/// App state and every user intent. Views read it and call its methods; it talks to `TVController`.
@Observable
final class RemoteModel {
    /// One model for the app and for the island's buttons, which may wake the app in the background.
    static let shared = RemoteModel()
    static let tvOffMessage = "The TV is off · press power to turn it on"
    static let showSpinnerAfter: TimeInterval = 0.7
    static let giveUpAfter: TimeInterval = 8

    let settings: AppSettings
    let voice = VoiceInput()
    private(set) var status = TVStatus()
    private(set) var toast: ToastMessage?
    private(set) var pairing = false
    private(set) var pairingMessage: String?
    private(set) var sleepTimer: SleepTimer?
    private(set) var failingSince: Date?
    private(set) var lastWake: WakeReport?
    /// The last pointer/button socket error, shown in Settings → Diagnostics.
    private(set) var pointerError: String?
    var sheet: SheetRoute?
    var menuPath: [MenuDestination] = []
    var showSetup = false

    @ObservationIgnored let controller: TVController
    @ObservationIgnored private let waker = AppWaker()
    @ObservationIgnored private var demoTV: FakeTV?
    @ObservationIgnored private var statusTask: Task<Void, Never>?
    @ObservationIgnored private var sleepTicker: Task<Void, Never>?
    @ObservationIgnored private var toastTask: Task<Void, Never>?
    @ObservationIgnored private var keyboardChain: Task<Void, Never>?
    @ObservationIgnored private var lastPointerError = ContinuousClock.now - .seconds(10)
    @ObservationIgnored private let log = Logger(subsystem: "SmartRemote", category: "model")
    @ObservationIgnored let pointer: PointerQueue
    @ObservationIgnored let island = LiveIsland()
    /// What the island's play/pause button sent last (the TV doesn't report it).
    @ObservationIgnored private var islandPaused = false
    /// Island button presses in progress; the last one to finish closes the sockets if the app is in the background.
    @ObservationIgnored private var islandActions = 0

    convenience init() {
        self.init(settings: AppSettings(), store: KeychainPairingStore())
    }

    init(settings: AppSettings, store: any PairingStore) {
        self.settings = settings
        let controller = TVController(store: store, waker: waker)
        self.controller = controller
        pointer = PointerQueue(send: { message in try await controller.send(message) })
        sleepTimer = settings.sleepTimer
        showSetup = !settings.isConfigured
        pointer.onError = { [weak self] error in self?.pointerFailed(error) }
    }

    func start() {
        guard statusTask == nil else { return }
        startStatusUpdates()
        Task { await applyConfiguration() }
    }

    private func startStatusUpdates() {
        let updates = controller.statusUpdates
        statusTask = Task { [weak self] in
            for await status in updates {
                self?.apply(status)
            }
        }
    }

    // MARK: Status

    private func apply(_ new: TVStatus) {
        let old = status
        if old.connected != new.connected {
            record(new.connected ? "connected to the TV" : "disconnected: \(new.lastError?.message ?? "no reason")")
        } else if old.lastError != new.lastError, let error = new.lastError {
            record("error: \(error.message)")
        }
        if old.power != new.power { record("power: \(new.power?.rawValue ?? "unknown")") }
        if old.paired != new.paired { record(new.paired ? "paired" : "not paired") }
        if old.awaitingAllow != new.awaitingAllow, new.awaitingAllow { record("TV showing the Allow prompt") }
        status = new
        let settled = new.connected || new.tvIsOff || !new.configured || (new.configured && !new.paired)
            || new.lastError == .localNetworkDenied || new.lastError == .certificateChanged
        if settled {
            failingSince = nil
        } else if failingSince == nil {
            failingSince = .now
        }
        // The TV told us its MAC: remember it for Wake-on-LAN if none was typed in, and correct an earlier
        // auto-filled one that turned out to be the other network card (Wi-Fi vs Ethernet).
        let saved = WakeOnLAN.normalizedMAC(settings.tvMAC)
        let autoFilledOther = saved.map { new.reportedMACs.contains($0) && $0 != new.reportedMAC } ?? false
        if let mac = new.reportedMAC, settings.tvMAC.isEmpty || autoFilledOther, !settings.demoMode {
            settings.tvMAC = mac
            Task { await applyConfiguration() }
        }
        // Only while the app is open: going to the background closes the sockets, and the island should
        // keep showing what was on the TV, not "Not connected".
        if UIApplication.shared.applicationState == .active { refreshIsland() }
    }

    var tvIsOff: Bool { status.tvIsOff }
    var isLive: Bool { status.connected && status.power != .off }

    /// The now-playing text (port of `state/status.js`).
    var nowPlaying: String {
        if !status.configured { return "No TV set up" }
        if !status.paired { return "Not paired with the TV" }
        if status.power == .off { return Self.tvOffMessage }
        if !status.connected { return failingSince == nil ? "TV not connected" : "Connecting…" }
        return status.appTitle ?? (status.appID == nil ? "Home screen" : "…")
    }

    func banner(at now: Date) -> Banner? {
        if !settings.isConfigured { return .action("Set up your TV · tap to start") }
        if status.lastError == .localNetworkDenied { return .problem("Local Network access is off · tap to fix") }
        if status.configured && !status.paired && !pairing { return .action("Not paired with the TV · tap to pair") }
        if status.lastError == .certificateChanged { return .problem("The TV's certificate changed · tap to review") }
        if status.connected || status.tvIsOff { return nil }
        guard let since = failingSince else { return nil }
        let elapsed = now.timeIntervalSince(since)
        if elapsed >= Self.giveUpAfter { return .failed("Couldn't connect · tap to try again") }
        return elapsed >= Self.showSpinnerAfter ? .connecting : nil
    }

    /// Banner tap or Settings → Reconnect.
    func retry() {
        if !settings.isConfigured {
            showSetup = true
        } else if status.lastError == .localNetworkDenied {
            openSystemSettings()
        } else if !status.paired || status.lastError == .certificateChanged {
            openMenu(at: .settings)
        } else {
            failingSince = .now
            Task { try? await controller.reconnect() }
        }
    }

    func openSystemSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
    }

    func openMenu(at destination: MenuDestination? = nil) {
        menuPath = destination.map { [$0] } ?? []
        sheet = .menu
    }

    // MARK: Configuration

    func applyConfiguration() async {
        let configuration: TVConfiguration?
        if settings.demoMode {
            let tv = await startDemoTV()
            configuration = tv.map { TVConfiguration(host: "127.0.0.1", mac: "aa:bb:cc:00:11:23", port: Int($0.port), secure: false) }
        } else {
            stopDemoTV()
            let host = settings.tvHost.trimmingCharacters(in: .whitespaces)
            configuration = AppSettings.isValidIPv4(host)
                ? TVConfiguration(host: host, mac: WakeOnLAN.normalizedMAC(settings.tvMAC)) : nil
        }
        record("configured: \(configuration.map { "\($0.host):\($0.port)" } ?? "no TV")")
        await controller.configure(configuration)
        if configuration != nil { await controller.startMaintaining() }
    }

    private func startDemoTV() async -> FakeTV? {
        if let demoTV { return demoTV }
        var options = FakeTV.Options()
        options.pairing = .accept(after: .seconds(1.5))  // time to read "Choose Allow on the TV"
        do {
            let tv = try await FakeTV.start(options: options)
            demoTV = tv
            waker.demoTV = tv
            return tv
        } catch {
            show("Couldn't start the demo TV")
            return nil
        }
    }

    private func stopDemoTV() {
        demoTV?.stop()
        demoTV = nil
        waker.demoTV = nil
    }

    // MARK: Scene phase

    func sceneBecameActive() {
        record("app became active")
        Task {
            await controller.startMaintaining()
            try? await controller.reconnect()
        }
        checkSleepTimer()
        startSleepTicker()
        refreshIsland()
    }

    /// iOS suspends the app soon after this; close the sockets cleanly rather than leave them to time out.
    func sceneEnteredBackground() {
        record("app went to the background")
        HoldRepeat.endAll()
        voice.stop()
        sleepTicker?.cancel()
        Task { await controller.stopMaintaining() }
    }

    // MARK: Dynamic Island

    /// What the island shows for the current status.
    var islandState: LiveIsland.State {
        let title: String
        let detail: String
        let on = status.connected && status.power != .off
        if status.power == .off {
            title = "TV is off"
            detail = "Press power to turn it on"
        } else if !status.connected {
            title = status.paired ? "Not connected" : "Not paired"
            detail = "Tap to open Remote"
        } else {
            title = status.appTitle ?? (status.appID == nil ? "Home screen" : "TV")
            detail = "On your TV"
        }
        return LiveIsland.State(
            title: title, detail: detail, isOn: on, volume: on ? status.volume : nil,
            muted: status.muted ?? false, paused: islandPaused, page: island.state?.page ?? .playback
        )
    }

    /// Starts or updates the island (app in the foreground), or ends it when no TV is set up.
    func refreshIsland() {
        guard settings.isConfigured else {
            island.end()
            return
        }
        island.show(islandState, tvName: "TV")
    }

    /// A button in the island or on the Lock Screen. Usually runs with the app in the background (iOS wakes
    /// it for this): the island updates at once, then the TV is reached, then the island shows the TV's answer.
    func performIslandAction(_ action: IslandAction) async {
        guard settings.isConfigured else { return }
        if action == .nextPage {  // only the island changes; no need to reach the TV
            var next = island.state ?? islandState
            next.page = next.page.next
            await island.set(next)
            return
        }
        islandActions += 1
        record("island: \(action.label)")
        if statusTask == nil { startStatusUpdates() }
        if await controller.currentConfiguration == nil {
            await applyConfiguration()  // the app was launched just for this press
        } else {
            await controller.startMaintaining()
        }

        var guess = island.state ?? islandState
        switch action {
        case .power: guess.busy = true
        case .volumeUp: guess.volume = guess.volume.map { min($0 + 1, 100) }; guess.muted = false
        case .volumeDown: guess.volume = guess.volume.map { max($0 - 1, 0) }; guess.muted = false
        case .mute: guess.muted.toggle()
        case .playPause: guess.paused.toggle()
        default: break
        }
        await island.set(guess)

        do {
            if action != .power, !status.connected { try await controller.reconnect() }
            switch action {
            case .power:
                if try await controller.togglePower().turningOn {
                    for _ in 0..<24 where !status.connected { try? await Task.sleep(for: .milliseconds(500)) }
                }
            case .volumeUp: try await controller.press(.volumeUp)
            case .volumeDown: try await controller.press(.volumeDown)
            case .mute: try await controller.press(.mute)
            case .playPause:
                try await controller.press(guess.paused ? .pause : .play)
                islandPaused = guess.paused
            case .left: try await controller.press(.left)
            case .up: try await controller.press(.up)
            case .ok: try await controller.press(.enter)
            case .down: try await controller.press(.down)
            case .right: try await controller.press(.right)
            case .back: try await controller.press(.back)
            case .home: try await controller.press(.home)
            case .channelDown: try await controller.press(.channelDown)
            case .channelUp: try await controller.press(.channelUp)
            case .nextPage: break
            }
            // Let the volume and foreground-app subscriptions report the result.
            try? await Task.sleep(for: .milliseconds(400))
        } catch {
            record("island button failed: \(TVError(error).message)")
        }

        await island.set(islandState)
        islandActions -= 1
        if islandActions == 0, UIApplication.shared.applicationState != .active {
            await controller.stopMaintaining()  // the app is suspended again soon; don't leave a stale socket
        }
    }

    // MARK: Feedback

    func show(_ text: String) {
        record("message shown: \(text)")
        toast = ToastMessage(text: text)
        toastTask?.cancel()
        toastTask = Task {
            try? await Task.sleep(for: .seconds(2.4))
            if !Task.isCancelled { toast = nil }
        }
    }

    private func perform(success: String? = nil, _ operation: @escaping () async throws -> Void) {
        Task {
            do {
                try await operation()
                if let success { show(success) }
            } catch {
                show(TVError(error).message)
            }
        }
    }

    /// Explains instead of failing when the TV is known to be off. Returns true if it was.
    private func blockedByTVOff() -> Bool {
        guard tvIsOff else { return false }
        show(Self.tvOffMessage)
        return true
    }

    private func pointerFailed(_ error: TVError) {
        pointerError = error.message
        record("button error: \(error.message)")
        // One message, not one per touch move.
        guard ContinuousClock.now - lastPointerError > .seconds(3) else { return }
        lastPointerError = .now
        show(error.meansTVIsOff ? Self.tvOffMessage : error.message)
    }

    // MARK: Remote buttons and pointer

    func press(_ button: RemoteButton) {
        Haptics.tap()
        guard !blockedByTVOff() else { return }
        pointer.enqueue(.button(button))
    }

    // Touchpad movement keeps the fractional remainder, so slow drags still move (JS `Math.trunc` + carry).
    @ObservationIgnored private var moveRemainder = CGPoint.zero
    @ObservationIgnored private var scrollRemainder = CGPoint.zero
    @ObservationIgnored private var lastPointerMove = ContinuousClock.now - .seconds(60)
    /// webOS hides its pointer after a few seconds without movement, and a tap would then click blind
    /// wherever it was left. So the first tap after a pause only shows the pointer.
    static let pointerIdle: Duration = .seconds(5)

    func addMove(dx: CGFloat, dy: CGFloat) {
        guard !tvIsOff else { return }
        moveRemainder.x += dx
        moveRemainder.y += dy
        let x = Int(moveRemainder.x.rounded(.towardZero))
        let y = Int(moveRemainder.y.rounded(.towardZero))
        guard x != 0 || y != 0 else { return }
        moveRemainder.x -= CGFloat(x)
        moveRemainder.y -= CGFloat(y)
        lastPointerMove = .now
        pointer.enqueue(.move(dx: x, dy: y))
    }

    /// Finger movement in points; converted with the scroll speed and direction settings.
    func addScroll(dx: CGFloat, dy: CGFloat) {
        guard !tvIsOff else { return }
        let k = 0.5 * settings.scrollSpeed * (settings.naturalScrolling ? -1 : 1)
        scrollRemainder.x += dx * k
        scrollRemainder.y += dy * k
        let x = Int(scrollRemainder.x.rounded(.towardZero))
        let y = Int(scrollRemainder.y.rounded(.towardZero))
        guard x != 0 || y != 0 else { return }
        scrollRemainder.x -= CGFloat(x)
        scrollRemainder.y -= CGFloat(y)
        pointer.enqueue(.scroll(dx: x, dy: y))
    }

    func touchpadTap() {
        Haptics.tap()
        guard !blockedByTVOff() else { return }
        if ContinuousClock.now - lastPointerMove > Self.pointerIdle {
            pointer.enqueue(.move(dx: 1, dy: 0), mergeable: false)
            pointer.enqueue(.move(dx: -1, dy: 0), mergeable: false)
            lastPointerMove = .now
            show("Pointer shown · tap again to click")
            return
        }
        pointer.enqueue(.click)  // after any pending movement: the queue keeps order
    }

    func setVolume(_ level: Int) {
        guard !tvIsOff else { return }
        Task { try? await controller.setVolume(level) }
    }

    // MARK: Power and screen

    func togglePower() {
        Haptics.heavy()
        Task {
            do {
                let result = try await controller.togglePower()
                lastWake = result.wake
                if result.turningOn {
                    show(result.wake?.broadcastBlocked == true ? "Wake signal sent (direct only)" : "Wake signal sent")
                } else {
                    show("Turning the TV off")
                }
            } catch {
                show(TVError(error).message)
            }
        }
    }

    func setScreen(on: Bool) {
        Haptics.tap()
        perform(success: on ? "Screen on" : "Screen off · sound keeps playing") { [controller] in
            try await controller.setScreen(on: on)
        }
    }

    // MARK: Diagnosis

    struct SharedFile: Identifiable {
        let url: URL
        var id: URL { url }
    }

    private(set) var diagnosing = false
    /// Set when a report is ready: Settings shows the share sheet for it.
    var diagnosisFile: SharedFile?
    /// What the app did recently (connections, drops, errors, messages shown), newest last, for the report.
    @ObservationIgnored private var activity: [String] = []

    func record(_ event: String) {
        activity.append("\(Date.now.formatted(date: .omitted, time: .standard))  \(event)")
        if activity.count > 100 { activity.removeFirst(activity.count - 100) }
    }

    /// Runs the full check, saves it to Documents/diagnostics.txt (also visible in the Files app, and readable
    /// from a Mac with `xcrun devicectl device copy from … --domain-type appDataContainer`), then offers to share it.
    func runDiagnosis() {
        guard !diagnosing else { return }
        diagnosing = true
        Haptics.tap()
        record("diagnosis started")
        Task {
            var lines = await appReport()
            lines += await controller.runDiagnostics()
            lines.append("")
            lines.append("== Recent app activity (newest last)")
            lines += activity.isEmpty ? ["none"] : activity.map { "  " + $0 }
            let text = lines.joined(separator: "\n") + "\n"
            if let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first {
                let url = folder.appending(path: "diagnostics.txt")
                do {
                    try text.write(to: url, atomically: true, encoding: .utf8)
                    diagnosisFile = SharedFile(url: url)
                } catch {
                    show("Couldn't save the diagnosis")
                }
            }
            diagnosing = false
        }
    }

    /// App, device, settings and phone-network sections of the report.
    private func appReport() async -> [String] {
        var out = ["Smart Remote diagnosis, \(Date.now.formatted(.iso8601))"]
        let info = Bundle.main.infoDictionary ?? [:]
        out.append("")
        out.append("== App and device")
        out.append("App \(info["CFBundleShortVersionString"] as? String ?? "?") (\(info["CFBundleVersion"] as? String ?? "?")), \(Bundle.main.bundleIdentifier ?? "?")")
        out.append("iOS \(UIDevice.current.systemVersion) on \(Self.deviceModel()); locale \(Locale.current.identifier); time zone \(TimeZone.current.identifier)")
        out.append("Low Power Mode: \(ProcessInfo.processInfo.isLowPowerModeEnabled); thermal state: \(ProcessInfo.processInfo.thermalState.rawValue) (0 = nominal)")
        out.append("App state: \(UIApplication.shared.applicationState == .active ? "active" : "not active")")

        out.append("")
        out.append("== Settings")
        out.append("TV address: \(settings.demoMode ? "demo TV" : settings.tvHost.isEmpty ? "not set" : settings.tvHost); MAC: \(settings.tvMAC.isEmpty ? "not set" : settings.tvMAC)")
        out.append("Pointer speed \(settings.pointerSpeed), scroll speed \(settings.scrollSpeed), natural scrolling \(settings.naturalScrolling), left-handed \(settings.leftHanded), haptics \(settings.haptics), page \(settings.page)")
        if let timer = sleepTimer {
            out.append("Sleep timer: \(timer.mode == .onTV ? "on the TV" : "in the app"), \(SleepTimer.format(seconds: timer.remaining())) left")
        } else {
            out.append("Sleep timer: off")
        }
        let notifications = await UNUserNotificationCenter.current().notificationSettings()
        out.append("Notifications (sleep-timer reminder): \(Self.describe(notifications.authorizationStatus))")
        out.append("Banner now: \(banner(at: .now).map { "\($0)" } ?? "none"); now playing: \(nowPlaying)")
        if let pointerError { out.append("Last button error shown: \(pointerError)") }
        if let lastWake {
            out.append("Last wake: direct \(lastWake.unicastSent ? "sent" : "failed"), broadcast \(lastWake.broadcastBlocked ? "blocked" : "sent")")
        }

        out.append("")
        out.append("== Phone network")
        let interfaces = Self.ipv4Interfaces()
        out.append(interfaces.isEmpty ? "No IPv4 network (Wi-Fi off?)" : interfaces.joined(separator: "; "))
        out.append("Local Network access: \(status.lastError == .localNetworkDenied ? "DENIED (Settings → Privacy & Security → Local Network)" : "not reported as denied")")
        return out
    }

    private static func deviceModel() -> String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { buffer in
            String(decoding: buffer.prefix { $0 != 0 }, as: UTF8.self)
        }
    }

    private static func describe(_ status: UNAuthorizationStatus) -> String {
        switch status {
        case .authorized: "allowed"
        case .denied: "denied"
        case .notDetermined: "not asked yet"
        case .provisional: "provisional"
        case .ephemeral: "ephemeral"
        @unknown default: "unknown"
        }
    }

    /// "en0 192.168.1.5/255.255.255.0" for each IPv4 interface except loopback.
    private static func ipv4Interfaces() -> [String] {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return [] }
        defer { freeifaddrs(list) }
        var result: [String] = []
        for pointer in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let entry = pointer.pointee
            guard let addr = entry.ifa_addr, addr.pointee.sa_family == sa_family_t(AF_INET) else { continue }
            let name = String(cString: entry.ifa_name)
            guard name != "lo0" else { continue }
            func text(_ sockaddrPointer: UnsafeMutablePointer<sockaddr>?) -> String {
                guard let sockaddrPointer else { return "?" }
                var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                getnameinfo(sockaddrPointer, socklen_t(sockaddrPointer.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST)
                return String(decoding: host.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
            }
            result.append("\(name) \(text(addr))/\(text(entry.ifa_netmask))")
        }
        return result
    }

    // MARK: Pairing

    func pair() {
        guard !pairing else { return }
        pairing = true
        pairingMessage = "Now choose Allow on the TV (you have 60 seconds)."
        Haptics.tap()
        Task {
            do {
                try await controller.pair()
                pairingMessage = nil
                Haptics.success()
                show("Paired with the TV")
            } catch {
                pairingMessage = "\(TVError(error).message). Check the TV is on, then try again."
                Haptics.warning()
            }
            pairing = false
        }
    }

    func unpair() {
        Task {
            await controller.unpair()
            pairingMessage = nil
            show("Unpaired from the TV")
        }
    }

    func trustNewCertificate() {
        Task {
            await controller.trustNewCertificate()
            try? await controller.reconnect()
        }
    }

    // MARK: Keyboard, toast, YouTube

    /// Live typing. Edits go out in order, one chain, like the socket kept them in order on the web.
    func sendKeyboard(_ edit: KeyboardEdit, enter: Bool = false) {
        guard !edit.isEmpty || enter else { return }
        let previous = keyboardChain
        keyboardChain = Task { [controller] in
            await previous?.value
            do { try await controller.apply(edit, enter: enter) } catch { show(TVError(error).message) }
        }
    }

    func sendMessage(_ text: String) async -> Bool {
        do {
            try await controller.showToast(text)
            Haptics.success()
            show("Shown on TV")
            return true
        } catch {
            show(TVError(error).message)
            return false
        }
    }

    func playYouTube(_ link: String) async -> Bool {
        do {
            try await controller.playYouTube(link)
            Haptics.success()
            show("Playing on TV")
            return true
        } catch {
            show(TVError(error).message)
            return false
        }
    }

    // MARK: Apps and inputs

    func launch(_ app: TVApp) {
        Haptics.tap()
        perform(success: "Opening \(app.title)") { [controller] in try await controller.launch(app.id) }
        sheet = nil
    }

    func switchInput(_ input: TVInput) {
        Haptics.tap()
        perform(success: "Switched to \(input.label)") { [controller] in try await controller.switchInput(input.id) }
        sheet = nil
    }

    // MARK: Sleep timer

    func setSleepTimer(minutes: Int?) async {
        Haptics.tap()
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: ["sleep-timer"])
        guard let minutes else {
            if sleepTimer?.mode == .onTV { _ = await controller.setTVSleepTimer(minutes: nil) }
            updateSleepTimer(nil)
            show("Sleep timer off")
            return
        }
        let onTV = await controller.setTVSleepTimer(minutes: minutes)
        let timer = SleepTimer.starting(minutes: minutes, mode: onTV ? .onTV : .inApp)
        updateSleepTimer(timer)
        if !onTV { await scheduleSleepNotification(for: timer) }
        show("TV turns off in \(SleepTimer.format(seconds: timer.remaining()))")
    }

    private func updateSleepTimer(_ timer: SleepTimer?) {
        sleepTimer = timer
        settings.sleepTimer = timer
    }

    /// In case iOS suspends the app before the deadline: a notification that brings it back.
    private func scheduleSleepNotification(for timer: SleepTimer) async {
        let center = UNUserNotificationCenter.current()
        guard (try? await center.requestAuthorization(options: [.alert, .sound])) == true else { return }
        let content = UNMutableNotificationContent()
        content.title = "Sleep timer finished"
        content.body = "Open Remote to turn the TV off."
        content.sound = .default
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, timer.remaining()), repeats: false)
        try? await center.add(UNNotificationRequest(identifier: "sleep-timer", content: content, trigger: trigger))
    }

    private func startSleepTicker() {
        sleepTicker?.cancel()
        sleepTicker = Task {
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                checkSleepTimer()
            }
        }
    }

    func checkSleepTimer() {
        guard let timer = sleepTimer else { return }
        switch timer.check() {
        case .notYet:
            return
        case .turnOff:
            updateSleepTimer(nil)
            perform(success: "Sleep timer: turning the TV off") { [controller] in try await controller.powerOff() }
        case .expired, .handledByTV:
            updateSleepTimer(nil)
        }
    }
}

/// Wake-on-LAN for the app: real UDP packets, or the demo TV's power switch in demo mode.
final class AppWaker: WakeOnLANSending {
    private let demo = OSAllocatedUnfairLock<FakeTV?>(initialState: nil)

    var demoTV: FakeTV? {
        get { demo.withLock { $0 } }
        set { demo.withLock { $0 = newValue } }
    }

    nonisolated func wake(mac: String, tvIP: String) throws -> WakeReport {
        if let tv = demo.withLock({ $0 }) {
            tv.update { $0.power = "Active" }
            return WakeReport(attempts: [.init(destination: tvIP, port: 9, isBroadcast: false, error: nil)])
        }
        return try UDPWakeOnLANSender().wake(mac: mac, tvIP: tvIP)
    }
}
