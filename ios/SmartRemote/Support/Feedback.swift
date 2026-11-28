import SwiftUI
import UIKit

/// Haptics, fired on the same frame as the visual change they belong to. Off when the user turns
/// "Haptics" off in Settings.
///
/// Uses the view-anchored generators (iOS 17.5+, the replacement for the plain initialisers), prepared ahead
/// so the first tap isn't late or dropped. iOS only plays these when Settings → Sounds & Haptics →
/// System Haptics is on; apps can't read that setting, so Settings in the app has a "Test haptics" button.
enum Haptics {
    nonisolated(unsafe) static var enabled = true

    private static var anchor: UIView?
    private static var tapGenerator: UIImpactFeedbackGenerator?
    private static var heavyGenerator: UIImpactFeedbackGenerator?
    private static var grabGenerator: UIImpactFeedbackGenerator?
    private static var selectionGenerator: UISelectionFeedbackGenerator?
    private static var notificationGenerator: UINotificationFeedbackGenerator?

    /// The key window's root view, which the generators are attached to.
    private static func currentAnchor() -> UIView? {
        UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first(where: \.isKeyWindow)?.rootViewController?.view
    }

    /// (Re)creates the generators when the window changes.
    private static func ensureGenerators() {
        let view = currentAnchor()
        guard tapGenerator == nil || view !== anchor else { return }
        anchor = view
        if #available(iOS 17.5, *), let view {
            tapGenerator = UIImpactFeedbackGenerator(style: .medium, view: view)
            heavyGenerator = UIImpactFeedbackGenerator(style: .heavy, view: view)
            grabGenerator = UIImpactFeedbackGenerator(style: .rigid, view: view)
            selectionGenerator = UISelectionFeedbackGenerator(view: view)
            notificationGenerator = UINotificationFeedbackGenerator(view: view)
        } else {
            tapGenerator = UIImpactFeedbackGenerator(style: .medium)
            heavyGenerator = UIImpactFeedbackGenerator(style: .heavy)
            grabGenerator = UIImpactFeedbackGenerator(style: .rigid)
            selectionGenerator = UISelectionFeedbackGenerator()
            notificationGenerator = UINotificationFeedbackGenerator()
        }
        prepare()
    }

    /// Wake the Taptic Engine so the next feedback plays at once (call when touches begin, or on appear).
    static func prepare() {
        tapGenerator?.prepare()
        selectionGenerator?.prepare()
    }

    private static func play(_ body: () -> Void) {
        guard enabled else { return }
        ensureGenerators()
        body()
    }

    /// A button press.
    static func tap() { play { tapGenerator?.impactOccurred(intensity: 0.8); tapGenerator?.prepare() } }
    /// Power and other weighty presses.
    static func heavy() { play { heavyGenerator?.impactOccurred() } }
    /// Detents: every 10 volume steps, page changes.
    static func tick() { play { selectionGenerator?.selectionChanged(); selectionGenerator?.prepare() } }
    /// A drag starting (volume slider, scroll strip).
    static func grab() { play { grabGenerator?.impactOccurred(intensity: 0.8) } }
    static func success() { play { notificationGenerator?.notificationOccurred(.success) } }
    static func warning() { play { notificationGenerator?.notificationOccurred(.warning) } }
}

/// Press-and-hold repeat shared by every repeating control (port of `holdRepeat` in `controls/buttons.js`):
/// after `delay` the action fires, then repeats every `interval`, for at most `maxDuration`.
final class HoldRepeat {
    static let delay: Duration = .milliseconds(420)
    static let interval: Duration = .milliseconds(130)
    static let maxDuration: Duration = .seconds(10)

    /// Holds running now. All of them end when the app goes to the background (a hidden app may never
    /// see the finger lift).
    private static var active: [ObjectIdentifier: HoldRepeat] = [:]

    static func endAll() {
        active.values.forEach { $0.end() }
    }

    private(set) var fired = false
    private(set) var ended = false
    private var task: Task<Void, Never>?
    private let onEnd: () -> Void

    init(fire: (() -> Void)?, onEnd: @escaping () -> Void = {}) {
        self.onEnd = onEnd
        Self.active[ObjectIdentifier(self)] = self
        guard let fire else { return }
        task = Task { [weak self] in
            let started = ContinuousClock.now
            do { try await Task.sleep(for: Self.delay) } catch { return }
            self?.fired = true
            fire()
            while !Task.isCancelled {
                do { try await Task.sleep(for: Self.interval) } catch { return }
                if ContinuousClock.now - started > Self.maxDuration {
                    self?.end()
                    return
                }
                fire()
            }
        }
    }

    func end() {
        guard !ended else { return }
        ended = true
        task?.cancel()
        Self.active[ObjectIdentifier(self)] = nil
        onEnd()
    }
}

/// Movement (pt) after which a press counts as a slide or swipe and is cancelled.
let cancelDistance: CGFloat = 12

/// A button that highlights on touch-down and sends on lift, so brushing it doesn't press it; sliding away
/// cancels; holding still repeats (channel, ◀ ▶, volume ±).
struct HoldButton<Label: View>: View {
    var repeats = true
    var background: Color = .clear
    var pressedBackground: Color = Theme.surfacePress
    let action: () -> Void
    @ViewBuilder let label: () -> Label

    @State private var pressed = false
    @State private var hold: HoldRepeat?
    @State private var cancelled = false

    var body: some View {
        label()
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(pressed ? pressedBackground : background)
            .contentShape(Rectangle())
            .animation(Theme.pressSpring, value: pressed)
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        if hold == nil, !cancelled {
                            pressed = true
                            let action = self.action
                            hold = HoldRepeat(fire: repeats ? action : nil)
                        } else if hold != nil, hypot(value.translation.width, value.translation.height) > cancelDistance {
                            finish(commit: false)
                        }
                    }
                    .onEnded { _ in
                        finish(commit: true)
                        cancelled = false
                    }
            )
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { action() }
    }

    private func finish(commit: Bool) {
        guard let hold else { return }
        let tap = !hold.fired && !hold.ended
        hold.end()
        self.hold = nil
        pressed = false
        if commit, tap { action() } else if !commit { cancelled = true }
    }
}

/// Instant press feedback for ordinary buttons: colour on touch-down and a slight scale (none with
/// Reduce Motion).
struct PressStyle: ButtonStyle {
    var background: Color = Theme.surface
    var pressed: Color = Theme.surfacePress
    var foreground: Color = Theme.text
    var scale: CGFloat = 0.96
    var shape: AnyShape = AnyShape(Capsule())
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(foreground)
            .background(configuration.isPressed ? pressed : background, in: shape)
            .contentShape(shape)
            .scaleEffect(configuration.isPressed && !reduceMotion ? scale : 1)
            .animation(Theme.pressSpring, value: configuration.isPressed)
    }
}

extension ButtonStyle where Self == PressStyle {
    static func press(
        _ background: Color = Theme.surface, pressed: Color = Theme.surfacePress, foreground: Color = Theme.text,
        scale: CGFloat = 0.96, shape: some Shape = Capsule()
    ) -> PressStyle {
        PressStyle(background: background, pressed: pressed, foreground: foreground, scale: scale, shape: AnyShape(shape))
    }
}
