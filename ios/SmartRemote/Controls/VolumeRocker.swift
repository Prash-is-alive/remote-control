import SwiftUI
import TVKit

/// Volume rocker that doubles as a slider (port of `controls/volume.js`).
///   tap + / −        one step on release; hold to repeat
///   press and drag   slide the volume: the fill follows the finger 1:1 relative to where it started
///                    (touching the middle never jumps to 50) and rubber-bands past 0 and 100.
/// While sliding, the newest level goes out at most every 60 ms, plus once on release, and live status is
/// ignored until 0.7 s after release so the number doesn't fight the finger. A haptic tick every 10 steps.
struct VolumeRocker: View {
    @Environment(RemoteModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private static let dragThreshold: CGFloat = 8
    private static let sendEvery: Duration = .milliseconds(60)
    private static let settleAfter: Duration = .milliseconds(700)

    @State private var level: Double = 0
    @State private var scrubbing = false
    @State private var settleUntil = ContinuousClock.now
    @State private var gesture: Gesture?
    @State private var lastSent = -1
    @State private var lastSentAt = ContinuousClock.now - .seconds(1)
    @State private var pendingSend: Task<Void, Never>?
    @State private var pressedStep = 0

    struct Gesture {
        var startLevel: Double
        var step: Int  // +1, -1, or 0 for the label in the middle
        var hold: HoldRepeat?
        var lastTick: Int
        var refused = false
    }

    var body: some View {
        GeometryReader { proxy in
            let height = proxy.size.height
            ZStack {
                Theme.surface
                // The fill shows the level.
                VStack(spacing: 0) {
                    Spacer(minLength: 0)
                    Rectangle()
                        .fill(fillColor)
                        .frame(height: height * CGFloat(min(max(level, 0), 100) / 100))
                }
                .animation(scrubbing ? nil : Theme.moveSpring, value: level)
                VStack(spacing: 0) {
                    stepArea("plus", step: 1)
                    label
                    stepArea("minus", step: -1)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 30, style: .continuous))
            .scaleEffect(scrubbing && !reduceMotion ? 1.03 : 1)
            .animation(Theme.pressSpring, value: scrubbing)
            .contentShape(RoundedRectangle(cornerRadius: 30, style: .continuous))
            .gesture(drag(height: height))
        }
        .onChange(of: model.status.volume, initial: true) { _, volume in
            guard let volume, !scrubbing, ContinuousClock.now >= settleUntil else { return }
            level = Double(volume)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Volume")
        .accessibilityValue(model.status.muted == true ? "Muted" : "\(Int(level))")
        .accessibilityAdjustableAction { direction in
            model.press(direction == .increment ? .volumeUp : .volumeDown)
        }
    }

    private var muted: Bool { model.status.muted == true }

    private var fillColor: Color {
        if scrubbing { return .white.opacity(0.2) }
        return muted ? Color(red: 1, green: 0.42, blue: 0.38).opacity(0.10) : .white.opacity(0.09)
    }

    private func stepArea(_ symbol: String, step: Int) -> some View {
        Image(systemName: symbol)
            .font(.system(size: 26, weight: .regular))
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(pressedStep == step ? Theme.surfacePress : .clear)
            .animation(Theme.pressSpring, value: pressedStep)
    }

    private var label: some View {
        VStack(spacing: 2) {
            Text("VOL").font(.system(size: 17)).tracking(0.5)
            Group {
                if scrubbing {
                    Text("\(Int(level.rounded()))").font(.system(size: 22, weight: .semibold)).foregroundStyle(Theme.text)
                } else if model.isLive {
                    Text(muted ? "Muted" : model.status.volume.map(String.init) ?? "")
                        .font(.system(size: 12))
                        .foregroundStyle(muted ? Theme.danger : Color(hex: 0xC4C4C8))
                } else {
                    Text(" ").font(.system(size: 12))
                }
            }
            .monospacedDigit()
            .contentTransition(.numericText())
        }
        .padding(.vertical, 4)
    }

    private func drag(height: CGFloat) -> some SwiftUI.Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                if gesture == nil {
                    begin(at: value.startLocation, height: height)
                }
                guard var g = gesture, !g.refused, !(g.hold?.fired ?? false) else { return }
                let dy = value.translation.height
                if !scrubbing {
                    guard abs(dy) >= Self.dragThreshold else { return }
                    scrubbing = true
                    g.hold?.end()  // a slide, not a press: no step and no repeat
                    g.hold = nil
                    pressedStep = 0
                    Haptics.grab()
                }
                // The full height is the full 0-100 range, so the fill edge stays under the finger.
                level = resist(g.startLevel - Double(dy / height) * 100)
                let target = Int(min(max(level, 0), 100).rounded())
                let tick = Int((Double(target) / 10).rounded())
                if tick != g.lastTick {
                    g.lastTick = tick
                    Haptics.tick()
                }
                gesture = g
                send(target)
            }
            .onEnded { _ in
                guard let g = gesture else { return }
                gesture = nil
                pressedStep = 0
                if scrubbing {
                    scrubbing = false
                    level = min(max(level, 0), 100).rounded()
                    send(Int(level), final: true)
                    settleUntil = .now + Self.settleAfter
                } else if let hold = g.hold, g.step != 0, !hold.fired, !hold.ended {
                    hold.end()
                    model.press(g.step > 0 ? .volumeUp : .volumeDown)
                } else {
                    g.hold?.end()
                }
            }
    }

    private func begin(at point: CGPoint, height: CGFloat) {
        guard !model.tvIsOff else {
            model.show(RemoteModel.tvOffMessage)
            gesture = Gesture(startLevel: level, step: 0, hold: nil, lastTick: 0, refused: true)
            return
        }
        let step = point.y < height / 3 ? 1 : point.y > height * 2 / 3 ? -1 : 0
        pressedStep = step
        let model = self.model
        let hold = step == 0 ? nil : HoldRepeat(fire: { model.press(step > 0 ? .volumeUp : .volumeDown) })
        gesture = Gesture(startLevel: level, step: step, hold: hold, lastTick: Int((level / 10).rounded()))
    }

    /// Rubber-band resistance for values dragged past 0 or 100.
    private func resist(_ value: Double) -> Double {
        if value > 100 { return 100 + Double(rubberband(CGFloat(value - 100), dimension: 10)) }
        if value < 0 { return Double(rubberband(CGFloat(value), dimension: 10)) }
        return value
    }

    private func send(_ target: Int, final: Bool = false) {
        pendingSend?.cancel()
        let wait = Self.sendEvery - (ContinuousClock.now - lastSentAt)
        if final || wait <= .zero {
            flush(target)
        } else {
            pendingSend = Task {
                try? await Task.sleep(for: wait)
                if !Task.isCancelled { flush(target) }
            }
        }
    }

    private func flush(_ target: Int) {
        guard target != lastSent else { return }
        lastSent = target
        lastSentAt = .now
        model.setVolume(target)
    }
}
