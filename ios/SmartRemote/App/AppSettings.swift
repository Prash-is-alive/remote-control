import Foundation
import Observation
import TVKit

/// Per-phone preferences (the web app's `remoteSettings` in localStorage) plus the TV address.
@Observable
final class AppSettings {
    private let defaults: UserDefaults

    var pointerSpeed: Double { didSet { defaults.set(pointerSpeed, forKey: "speed") } }
    var scrollSpeed: Double { didSet { defaults.set(scrollSpeed, forKey: "scrollSpeed") } }
    var naturalScrolling: Bool { didSet { defaults.set(naturalScrolling, forKey: "natural") } }
    var haptics: Bool {
        didSet {
            defaults.set(haptics, forKey: "haptics")
            Haptics.enabled = haptics
        }
    }
    /// Scroll strip and ◀ ▶ on the left of the touchpad; in landscape the pads sit on the left.
    var leftHanded: Bool { didSet { defaults.set(leftHanded, forKey: "leftHanded") } }
    /// Last pad page (0 touchpad, 1 arrow pad).
    var page: Int { didSet { defaults.set(page, forKey: "page") } }
    var tvHost: String { didSet { defaults.set(tvHost, forKey: "tvHost") } }
    var tvMAC: String { didSet { defaults.set(tvMAC, forKey: "tvMAC") } }
    /// Talk to the built-in demo TV instead of a real one.
    var demoMode: Bool { didSet { defaults.set(demoMode, forKey: "demoMode") } }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        defaults.register(defaults: [
            "speed": 1.5, "scrollSpeed": 1.0, "natural": true, "haptics": true, "leftHanded": true, "page": 0,
            "tvHost": "", "tvMAC": "", "demoMode": false,
        ])
        pointerSpeed = defaults.double(forKey: "speed")
        scrollSpeed = defaults.double(forKey: "scrollSpeed")
        naturalScrolling = defaults.bool(forKey: "natural")
        haptics = defaults.bool(forKey: "haptics")
        leftHanded = defaults.bool(forKey: "leftHanded")
        page = defaults.integer(forKey: "page")
        tvHost = defaults.string(forKey: "tvHost") ?? ""
        tvMAC = defaults.string(forKey: "tvMAC") ?? ""
        demoMode = defaults.bool(forKey: "demoMode")
        Haptics.enabled = haptics
    }

    var isConfigured: Bool { demoMode || Self.isValidIPv4(tvHost) }

    static func isValidIPv4(_ text: String) -> Bool {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        return parts.count == 4 && parts.allSatisfy { part in
            guard let n = Int(part), (0...255).contains(n), String(n) == part else { return false }
            return true
        }
    }

    var sleepTimer: SleepTimer? {
        get { defaults.data(forKey: "sleepTimer").flatMap { try? JSONDecoder().decode(SleepTimer.self, from: $0) } }
        set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: "sleepTimer") }
    }
}
