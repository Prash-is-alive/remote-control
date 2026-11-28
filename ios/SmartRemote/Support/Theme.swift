import SwiftUI

/// Colours and shapes from `frontend/css/styles.css`, so the app looks like the web remote.
enum Theme {
    static let bg = Color(hex: 0x232325)
    static let surface = Color(hex: 0x48484B)
    static let surfacePress = Color(hex: 0x5C5C60)
    static let card = Color(hex: 0x2C2C2F)
    static let cardPress = Color(hex: 0x38383B)
    static let sheet = Color(hex: 0x222224)
    static let pad = Color(hex: 0x18181A)
    static let pill = Color(hex: 0x0C0C0D)
    static let pillPress = Color(hex: 0x1E1E20)
    static let text = Color(hex: 0xF2F2F3)
    static let muted = Color(hex: 0x8E8E93)
    static let faint = Color(hex: 0x5A5A5F)
    static let accent = Color(hex: 0x8B97FF)
    static let power = Color(hex: 0xE5483E)
    static let powerPress = Color(hex: 0xC93B32)
    static let ok = Color(hex: 0x34C759)
    static let danger = Color(hex: 0xFF6B61)
    static let mutedBackground = Color(hex: 0x5A2A2A)
    static let mutedForeground = Color(hex: 0xFFB4AE)
    static let keyRed = Color(hex: 0xF0588D)
    static let keyGreen = Color(hex: 0x3D9C94)
    static let keyYellow = Color(hex: 0xF0913A)
    static let keyBlue = Color(hex: 0x3F8FE0)

    /// Press feedback: critically damped, quick (Apple's default UI spring, no overshoot).
    static let pressSpring = Animation.spring(response: 0.22, dampingFraction: 1)
    /// Layout and value changes.
    static let moveSpring = Animation.spring(response: 0.35, dampingFraction: 1)
}

extension Color {
    init(hex: UInt32) {
        self.init(
            .sRGB,
            red: Double(hex >> 16 & 0xFF) / 255,
            green: Double(hex >> 8 & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255,
            opacity: 1)
    }

    /// A CSS colour from the TV ("#1A1A1A" or "#fff"), or nil.
    init?(css: String?) {
        guard var text = css?.trimmingCharacters(in: .whitespaces), text.hasPrefix("#") else { return nil }
        text.removeFirst()
        if text.count == 3 { text = text.map { "\($0)\($0)" }.joined() }
        guard text.count == 6, let value = UInt32(text, radix: 16) else { return nil }
        self.init(hex: value)
    }
}
