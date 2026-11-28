import Foundation
import Testing
@testable import TVKit
import TVKitFake

final class StubWaker: WakeOnLANSending {
    let calls = OSAllocatedUnfairLockBox<[String]>([])
    func wake(mac: String, tvIP: String) throws -> WakeReport {
        calls.mutate { $0.append(mac) }
        return WakeReport(attempts: [.init(destination: tvIP, port: 9, isBroadcast: false, error: nil)])
    }
}

func loopbackTiming() -> TVTiming {
    var timing = TVTiming()
    timing.reconnectMin = .milliseconds(100)
    timing.reconnectMax = .milliseconds(400)
    timing.wakingInterval = .milliseconds(100)
    timing.powerProbeTimeout = .milliseconds(300)
    timing.ssap = { c in
        c.requestTimeout = .seconds(2)
        c.pairingTimeout = .seconds(2)
        c.idlePing = .milliseconds(150)
        c.deadAfter = .milliseconds(600)
    }
    return timing
}

/// The real Network.framework WebSocket against an in-process fake TV on 127.0.0.1 (ws://).
@Suite("Loopback: NWWebSocket against a fake TV", .serialized)
struct LoopbackTests {
    func controller(_ tv: FakeTV, store: any PairingStore = InMemoryPairingStore(), waker: StubWaker = StubWaker(), mac: String? = "aa:bb:cc:dd:ee:ff") async -> TVController {
        let controller = TVController(store: store, waker: waker, timing: loopbackTiming())
        await controller.configure(TVConfiguration(host: "127.0.0.1", mac: mac, port: Int(tv.port), secure: false))
        return controller
    }

    @Test func `pairs, saves the key, and sends no Origin header`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let store = InMemoryPairingStore()
        let controller = await controller(tv, store: store)
        try await controller.pair()
        #expect(store.clientKey(for: "127.0.0.1") == "fake-client-key")
        #expect(await controller.currentStatus.paired)
        #expect(tv.state.registrations.count == 1)
        #expect(tv.clientHeaders.first?["origin"] == nil)
        #expect(!tv.clientHeaders.isEmpty)
    }

    @Test func `a declined prompt fails pairing`() async throws {
        var options = FakeTV.Options()
        options.pairing = .decline(after: .milliseconds(20))
        let tv = try await FakeTV.start(options: options)
        defer { tv.stop() }
        let controller = await controller(tv)
        await #expect(throws: TVError.pairingDeclined) { try await controller.pair() }
    }

    @Test func `signed manifest rejected, unsigned accepted`() async throws {
        var options = FakeTV.Options()
        options.rejectSignedManifest = true
        let tv = try await FakeTV.start(options: options)
        defer { tv.stop() }
        let controller = await controller(tv)
        try await controller.pair()
        #expect(tv.state.registrations.count == 2)
    }

    @Test func `live status flows from subscriptions`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]))
        await controller.startMaintaining()
        #expect(await eventually {
            let s = await controller.currentStatus
            return s.connected && s.volume == 12 && s.power == .on && s.appTitle == "Netflix"
        })
        tv.update { $0.homeShowing = true; $0.volume = 40; $0.muted = true }
        #expect(await eventually {
            let s = await controller.currentStatus
            return s.appTitle == "Home screen" && s.volume == 40 && s.muted == true
        })
        #expect(await eventually { await controller.currentStatus.reportedMAC == "aa:bb:cc:00:11:23" })  // Wi-Fi is the connected one
        #expect(await controller.currentStatus.reportedMACs == ["aa:bb:cc:00:11:23", "aa:bb:cc:00:11:22"])
        await controller.stopMaintaining()
        #expect(await !controller.currentStatus.connected)
    }

    @Test func `buttons, pointer and typing reach the TV`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]))
        try await controller.press(.volumeUp)
        try await controller.send(.move(dx: 10, dy: -4))
        try await controller.send(.click)
        try await controller.apply(KeyboardEdit.between("", "hello"))
        try await controller.apply(KeyboardEdit.between("hello", "help"))
        try await controller.showToast("  Dinner's ready  ")
        try await controller.setVolume(150)
        #expect(await eventually { tv.state.pointerMessages.count == 3 })
        #expect(tv.state.pointerMessages == ["type:button\nname:VOLUMEUP\n\n", "type:move\ndx:10\ndy:-4\ndown:0\n\n", "type:click\n\n"])
        #expect(tv.state.text == "help")
        #expect(tv.state.toasts == ["Dinner's ready"])
        #expect(tv.state.volume == 100)
    }

    @Test func `apps, inputs, launching and YouTube`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]))
        let apps = try await controller.listApps()
        #expect(apps.first?.title == "Netflix")
        let inputs = try await controller.listInputs()
        #expect(inputs.map(\.label).contains("PlayStation"))
        try await controller.switchInput("HDMI_3")
        #expect(try await controller.foregroundAppID() == "com.webos.app.hdmi3")
        #expect(await controller.appName("com.webos.app.hdmi3") == "PlayStation")
        let id = try await controller.playYouTube("Check this https://youtu.be/dQw4w9WgXcQ")
        #expect(id == "dQw4w9WgXcQ")
        #expect(tv.state.foreground == YouTubeLink.appID)
        await #expect(throws: TVError.invalidInput("That doesn't look like a YouTube video link")) {
            try await controller.playYouTube("https://vimeo.com/1")
        }
    }

    @Test func `screen off only sends what changes something`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]))
        try await controller.setScreen(on: false)
        try await controller.setScreen(on: false)  // already off: no request, so no "500 Application error"
        #expect(tv.state.power == "Screen Off")
        #expect(tv.state.requests.filter { $0.hasSuffix("turnOffScreen") }.count == 1)
        try await controller.setScreen(on: true)
        #expect(tv.state.power == "Active")
    }

    @Test func `About TV from the fake TV`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]))
        let info = try await controller.info()
        #expect(info["Device"]?["Screen"] == "55\" OLED")
        #expect(info["Network"]?["Quick Start+"] == "Supported")
        #expect(info.errors.isEmpty)
    }

    @Test func `a TV that goes silent is detected and reported off`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]))
        try await controller.reconnect()
        tv.goSilent()
        #expect(await eventually(timeout: .seconds(3)) {
            let s = await controller.currentStatus
            return !s.connected && s.lastError == .unreachable && s.tvIsOff
        })
    }

    @Test func `the reconnect loop comes back when the TV does`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]))
        await controller.startMaintaining()
        #expect(await eventually { await controller.currentStatus.connected })
        let registrations = tv.state.registrations.count
        tv.closeAllConnections()
        // Came back on its own: registered again and connected (the disconnected moment in between can be
        // too short to catch by polling).
        #expect(await eventually { tv.state.registrations.count > registrations })
        #expect(await eventually { await controller.currentStatus.connected })
        await controller.stopMaintaining()
    }

    // Ports of tests/test_power.py

    @Test func `power: on turns off and holds reconnects`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let waker = StubWaker()
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]), waker: waker)
        let result = try await controller.togglePower()
        #expect(!result.turningOn)
        #expect(tv.state.requests.contains("system/turnOff"))
        #expect(waker.calls.value.isEmpty)
        #expect(await !controller.currentStatus.connected)  // dropped right away, not left to go stale
        await #expect(throws: TVError.turningOff) { try await controller.reconnect() }
    }

    @Test func `power: screen off still counts as on`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        tv.update { $0.power = "Screen Off" }
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]))
        #expect(try await !controller.togglePower().turningOn)
        #expect(tv.state.requests.contains("system/turnOff"))
    }

    @Test func `power: unreachable wakes`() async throws {
        let tv = try await FakeTV.start()
        let port = tv.port
        tv.stop()  // nothing listening
        let waker = StubWaker()
        let controller = TVController(
            store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]), waker: waker, timing: loopbackTiming())
        await controller.configure(TVConfiguration(host: "127.0.0.1", mac: "aa:bb:cc:dd:ee:ff", port: Int(port), secure: false))
        #expect(try await controller.togglePower().turningOn)
        #expect(waker.calls.value == ["aa:bb:cc:dd:ee:ff"])
    }

    @Test func `power: a stale connection that doesn't answer wakes instead of turning off`() async throws {
        var options = FakeTV.Options()
        options.ignoredURIs = [TVController.powerStateURI]
        let tv = try await FakeTV.start(options: options)
        defer { tv.stop() }
        let waker = StubWaker()
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]), waker: waker)
        try await controller.reconnect()
        let started = ContinuousClock.now
        #expect(try await controller.togglePower().turningOn)
        #expect(ContinuousClock.now - started < .seconds(1.5))  // the short probe, not the 6 s default
        // One wake round: no MAC twice, the configured one first (the TV's own MACs may not be learned yet).
        #expect(Set(waker.calls.value).count == waker.calls.value.count)
        #expect(waker.calls.value.first == "aa:bb:cc:dd:ee:ff")
        #expect(!tv.state.requests.contains("system/turnOff"))
    }

    @Test func `power: standby wakes`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        tv.update { $0.power = "Active Standby" }
        let waker = StubWaker()
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]), waker: waker)
        #expect(try await controller.togglePower().turningOn)
        #expect(waker.calls.value.count == 1)
    }

    @Test func `power: pressed again while turning off wakes without asking the TV`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let waker = StubWaker()
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]), waker: waker)
        _ = try await controller.togglePower()  // off
        let requestsBefore = tv.state.requests.count
        #expect(try await controller.togglePower().turningOn)  // pressed again a moment later
        #expect(Set(waker.calls.value).count == waker.calls.value.count)  // one wake round: no MAC twice
        #expect(waker.calls.value.first == "aa:bb:cc:dd:ee:ff")
        #expect(tv.state.requests.count == requestsBefore)
    }

    @Test func `power: wakes every MAC the TV reported, plus the configured one`() async throws {
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        let waker = StubWaker()
        let controller = await controller(tv, store: InMemoryPairingStore(clientKeys: ["127.0.0.1": "fake-client-key"]), waker: waker, mac: "11:22:33:44:55:66")
        await controller.startMaintaining()
        #expect(await eventually { await controller.currentStatus.reportedMACs.count == 2 })
        try await controller.wake()
        #expect(waker.calls.value == ["11:22:33:44:55:66", "aa:bb:cc:00:11:23", "aa:bb:cc:00:11:22"])
        await controller.stopMaintaining()
    }

    @Test func `power: no MAC address means no wake, with a clear error`() async throws {
        let tv = try await FakeTV.start()
        let port = tv.port
        tv.stop()
        let controller = TVController(store: InMemoryPairingStore(), timing: loopbackTiming())
        await controller.configure(TVConfiguration(host: "127.0.0.1", mac: nil, port: Int(port), secure: false))
        await #expect(throws: TVError.noMACAddress) { try await controller.togglePower() }
    }
}
