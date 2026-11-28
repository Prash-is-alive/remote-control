import ActivityKit
import AppIntents
import Foundation

/// The remote's Live Activity: what the Dynamic Island and the Lock Screen show while the app is in the
/// background. Compiled into both the app and the widget extension.
nonisolated struct RemoteActivityAttributes: ActivityAttributes {
    nonisolated struct ContentState: Codable, Hashable, Sendable {
        /// What's on the TV ("YouTube", "Home screen") or why nothing is ("TV is off").
        var title: String
        /// The line under it: what to do next, or where it's playing.
        var detail: String
        var isOn: Bool
        var volume: Int?
        var muted: Bool
        /// The app can't read the TV's playback state, so the play/pause button remembers what it sent last.
        var paused: Bool
        /// An action is on its way to the TV (shown as a faint spinner in place of the volume).
        var busy: Bool = false
        /// Optional in the stored form so a Live Activity started by an older build still decodes.
        private var pageIndex: Int?

        /// Which set of buttons the island shows.
        var page: IslandPage {
            get { pageIndex.flatMap(IslandPage.init(rawValue:)) ?? .playback }
            set { pageIndex = newValue.rawValue }
        }

        init(title: String, detail: String, isOn: Bool, volume: Int?, muted: Bool, paused: Bool, page: IslandPage = .playback) {
            self.title = title
            self.detail = detail
            self.isOn = isOn
            self.volume = volume
            self.muted = muted
            self.paused = paused
            pageIndex = page.rawValue
        }
    }

    /// The TV's model name, or "LG TV".
    var tvName: String
}

/// The island's button sets, switched with the tile at its top left. Every button stays 44 pt.
nonisolated enum IslandPage: Int, Sendable, CaseIterable {
    case playback, arrows, shortcuts

    var next: IslandPage { IslandPage(rawValue: (rawValue + 1) % IslandPage.allCases.count) ?? .playback }

    /// The glyph on the page tile.
    var symbol: String {
        switch self {
        case .playback: "playpause.fill"
        case .arrows: "dpad.fill"
        case .shortcuts: "square.grid.2x2.fill"
        }
    }

    var name: String {
        switch self {
        case .playback: "Playback"
        case .arrows: "Arrows"
        case .shortcuts: "Shortcuts"
        }
    }
}

/// A button in the island or on the Lock Screen.
nonisolated enum IslandAction: String, Sendable, CaseIterable {
    // Playback page
    case power, volumeDown, mute, volumeUp, playPause
    // Arrows page
    case left, up, ok, down, right
    // Shortcuts page (plus Apps, a link that opens the app)
    case back, home, channelDown, channelUp
    /// The page tile.
    case nextPage

    var label: String {
        switch self {
        case .power: "Power"
        case .volumeDown: "Volume down"
        case .mute: "Mute"
        case .volumeUp: "Volume up"
        case .playPause: "Play or pause"
        case .left: "Left"
        case .up: "Up"
        case .ok: "OK"
        case .down: "Down"
        case .right: "Right"
        case .back: "Back"
        case .home: "Home"
        case .channelDown: "Channel down"
        case .channelUp: "Channel up"
        case .nextPage: "More buttons"
        }
    }
}

/// Opens the app on its Apps sheet (the island's Apps button).
nonisolated enum IslandLink {
    static let scheme = "smartremote"
    static let apps = URL(string: "smartremote://apps")!
}

/// Runs a button press in the app's process: for a `LiveActivityIntent` in both targets, iOS performs it
/// in the app (waking it in the background if needed), which holds the TV connection and the pairing key.
struct IslandButtonIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "TV remote button"
    static let isDiscoverable = false

    @Parameter(title: "Button") var action: String

    init() {}

    init(_ action: IslandAction) {
        self.action = action.rawValue
    }

    func perform() async throws -> some IntentResult {
        if let action = IslandAction(rawValue: action) {
            await IslandActionHandler.perform(action)
        }
        return .result()
    }
}
