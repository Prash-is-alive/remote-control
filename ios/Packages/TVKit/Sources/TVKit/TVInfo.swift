import Foundation

/// "About TV": everything the TV will say about itself, gathered from several APIs into labelled sections
/// (port of `backend/services/tv_info.py`). Each source is optional: if one fails the others still show,
/// and the failure is listed in `errors`.
public struct TVInfo: Sendable, Equatable {
    public struct Section: Sendable, Equatable, Identifiable {
        public let title: String
        public let items: [Item]
        public var id: String { title }
    }

    public struct Item: Sendable, Equatable, Identifiable {
        public let label: String
        public let value: String
        public var id: String { label }
    }

    public let sections: [Section]
    public let errors: [String]

    public subscript(title: String) -> [String: String]? {
        sections.first { $0.title == title }.map { Dictionary($0.items.map { ($0.label, $0.value) }, uniquingKeysWith: { a, _ in a }) }
    }

    static let soundOutputs = [
        "tv_speaker": "TV speakers", "external_arc": "HDMI ARC", "external_optical": "Optical",
        "bt_soundbar": "Bluetooth soundbar", "headphone": "Headphones", "lineout": "Line out",
        "tv_external_speaker": "TV speakers + external",
    ]
    static let panelMakers = [
        "LGD": "LG Display", "SDC": "Samsung Display", "BOE": "BOE", "AUO": "AU Optronics", "CSOT": "CSOT",
        "INX": "Innolux",
    ]
    static let displayTypes = ["LCD DISPLAY": "LCD", "OLED DISPLAY": "OLED"]
    static let powerLabels = [
        "Active": "On", "Screen Off": "Screen off (sound on)", "Screen Saver": "Screen saver",
        "Active Standby": "Standby", "Suspend": "Standby",
    ]
    static let falsyFlags: Set<String> = ["", "off", "false", "none", "not support", "vrr_off"]

    public typealias Request = @Sendable (_ uri: String, _ payload: JSONValue?) async throws -> JSONValue

    /// Gathers everything. The first request has no safety net: if the TV is off it throws once instead of
    /// listing every failed source.
    public static func gather(
        request: Request, ip: String, mac: String?, appName: @Sendable (String) async -> String?
    ) async throws -> TVInfo {
        var errors: [String] = []

        func fetch(_ label: String, _ uri: String, _ payload: JSONValue? = nil) async -> JSONValue {
            do { return try await request(uri, payload) } catch {
                errors.append("\(label): \(TVError(error).message)")
                return [:]
            }
        }
        func setting(_ category: String, _ key: String) async -> JSONValue? {
            await fetch(key, "settings/getSystemSettings", ["category": .string(category), "keys": [.string(key)]])["settings"]?[key]
        }

        let sw = try await request("com.webos.service.update/getCurrentSWInformation", nil)
        let system = await fetch("system info", "system/getSystemInfo")
        let cfg = await fetch("hardware config", "config/getConfigs", ["configNames": ["tv.nyx.*", "tv.model.*"]])["configs"] ?? [:]
        let net = await fetch("network", "com.webos.service.connectionmanager/getinfo")
        let inputs = await fetch("inputs", "com.webos.service.eim/getAllInputStatus")["devices"]?.arrayValue ?? []
        let volumeRaw = await fetch("volume", "audio/getVolume")
        let volume = volumeRaw["volumeStatus"] ?? volumeRaw
        let sound = await fetch("sound output", "audio/getSoundOutput")["soundOutput"]
        let power = await fetch("power", "com.webos.service.tvpower/power/getPowerState")["state"]
        let appID = Foreground.appID(from: await fetch("current app", Foreground.uri, Foreground.payload))
        let deviceName = await setting("network", "deviceName")
        let backlight = await setting("picture", "backlight")
        let onScreen: String? = if let appID { await appName(appID) } else { nil }

        func model(_ key: String) -> JSONValue? { cfg["tv.model.\(key)"] }
        func nyx(_ key: String) -> JSONValue? { cfg["tv.nyx.\(key)"] }

        let wired = net["wiredInfo"]?["macAddress"]?.stringValue
        let wifi = net["wifiInfo"]?["macAddress"]?.stringValue
        let ownMAC = (mac ?? "").lowercased()
        let connection: String? =
            !ownMAC.isEmpty && ownMAC == (wired ?? "").lowercased() ? "Ethernet (wired)"
            : !ownMAC.isEmpty && ownMAC == (wifi ?? "").lowercased() ? "Wi-Fi" : nil

        let inches = text(model("moduleInchType"))
        let displayRaw = text(model("displayType"))
        let display = displayRaw.map { displayTypes[$0] ?? $0 }
        let screen: String? = inches.map { "\($0)\" \(display ?? "")".trimmingCharacters(in: .whitespaces) } ?? display
        let maker = text(model("moduleMakerType"))
        let backlightType = text(model("moduleBackLightType"))
        let firmware = text(nyx("firmwareVersion"))
            ?? text(sw["major_ver"]).map { "\($0).\(sw["minor_ver"]?.displayText ?? "None")" }
        let level = volume["volume"].flatMap { $0.isNull ? nil : $0 }
        let muted = volume["muteStatus"]?.isTruthy ?? false
        let powerState = text(power)
        let soundOutput = text(sound)
        let bootloader = text(nyx("bootloaderVersion")).flatMap { $0.split(separator: "/", omittingEmptySubsequences: false).first.map(String.init) }
        let wifiType = text(model("wifiType")).map { $0.replacingOccurrences(of: "WiFi_BT", with: "Wi-Fi + Bluetooth") }

        let sections: [Section?] = [
            section("Device", [
                ("Brand", text(model("TVBrandName"))),
                ("Manufacturer", text(model("TVManufacturer"))),
                ("Model", text(system["modelName"]) ?? text(model("modelname"))),
                ("Screen", screen),
                ("Panel", joined(maker.map { panelMakers[$0] ?? $0 }, backlightType.map { "\($0)-lit backlight" })),
                ("Serial number", text(model("serialnumber"))),
                ("Name on the network", text(deviceName)),
            ]),
            section("Software", [
                ("webOS", text(sw["product_name"])),
                ("Firmware", firmware),
                ("Platform version", text(nyx("platformVersion"))),
                ("Bootloader", bootloader.flatMap { $0.isEmpty ? nil : $0 }),
                ("OTA ID", text(nyx("otaId")) ?? text(sw["model_name"])),
                ("Region", joined(text(sw["country"]), text(sw["language_code"]))),
                ("Broadcast system", text(nyx("tvBroadcastSystem")) ?? text(system["receiverType"])),
            ]),
            section("Picture & sound", [
                ("HDR", yesNo(model("supportHDR"))),
                ("Dolby Vision", yesNo(model("supportDolbyVisionHDR"))),
                ("Variable refresh rate", yesNo(model("supportVRR"))),
                ("Local dimming", yesNo(model("supportLocalDimming"))),
                ("Speakers", text(model("audioSpkWatt")).flatMap { joined($0, text(model("soundModeType"))) }),
                ("Headphone output", yesNo(model("supportHeadPhone"))),
            ]),
            section("Network", [
                ("IP address", ip),
                ("Connected by", connection),
                ("Wired MAC", wired),
                ("Wi-Fi MAC", wifi),
                ("Wireless", wifiType.flatMap { $0.isEmpty ? nil : $0 }),
                ("Wake-on-LAN", yesNo(model("supportWol"))),
                ("Quick Start+", model("instantBoot")?.stringValue == "quickStartPlus" ? "Supported" : nil),
                ("USB ports", text(model("maxInputNumberUsb"))),
            ]),
            section("Inputs", inputs.map { device in
                (text(device["label"]) ?? text(device["id"]) ?? "Input", inputStatus(device, appOnScreen: appID))
            }),
            section("Right now", [
                ("Power", powerState.map { powerLabels[$0] ?? $0 }),
                ("On screen", onScreen),
                ("Volume", level.map { "\($0.displayText ?? "")\(muted ? " (muted)" : "")" }),
                ("Sound output", soundOutput.map { soundOutputs[$0] ?? $0 }),
                ("Backlight", text(backlight)),
            ]),
        ]
        return TVInfo(sections: sections.compactMap { $0 }, errors: errors)
    }

    /// "On screen", "Plugged in" (with the device's HDMI-CEC name when the TV reports one) or "Empty".
    static func inputStatus(_ device: JSONValue, appOnScreen: String?) -> String {
        let connected = device["connected"]?.isTruthy ?? false
        let label = text(device["label"])
        // Names a CEC device gives itself, under the keys different webOS versions use.
        let name = ["deviceName", "spdProductName", "cecDeviceName", "connectedDeviceName"]
            .lazy.compactMap { text(device[$0]) }.first { $0 != label }
        let onScreen = appOnScreen != nil && text(device["appId"]) == appOnScreen
        let status = onScreen ? "On screen" : connected ? "Plugged in" : "Empty"
        guard connected || onScreen, let name else { return status }
        return "\(status) · \(name)"
    }

    /// The value as text, or nil when Python would have treated it as missing (None or '').
    static func text(_ value: JSONValue?) -> String? {
        guard let value, let display = value.displayText, !display.isEmpty else { return nil }
        if case .bool(false) = value { return nil }
        return display
    }

    static func yesNo(_ value: JSONValue?) -> String? {
        guard let value, !value.isNull else { return nil }
        if case .string(let s) = value { return falsyFlags.contains(s.lowercased()) ? "No" : "Yes" }
        return value.isTruthy ? "Yes" : "No"
    }

    static func joined(_ parts: String?...) -> String? {
        let present = parts.compactMap { $0 }.filter { !$0.isEmpty }
        return present.isEmpty ? nil : present.joined(separator: " · ")
    }

    /// Drops rows whose value is unknown, and the whole section if nothing is left.
    static func section(_ title: String, _ items: [(String, String?)]) -> Section? {
        let rows = items.compactMap { label, value in value.flatMap { $0.isEmpty ? nil : Item(label: label, value: $0) } }
        return rows.isEmpty ? nil : Section(title: title, items: rows)
    }
}
