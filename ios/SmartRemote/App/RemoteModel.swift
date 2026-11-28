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
        let updates = controller.statusUpdates
        statusTask = Task { [weak self] in
            for await status in updates {
                self?.apply(status)
            }
        }
        Task { await applyConfiguration() }
    }

    // MARK: Status

    private func apply(_ new: TVStatus) {
        status = new
        let settled = new.connected || new.tvIsOff || !new.configured || (new.configured && !new.paired)
            || new.lastError == .localNetworkDenied || new.lastError == .certificateChanged
        if settled {
            failingSince = nil
        } else if failingSince == nil {
            failingSince = .now
        }
        // The TV told us its MAC: remember it for Wake-on-LAN if none was typed in.
        if let mac = new.reportedMAC, settings.tvMAC.isEmpty, !settings.demoMode {
            settings.tvMAC = mac
            Task { await applyConfiguration() }
        }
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
        Task {
            await controller.startMaintaining()
            try? await controller.reconnect()
        }
        checkSleepTimer()
        startSleepTicker()
    }

    /// iOS suspends the app soon after this; close the sockets cleanly rather than leave them to time out.
    func sceneEnteredBackground() {
        HoldRepeat.endAll()
        voice.stop()
        sleepTicker?.cancel()
        Task { await controller.stopMaintaining() }
    }

    // MARK: Feedback

    func show(_ text: String) {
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

    private(set) var diagnosing = false
    private(set) var diagnosis: [String] = []

    /// Runs the step-by-step check and saves it to Documents/diagnostics.txt (readable from a Mac with
    /// `xcrun devicectl device copy from … --domain-type appDataContainer`).
    func runDiagnosis() {
        guard !diagnosing else { return }
        diagnosing = true
        Haptics.tap()
        Task {
            var lines = await controller.runDiagnostics()
            if let pointerError { lines.append("Last pointer error shown: \(pointerError)") }
            diagnosis = lines
            let text = lines.joined(separator: "\n") + "\n"
            if let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first {
                try? text.write(to: folder.appending(path: "diagnostics.txt"), atomically: true, encoding: .utf8)
            }
            diagnosing = false
            show("Diagnosis saved")
        }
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
