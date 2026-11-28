import SwiftUI
import TVKit

/// Round arrow pad: four sectors around a central OK key (port of `controls/dpad.js`).
///
/// Keys highlight on touch-down and send on lift, so a touch that turns into a swipe presses nothing (OK
/// would otherwise open whatever is highlighted on the TV). Arrows repeat while held. A horizontal swipe is
/// handed to the pager.
struct DPadView: View {
    let showsPageButton: Bool
    var onPageButton: () -> Void = {}
    var onSwipe: ((PadPager.Swipe) -> Void)?
    @Environment(RemoteModel.self) private var model
    @Environment(AppSettings.self) private var settings

    enum Zone: Equatable {
        case up, down, left, right, ok

        var button: RemoteButton {
            switch self {
            case .up: .up
            case .down: .down
            case .left: .left
            case .right: .right
            case .ok: .enter
            }
        }
    }

    @State private var pressed: Zone?
    @State private var hold: HoldRepeat?
    @State private var swiping = false
    @State private var tracking = false
    private static let okRadius: CGFloat = 0.18  // of the pad's width
    /// Smallest pad whose corner holds the page button clear of the circle:
    /// √2·(s/2 − 32) ≥ s/2 + 24  ⇔  s ≥ 334.
    private static let cornerFitSide: CGFloat = 334

    var body: some View {
        GeometryReader { proxy in
            // A circle in a square leaves the corners free: from 334 pt up, the 48 pt corner button (8 pt from
            // the edges) fits there without touching the circle, so only smaller pads give up a 60 pt strip.
            let full = min(proxy.size.width, proxy.size.height, 440)
            let inset: CGFloat = showsPageButton && full < Self.cornerFitSide ? 60 : 0
            let side = max(0, min(proxy.size.width - inset, proxy.size.height, 440))
            ZStack(alignment: settings.leftHanded ? .bottomTrailing : .bottomLeading) {
                pad(side: side)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                if showsPageButton {
                    Button(action: onPageButton) {
                        Image(systemName: "hand.point.up.left").font(.system(size: 22)).frame(width: 48, height: 48)
                    }
                    .buttonStyle(.press(.clear, pressed: .white.opacity(0.08), scale: 1, shape: Circle()))
                    .padding(8)
                    .accessibilityLabel("Switch to touchpad")
                }
            }
        }
    }

    private func pad(side: CGFloat) -> some View {
        ZStack {
            Circle().fill(.black)
            arrow(.up, side: side).offset(y: -side * 0.35)
            arrow(.down, side: side).rotationEffect(.degrees(180)).offset(y: side * 0.35)
            arrow(.left, side: side).rotationEffect(.degrees(-90)).offset(x: -side * 0.35)
            arrow(.right, side: side).rotationEffect(.degrees(90)).offset(x: side * 0.35)
            Circle()
                .fill(RadialGradient(colors: [Color(hex: 0x9A9A9D), Color(hex: 0x7D7D80)], center: UnitPoint(x: 0.5, y: 0.4), startRadius: 0, endRadius: side * 0.2))
                .frame(width: side * 0.35, height: side * 0.35)
            RoundedRectangle(cornerRadius: side * 0.35 * 0.52 * 0.24, style: .continuous)
                .fill(pressed == .ok ? Color(hex: 0x2A2A2D) : Color(hex: 0x050505))
                .frame(width: side * 0.35 * 0.52, height: side * 0.35 * 0.52)
                .shadow(color: .black.opacity(0.45), radius: 5, y: 4)
                .scaleEffect(pressed == .ok ? 0.92 : 1)
        }
        .frame(width: side, height: side)
        .animation(.easeOut(duration: 0.1), value: pressed)
        .contentShape(Circle())
        .gesture(gesture(side: side))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Arrow keys and OK")
        .accessibilityHint("Swipe up or down to move, double-tap for OK")
        .accessibilityAdjustableAction { direction in model.press(direction == .increment ? .up : .down) }
        .accessibilityAction { model.press(.enter) }
        .accessibilityAction(named: "Left") { model.press(.left) }
        .accessibilityAction(named: "Right") { model.press(.right) }
    }

    private func arrow(_ zone: Zone, side: CGFloat) -> some View {
        Triangle()
            .fill(pressed == zone ? .white : Color(hex: 0x8A8A8D))
            .frame(width: 22, height: 17)
    }

    private func zone(at point: CGPoint, side: CGFloat) -> Zone {
        let x = point.x - side / 2
        let y = point.y - side / 2
        if hypot(x, y) < side * Self.okRadius { return .ok }
        if abs(x) > abs(y) { return x > 0 ? .right : .left }
        return y > 0 ? .down : .up
    }

    private func gesture(side: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { value in
                if !tracking {
                    tracking = true
                    let zone = zone(at: value.startLocation, side: side)
                    pressed = zone
                    let model = self.model
                    hold = HoldRepeat(fire: zone == .ok ? nil : { model.press(zone.button) })
                }
                let t = value.translation
                if hold != nil, hypot(t.width, t.height) > cancelDistance {
                    hold?.end()
                    hold = nil
                    pressed = nil
                    if onSwipe != nil, abs(t.width) > abs(t.height) { swiping = true }
                }
                if swiping { onSwipe?(.changed(t.width)) }
            }
            .onEnded { value in
                if let hold, let zone = pressed {
                    let tap = !hold.fired && !hold.ended
                    hold.end()
                    if tap { model.press(zone.button) }
                }
                if swiping { onSwipe?(.ended(translation: value.translation.width, velocity: value.velocity.width)) }
                hold = nil
                pressed = nil
                swiping = false
                tracking = false
            }
    }
}

nonisolated struct Triangle: Shape {
    func path(in rect: CGRect) -> Path {
        Path { p in
            p.move(to: CGPoint(x: rect.midX, y: rect.minY))
            p.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
            p.addLine(to: CGPoint(x: rect.minX, y: rect.maxY))
            p.closeSubpath()
        }
    }
}
