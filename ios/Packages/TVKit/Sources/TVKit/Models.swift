import Foundation

public enum TVPower: String, Sendable, Equatable {
    case on, screenOff, off

    /// `POWER_STATES` in `backend/services/status.py`. Unknown states count as on.
    public init(webOSState state: String) {
        switch state {
        case "Screen Off": self = .screenOff
        case "Active Standby", "Suspend", "Power Off": self = .off
        default: self = .on  // "Active", "Screen Saver", anything new
        }
    }
}

/// States reported by `com.webos.service.tvpower/power/getPowerState` (`backend/tv/client.py`).
public enum PowerStates {
    public static let screenOn: Set<String> = ["Active"]
    public static let screenOff: Set<String> = ["Screen Off", "Screen Saver"]
}

/// Live status (port of `StatusHub.state` plus what the web app derived from it).
public struct TVStatus: Sendable, Equatable {
    public var configured = false
    public var connected = false
    public var paired = false
    /// The TV is showing its "Allow" prompt right now.
    public var awaitingAllow = false
    public var power: TVPower?
    public var volume: Int?
    public var muted: Bool?
    public var appID: String?
    public var appTitle: String?
    /// Why the last connection attempt failed, or why the connection dropped.
    public var lastError: TVError?
    /// The TV's MAC for the connection it's using (offered for Wake-on-LAN when none is set).
    public var reportedMAC: String?
    /// Every MAC the TV reported (wired and Wi-Fi), the active one first. Wake-on-LAN goes to all of them.
    public var reportedMACs: [String] = []

    public init() {}

    /// "The TV is off" is a normal state, not an error: no banner, controls explain it.
    public var tvIsOff: Bool { !connected && power == .off }

    /// Volume subscription payload: nested `volumeStatus` (webOS 5+) or flat; mute under one of three names.
    public mutating func applyVolume(_ payload: JSONValue) {
        let status = payload["volumeStatus"] ?? payload
        volume = status["volume"]?.intValue
        let muteValue = status["muteStatus"] ?? status["muted"] ?? status["mute"]
        muted = muteValue.map(\.isTruthy)
    }

    public mutating func applyPower(_ payload: JSONValue) {
        if let state = payload["state"]?.stringValue, !state.isEmpty {
            power = TVPower(webOSState: state)
        }
    }
}

public enum Foreground {
    public static let uri = "com.webos.applicationManager/getForegroundAppInfo"
    /// `extraInfo` lists every window in front, not just the app underneath the Home screen.
    public static let payload: JSONValue = ["extraInfo": true]
    public static let homeAppID = "com.webos.app.fullhome"

    /// The app actually in front (port of `LGWebOSTV.foreground_from`).
    /// On webOS 5 the Home screen is a separate window drawn over the running app, so the plain appId
    /// keeps naming that app while Home is showing. A HOME-type window means the Home screen is up.
    public static func appID(from payload: JSONValue) -> String? {
        guard let windows = payload["foregroundAppInfo"]?.arrayValue else {
            return nonEmpty(payload["appId"]?.stringValue)
        }
        for window in windows where window["windowType"]?.stringValue == "_WEBOS_WINDOW_TYPE_HOME" {
            return nonEmpty(window["appId"]?.stringValue) ?? homeAppID
        }
        return windows.lazy.compactMap { nonEmpty($0["appId"]?.stringValue) }.first
    }

    private static func nonEmpty(_ s: String?) -> String? {
        guard let s, !s.isEmpty else { return nil }
        return s
    }
}

public struct TVApp: Sendable, Identifiable, Equatable, Hashable {
    public let id: String
    public let title: String
    /// CSS colour from the TV (`bgColor` or `iconColor`), e.g. "#1A1A1A".
    public let backgroundColor: String?
    public let isSystemApp: Bool
    public let iconURL: URL?

    public init(id: String, title: String, backgroundColor: String?, isSystemApp: Bool, iconURL: URL?) {
        self.id = id
        self.title = title
        self.backgroundColor = backgroundColor
        self.isSystemApp = isSystemApp
        self.iconURL = iconURL
    }

    /// Launch points in launcher order (port of `list_apps`).
    public static func list(from payload: JSONValue) -> [TVApp] {
        (payload["launchPoints"]?.arrayValue ?? []).compactMap { point in
            guard let id = point["id"]?.stringValue, !id.isEmpty else { return nil }
            let title = point["title"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 } ?? id
            let icon = point["icon"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 } ?? point["largeIcon"]?.stringValue
            let color = point["bgColor"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 } ?? point["iconColor"]?.stringValue
            return TVApp(
                id: id, title: title, backgroundColor: color,
                isSystemApp: point["systemApp"]?.isTruthy ?? false, iconURL: icon.flatMap(URL.init(string:)))
        }
    }
}

public struct TVInput: Sendable, Identifiable, Equatable, Hashable {
    public let id: String
    public let label: String
    public let connected: Bool
    public let appID: String?
    public let iconURL: URL?

    public init(id: String, label: String, connected: Bool, appID: String?, iconURL: URL?) {
        self.id = id
        self.label = label
        self.connected = connected
        self.appID = appID
        self.iconURL = iconURL
    }

    /// External inputs (port of `list_inputs`).
    public static func list(from payload: JSONValue) -> [TVInput] {
        (payload["devices"]?.arrayValue ?? []).compactMap { device in
            guard let id = device["id"]?.stringValue, !id.isEmpty else { return nil }
            let label = device["label"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 } ?? id
            return TVInput(
                id: id, label: label, connected: device["connected"]?.isTruthy ?? false,
                appID: device["appId"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 },
                iconURL: device["icon"]?.stringValue.flatMap(URL.init(string:)))
        }
    }
}
