import Foundation
import Testing
@testable import TVKit
import TVKitFake

// Ports of tests/test_youtube.py
@Suite("YouTube links")
struct YouTubeTests {
    static let id = "dQw4w9WgXcQ"

    @Test(arguments: [
        id,
        "https://www.youtube.com/watch?v=\(id)",
        "https://youtube.com/watch?v=\(id)&t=42s&list=PL123",
        "https://m.youtube.com/watch?v=\(id)",
        "https://music.youtube.com/watch?v=\(id)&feature=share",
        "https://youtu.be/\(id)",
        "https://youtu.be/\(id)?si=abcdef&t=10",
        "youtu.be/\(id)",
        "www.youtube.com/watch?v=\(id)",
        "https://www.youtube.com/shorts/\(id)",
        "https://www.youtube.com/live/\(id)?feature=share",
        "https://www.youtube.com/embed/\(id)",
        "https://www.youtube-nocookie.com/embed/\(id)",
        "Check this out! https://youtu.be/\(id) so good",
        "  \(id)  ",
    ])
    func `accepted forms`(text: String) {
        #expect(YouTubeLink.videoID(from: text) == Self.id)
    }

    @Test(arguments: [
        "", "hello world", "https://www.youtube.com/", "https://www.youtube.com/@somechannel",
        "https://www.youtube.com/playlist?list=PL123", "https://vimeo.com/123456789",
        "https://example.com/watch?v=\(id)", "https://youtu.be/short",
    ])
    func rejected(text: String) {
        #expect(YouTubeLink.videoID(from: text) == nil)
    }

    @Test func `nil is rejected`() {
        #expect(YouTubeLink.videoID(from: nil) == nil)
    }

    @Test func `the TV app gets a /tv?v= link as contentTarget`() {
        #expect(YouTubeLink.launchParams(videoID: Self.id) == ["contentTarget": "https://www.youtube.com/tv?v=\(Self.id)"])
    }
}

// Ports of tests/test_foreground.py
@Suite("Foreground app")
struct ForegroundTests {
    static let browser: JSONValue = ["windowId": "", "appId": "com.webos.app.browser", "windowType": "_WEBOS_WINDOW_TYPE_CARD", "params": [:], "processId": "4877", "windowGroup": false]
    static let home: JSONValue = ["windowId": "", "appId": "com.webos.app.fullhome", "windowType": "_WEBOS_WINDOW_TYPE_HOME", "params": [:], "processId": "3852", "windowGroup": false]

    @Test func `home over an app is home`() {
        #expect(Foreground.appID(from: ["foregroundAppInfo": [Self.browser, Self.home], "returnValue": true]) == "com.webos.app.fullhome")
    }

    @Test func `app alone is the app`() {
        #expect(Foreground.appID(from: ["foregroundAppInfo": [Self.browser], "returnValue": true]) == "com.webos.app.browser")
    }

    @Test func `plain payload still works`() {
        #expect(Foreground.appID(from: ["appId": "netflix", "windowId": "", "processId": ""]) == "netflix")
    }

    @Test func `nothing in front`() {
        #expect(Foreground.appID(from: ["foregroundAppInfo": []]) == nil)
        #expect(Foreground.appID(from: ["appId": ""]) == nil)
    }

    @Test func `home window without an appId still means home`() {
        #expect(Foreground.appID(from: ["foregroundAppInfo": [["windowType": "_WEBOS_WINDOW_TYPE_HOME"]]]) == Foreground.homeAppID)
    }
}

@Suite("Live status")
struct StatusTests {
    @Test func `volume nested under volumeStatus (webOS 5+)`() {
        var s = TVStatus()
        s.applyVolume(["volumeStatus": ["volume": 11, "muteStatus": true]])
        #expect(s.volume == 11)
        #expect(s.muted == true)
    }

    @Test func `flat volume with the other mute spellings`() {
        var s = TVStatus()
        s.applyVolume(["volume": 30, "muted": false])
        #expect(s.volume == 30 && s.muted == false)
        s.applyVolume(["volume": 31, "mute": 1])
        #expect(s.muted == true)
        s.applyVolume(["volume": 32])
        #expect(s.muted == nil)
    }

    @Test(arguments: [
        ("Active", TVPower.on), ("Screen Off", .screenOff), ("Screen Saver", .on), ("Active Standby", .off),
        ("Suspend", .off), ("Power Off", .off), ("Something New", .on),
    ])
    func `power states map like the backend`(state: String, expected: TVPower) {
        var s = TVStatus()
        s.applyPower(["state": .string(state)])
        #expect(s.power == expected)
    }

    @Test func `the TV counts as off only when disconnected and reported off`() {
        var s = TVStatus()
        s.power = .off
        #expect(s.tvIsOff)
        s.connected = true
        #expect(!s.tvIsOff)
    }
}

@Suite("Apps and inputs")
struct ListTests {
    @Test func `launch points keep launcher order and fall back sensibly`() {
        let apps = TVApp.list(from: ["launchPoints": [
            ["id": "netflix", "title": "Netflix", "icon": "http://10.0.0.2:3000/resources/n.png", "bgColor": "#000"],
            ["id": "", "title": "skipped"],
            ["id": "noname", "largeIcon": "https://10.0.0.2:3001/l.png", "iconColor": "#fff", "systemApp": true],
        ]])
        #expect(apps.map(\.id) == ["netflix", "noname"])
        #expect(apps[1].title == "noname")
        #expect(apps[1].backgroundColor == "#fff")
        #expect(apps[1].isSystemApp)
        #expect(apps[1].iconURL?.absoluteString == "https://10.0.0.2:3001/l.png")
    }

    @Test func `inputs`() {
        let inputs = TVInput.list(from: ["devices": [
            ["id": "HDMI_1", "label": "HDMI 1", "connected": true, "appId": "com.webos.app.hdmi1"],
            ["id": "AV_1"],
        ]])
        #expect(inputs.count == 2)
        #expect(inputs[0].connected && inputs[0].appID == "com.webos.app.hdmi1")
        #expect(inputs[1].label == "AV_1" && !inputs[1].connected && inputs[1].appID == nil)
    }
}

@Suite("Live typing")
struct KeyboardTests {
    @Test(arguments: [
        ("", "abc", 0, "abc"),
        ("abc", "abd", 1, "d"),
        ("hello", "help", 2, "p"),
        ("abc", "", 3, ""),
        ("same", "same", 0, ""),
        ("café", "cafe", 1, "e"),
        ("👍🏽", "👍", 1, ""),  // two scalars, like JS [...str]
    ])
    func `edits keep the common prefix`(old: String, new: String, delete: Int, insert: String) {
        #expect(KeyboardEdit.between(old, new) == KeyboardEdit(delete: delete, insert: insert))
    }
}

@Suite("Wake-on-LAN")
struct WakeOnLANTests {
    @Test func `magic packet is 6 x FF then the MAC 16 times`() throws {
        let packet = try WakeOnLAN.packet(mac: "ac:5a:f0:44:40:48")
        #expect(packet.count == 102)
        #expect(packet.prefix(6).allSatisfy { $0 == 0xFF })
        let mac: [UInt8] = [0xAC, 0x5A, 0xF0, 0x44, 0x40, 0x48]
        for i in 0..<16 { #expect(Array(packet[(6 + i * 6)..<(12 + i * 6)]) == mac) }
    }

    @Test(arguments: ["ac:5a:f0:44:40:48", "AC-5A-F0-44-40-48", "ac5af0444048", "ac5a.f044.4048", " AC:5A:F0:44:40:48 "])
    func `MAC formats`(mac: String) throws {
        #expect(try WakeOnLAN.macBytes(mac) == [0xAC, 0x5A, 0xF0, 0x44, 0x40, 0x48])
        #expect(WakeOnLAN.normalizedMAC(mac) == "ac:5a:f0:44:40:48")
    }

    @Test(arguments: ["", "zz:5a:f0:44:40:48", "ac:5a:f0:44:40", "ac:5a:f0:44:40:48:00"])
    func `invalid MACs are refused`(mac: String) {
        #expect(throws: TVError.invalidMACAddress(mac)) { try WakeOnLAN.packet(mac: mac) }
    }

    @Test func `directed broadcast uses the real netmask`() {
        #expect(WakeOnLAN.directedBroadcast(ip: "192.168.1.106", netmask: "255.255.255.0") == "192.168.1.255")
        #expect(WakeOnLAN.directedBroadcast(ip: "10.1.2.3", netmask: "255.255.0.0") == "10.1.255.255")
        #expect(WakeOnLAN.directedBroadcast(ip: "172.16.5.9", netmask: "255.255.252.0") == "172.16.7.255")
        #expect(WakeOnLAN.directedBroadcast(ip: "nope", netmask: "255.255.255.0") == nil)
    }

    @Test func `the report tells unicast and broadcast apart`() {
        var report = WakeReport()
        report.attempts = [
            .init(destination: "10.0.0.2", port: 9, isBroadcast: false, error: nil),
            .init(destination: "255.255.255.255", port: 9, isBroadcast: true, error: "No route to host"),
        ]
        #expect(report.unicastSent)
        #expect(!report.broadcastSent)
        #expect(report.broadcastBlocked)
    }

    @Test func `sending to loopback works (no entitlement needed for unicast)`() throws {
        let report = try UDPWakeOnLANSender().wake(mac: "aa:bb:cc:dd:ee:ff", tvIP: "127.0.0.1")
        #expect(report.unicastSent)
        #expect(report.attempts.contains { $0.destination == "255.255.255.255" })
    }
}

@Suite("Sleep timer")
struct SleepTimerTests {
    let now = Date(timeIntervalSince1970: 1_000_000)

    @Test func `counts down and fires once due`() {
        let timer = SleepTimer.starting(minutes: 30, mode: .inApp, now: now)
        #expect(timer.remaining(now: now) == 1800)
        #expect(timer.check(now: now.addingTimeInterval(1799)) == .notYet)
        #expect(timer.check(now: now.addingTimeInterval(1800)) == .turnOff)
    }

    @Test func `a deadline missed long ago is dropped, not acted on`() {
        let timer = SleepTimer.starting(minutes: 15, mode: .inApp, now: now)
        #expect(timer.check(now: now.addingTimeInterval(900 + SleepTimer.lateGrace)) == .turnOff)
        #expect(timer.check(now: now.addingTimeInterval(900 + SleepTimer.lateGrace + 1)) == .expired)
    }

    @Test func `a TV-side timer is left to the TV`() {
        let timer = SleepTimer.starting(minutes: 15, mode: .onTV, now: now)
        #expect(timer.check(now: now.addingTimeInterval(901)) == .handledByTV)
    }

    @Test func `capped at 12 hours like the backend`() {
        #expect(SleepTimer.starting(minutes: 10_000, mode: .inApp, now: now).remaining(now: now) == 12 * 3600)
    }

    @Test(arguments: [(60.0, "1 min"), (61, "2 min"), (2700, "45 min"), (3600, "1 h"), (5400, "1 h 30 min"), (7200, "2 h")])
    func `formats like the web app`(seconds: Double, text: String) {
        #expect(SleepTimer.format(seconds: seconds) == text)
    }

    @Test func `round-trips through Codable (stored in UserDefaults)`() throws {
        let timer = SleepTimer.starting(minutes: 45, mode: .onTV, now: now)
        let decoded = try JSONDecoder().decode(SleepTimer.self, from: JSONEncoder().encode(timer))
        #expect(decoded == timer)
    }
}

// Ports of tests/test_tv_info.py
@Suite("About TV")
struct TVInfoTests {
    static let settings: [String: JSONValue] = ["deviceName": "webOS TV VS43UWA2A", "backlight": 85]
    static let responses: [String: JSONValue] = [
        "com.webos.service.update/getCurrentSWInformation": [
            "product_name": "webOSTV 5.0", "major_ver": "04", "minor_ver": "60.95", "country": "IN", "language_code": "en-IN"],
        "system/getSystemInfo": ["modelName": "VS43UWA2A", "receiverType": "DVB"],
        "config/getConfigs": ["configs": [
            "tv.nyx.firmwareVersion": "04.60.95", "tv.nyx.platformVersion": "5.6.0",
            "tv.nyx.bootloaderVersion": "6.00.140/6.00.140",
            "tv.model.TVBrandName": "VISE", "tv.model.moduleInchType": "43", "tv.model.displayType": "LCD DISPLAY",
            "tv.model.moduleMakerType": "LGD", "tv.model.supportHDR": true, "tv.model.supportVRR": "vrr_off",
            "tv.model.audioSpkWatt": "10W", "tv.model.serialnumber": "ABC123"]],
        "com.webos.service.connectionmanager/getinfo": [
            "wiredInfo": ["macAddress": "AC:5A:F0:44:40:48"], "wifiInfo": ["macAddress": "54:77:87:B0:A0:4E"]],
        "com.webos.service.eim/getAllInputStatus": ["devices": [
            ["id": "AV_1", "label": "AV", "connected": true], ["id": "HDMI_1", "label": "HDMI 1", "connected": false]]],
        "audio/getVolume": ["volumeStatus": ["volume": 11, "muteStatus": true]],
        "audio/getSoundOutput": ["soundOutput": "tv_speaker"],
        "com.webos.service.tvpower/power/getPowerState": ["state": "Active"],
        "com.webos.applicationManager/getForegroundAppInfo": ["foregroundAppInfo": [
            ["appId": "netflix", "windowType": "_WEBOS_WINDOW_TYPE_CARD"]]],
    ]

    static func gather(failing: Set<String> = [], overrides: [String: JSONValue] = [:],
                       names: [String: String] = ["netflix": "Netflix"]) async throws -> TVInfo {
        try await TVInfo.gather(
            request: { uri, payload in
                if failing.contains(uri) { throw TVError.tv("404 no such service or method") }
                if uri == "settings/getSystemSettings" {
                    let key = payload?["keys"]?[0]?.stringValue ?? ""
                    return ["settings": .object([key: settings[key] ?? .null])]
                }
                return overrides[uri] ?? responses[uri] ?? [:]
            },
            ip: "192.168.1.106", mac: "ac:5a:f0:44:40:48", appName: { names[$0] })
    }

    @Test func `sections and formatting`() async throws {
        let info = try await Self.gather()
        #expect(info["Device"]?["Brand"] == "VISE")
        #expect(info["Device"]?["Screen"] == "43\" LCD")
        #expect(info["Device"]?["Panel"]?.hasPrefix("LG Display") == true)
        #expect(info["Software"]?["Firmware"] == "04.60.95")
        #expect(info["Software"]?["Bootloader"] == "6.00.140")
        #expect(info["Picture & sound"]?["HDR"] == "Yes")
        #expect(info["Picture & sound"]?["Variable refresh rate"] == "No")
        #expect(info["Network"]?["Connected by"] == "Ethernet (wired)")
        #expect(info["Inputs"] == ["AV": "Plugged in", "HDMI 1": "Empty"])
        #expect(info["Right now"]?["Volume"] == "11 (muted)")
        #expect(info["Right now"]?["On screen"] == "Netflix")
        #expect(info["Right now"]?["Sound output"] == "TV speakers")
        #expect(info["Right now"]?["Backlight"] == "85")
        #expect(info["Device"]?["Name on the network"] == "webOS TV VS43UWA2A")
        #expect(info.sections.map(\.title) == ["Device", "Software", "Picture & sound", "Network", "Inputs", "Right now"])
    }

    @Test func `input labels: on screen, plugged in with its CEC name, empty`() {
        #expect(TVInfo.inputStatus(["id": "HDMI_1", "label": "HDMI 1", "connected": true, "appId": "com.webos.app.hdmi1"], appOnScreen: "com.webos.app.hdmi1") == "On screen")
        #expect(TVInfo.inputStatus(["id": "HDMI_2", "label": "HDMI 2", "connected": true, "deviceName": "PlayStation 4"], appOnScreen: "netflix") == "Plugged in · PlayStation 4")
        #expect(TVInfo.inputStatus(["id": "HDMI_3", "label": "HDMI 3", "connected": false, "deviceName": "Old box"], appOnScreen: nil) == "Empty")
        #expect(TVInfo.inputStatus(["id": "AV_1", "label": "AV", "connected": true, "deviceName": "AV"], appOnScreen: nil) == "Plugged in")
    }

    @Test func `home screen over an app`() async throws {
        let info = try await Self.gather(
            overrides: ["com.webos.applicationManager/getForegroundAppInfo": ["foregroundAppInfo": [
                ["appId": "com.webos.app.browser", "windowType": "_WEBOS_WINDOW_TYPE_CARD"],
                ["appId": "com.webos.app.fullhome", "windowType": "_WEBOS_WINDOW_TYPE_HOME"]]]],
            names: ["com.webos.app.fullhome": "Home screen"])
        #expect(info["Right now"]?["On screen"] == "Home screen")
    }

    @Test func `one failing source keeps the rest`() async throws {
        let info = try await Self.gather(failing: ["com.webos.service.eim/getAllInputStatus"])
        #expect(info["Inputs"] == nil)
        #expect(info["Device"] != nil)
        #expect(info.errors.count == 1)
        #expect(info.errors.first?.contains("inputs") == true)
    }

    @Test func `TV off raises once`() async {
        await #expect(throws: TVError.self) {
            try await Self.gather(failing: ["com.webos.service.update/getCurrentSWInformation"])
        }
    }
}

@Suite("Discovery")
struct DiscoveryTests {
    @Test func `a /24 scans 253 hosts, not the phone itself`() {
        let hosts = TVDiscovery.subnetHosts(ip: "192.168.1.102", netmask: "255.255.255.0")
        #expect(hosts.count == 253)
        #expect(hosts.first == "192.168.1.1")
        #expect(hosts.last == "192.168.1.254")
        #expect(hosts.contains("192.168.1.106"))
        #expect(!hosts.contains("192.168.1.102"))
    }

    @Test func `a /22 is scanned, anything bigger or link-local is not`() {
        #expect(TVDiscovery.subnetHosts(ip: "10.0.1.5", netmask: "255.255.252.0").count == 1021)
        #expect(TVDiscovery.subnetHosts(ip: "10.0.1.5", netmask: "255.255.0.0").isEmpty)
        #expect(TVDiscovery.subnetHosts(ip: "169.254.3.4", netmask: "255.255.0.0").isEmpty)
        #expect(TVDiscovery.subnetHosts(ip: "nope", netmask: "255.255.255.0").isEmpty)
    }

    @Test func `the TV's UPnP description gives its name and model`() throws {
        let xml = """
            <?xml version="1.0"?><root><device><deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>
            <friendlyName>webOS TV VS43UWA2A</friendlyName><manufacturer>LG Electronics</manufacturer>
            <modelName>LG Smart TV</modelName><modelNumber>VS43UWA2A</modelNumber></device></root>
            """
        let description = try #require(TVDiscovery.parseDescription(xml))
        #expect(description.name == "webOS TV VS43UWA2A")
        #expect(description.model == "VS43UWA2A")
        #expect(TVDiscovery.parseDescription("<root></root>") == nil)
    }

    @Test func `the scan finds a listener on loopback-reachable hosts only`() async throws {
        // There's no subnet to scan in a test, so check the probe it is built on.
        let tv = try await FakeTV.start()
        defer { tv.stop() }
        #expect(await TVDiscovery.isReachable(host: "127.0.0.1", port: tv.port, timeout: .seconds(1)) == .reachable)
        // Port 1 (tcpmux) has no listener. (A stopped fake TV's port can be reused at once by another test.)
        #expect(await TVDiscovery.isReachable(host: "127.0.0.1", port: 1, timeout: .seconds(1)) == .unreachable)
    }
}

@Suite("URLs from the TV")
struct TVURLTests {
    @Test func `icon URLs without a port get the TV's port`() {
        // What the user's TV (webOS, VS43UWA2A) handed out.
        let icon = URL(string: "https://192.168.1.106/resources/d69ec1e971ce6a51a1a039dc6fa3f993b3cc1f07/SMALL_APP_ICON.png")!
        #expect(fillingMissingPort(icon, mainPort: 3001, mainSecure: true).absoluteString
            == "https://192.168.1.106:3001/resources/d69ec1e971ce6a51a1a039dc6fa3f993b3cc1f07/SMALL_APP_ICON.png")
        #expect(fillingMissingPort(URL(string: "http://10.0.0.2/a.png")!, mainPort: 3001, mainSecure: true).port == 3000)
        let withPort = URL(string: "http://10.0.0.2:3000/a.png")!
        #expect(fillingMissingPort(withPort, mainPort: 3001) == withPort)
        let other = URL(string: "ftp://10.0.0.2/a")!
        #expect(fillingMissingPort(other) == other)
    }
}

@Suite("Which MAC to wake")
struct MACTests {
    let wired = "ac:5a:f0:44:40:48", wifi = "54:77:87:b0:a0:4e"

    @Test func `a connected state decides`() {
        #expect(TVController.orderMACs(wired: wired, wifi: wifi, wiredState: "disconnected", wifiState: "connected", deviceID: nil) == [wifi, wired])
        #expect(TVController.orderMACs(wired: wired, wifi: wifi, wiredState: "connected", wifiState: nil, deviceID: nil) == [wired, wifi])
    }

    @Test func `without states the firmware device_id decides (the user's wired TV)`() {
        #expect(TVController.orderMACs(wired: wired, wifi: wifi, wiredState: nil, wifiState: nil, deviceID: wired) == [wired, wifi])
    }

    @Test func `with nothing to go on, wired comes first`() {
        #expect(TVController.orderMACs(wired: wired, wifi: wifi, wiredState: nil, wifiState: nil, deviceID: nil) == [wired, wifi])
        #expect(TVController.orderMACs(wired: nil, wifi: wifi, wiredState: nil, wifiState: nil, deviceID: nil) == [wifi])
        #expect(TVController.orderMACs(wired: nil, wifi: nil, wiredState: nil, wifiState: nil, deviceID: nil).isEmpty)
    }
}
