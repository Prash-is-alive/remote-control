import Foundation

/// Sleep timer bookkeeping (the countdown the backend's `services/sleep_timer.py` ran in-process).
///
/// On iOS the app is suspended in the background, so an in-app countdown can't be trusted to fire. The
/// timer is either set on the TV itself (when `TVController.setTVSleepTimer` confirms the TV took it), or
/// kept as a deadline here: the app turns the TV off when the deadline passes while it's open, schedules a
/// local notification for the deadline, and on returning to the foreground acts on a missed deadline.
public struct SleepTimer: Codable, Sendable, Equatable {
    public enum Mode: String, Codable, Sendable {
        /// The TV runs the countdown; the phone only shows it.
        case onTV
        /// The app runs it and must be in the foreground to act on it.
        case inApp
    }

    public var endsAt: Date
    public var mode: Mode

    public init(endsAt: Date, mode: Mode) {
        self.endsAt = endsAt
        self.mode = mode
    }

    /// The choices offered (same as the web app).
    public static let choices = [15, 30, 45, 60, 90, 120]
    /// A deadline missed by more than this while the app was suspended is dropped instead of acted on,
    /// so opening the app hours later doesn't switch the TV off.
    public static let lateGrace: TimeInterval = 10 * 60
    public static let maxMinutes = 12 * 60

    public static func starting(minutes: Int, mode: Mode, now: Date = .now) -> SleepTimer {
        SleepTimer(endsAt: now.addingTimeInterval(TimeInterval(min(minutes, maxMinutes) * 60)), mode: mode)
    }

    /// Seconds left (0 once due).
    public func remaining(now: Date = .now) -> TimeInterval {
        max(0, endsAt.timeIntervalSince(now))
    }

    public enum Due: Equatable, Sendable {
        case notYet
        /// Turn the TV off now.
        case turnOff
        /// The deadline passed long ago (app was suspended): just clear it.
        case expired
        /// The TV handles it; clear the display once the time has passed.
        case handledByTV
    }

    public func check(now: Date = .now) -> Due {
        guard now >= endsAt else { return .notYet }
        if mode == .onTV { return .handledByTV }
        return now.timeIntervalSince(endsAt) <= Self.lateGrace ? .turnOff : .expired
    }

    /// "15 min", "1 h 30 min", "2 h" (port of `formatMinutes` in `ui/helpers.js`; rounds up).
    public static func format(seconds: TimeInterval) -> String {
        let minutes = Int((seconds / 60).rounded(.up))
        if minutes < 60 { return "\(minutes) min" }
        let rest = minutes % 60
        return rest == 0 ? "\(minutes / 60) h" : "\(minutes / 60) h \(rest) min"
    }
}
