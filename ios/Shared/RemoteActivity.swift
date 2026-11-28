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
    }

    /// The TV's model name, or "LG TV".
    var tvName: String
}

/// A button in the island or on the Lock Screen.
nonisolated enum IslandAction: String, Sendable, CaseIterable {
    case power, volumeDown, mute, volumeUp, playPause

    var label: String {
        switch self {
        case .power: "Power"
        case .volumeDown: "Volume down"
        case .mute: "Mute"
        case .volumeUp: "Volume up"
        case .playPause: "Play or pause"
        }
    }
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
