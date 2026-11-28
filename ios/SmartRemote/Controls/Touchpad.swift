import SwiftUI
import TVKit
import UIKit

/// Touchpad card: the touch surface, the scroll strip and the ◀ ▶ pair on one side (left by default,
/// right when left-handed is off), and the corner button to switch to the arrow pad on the other.
struct TouchpadCard: View {
    let showsPageButton: Bool
    var onPageButton: () -> Void = {}
    @Environment(RemoteModel.self) private var model
    @Environment(AppSettings.self) private var settings
    @State private var used = false

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 26, style: .continuous).fill(Theme.pad)
            TouchSurface(model: model, settings: settings, onFirstTouch: { used = true })
            Text("Drag to move · Tap to click\nTwo fingers to scroll\nTwo-finger tap = Back")
                .font(.footnote)
                .lineSpacing(6)
                .multilineTextAlignment(.center)
                .foregroundStyle(.white.opacity(0.28))
                .padding(.horizontal, 64)
                .opacity(used ? 0 : 1)
                .animation(.easeOut(duration: 0.3), value: used)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            HStack {
                if settings.leftHanded { sideControls; Spacer(); pageButton } else { pageButton; Spacer(); sideControls }
            }
            .padding(12)
        }
        .clipShape(RoundedRectangle(cornerRadius: 26, style: .continuous))
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Touchpad")
    }

    private var sideControls: some View {
        VStack(alignment: settings.leftHanded ? .leading : .trailing, spacing: 16) {
            Spacer(minLength: 4)
            ScrollStrip { dy in model.addScroll(dx: 0, dy: dy * 1.5) }
                .frame(width: 38)
                .frame(maxHeight: 300)
            Spacer(minLength: 4)
            HStack(spacing: 0) {
                HoldButton(pressedBackground: .white.opacity(0.14), action: { model.press(.left) }) {
                    Image(systemName: "chevron.left").font(.system(size: 20, weight: .medium))
                }
                .accessibilityLabel("Left")
                Rectangle().fill(.white.opacity(0.08)).frame(width: 1)
                HoldButton(pressedBackground: .white.opacity(0.14), action: { model.press(.right) }) {
                    Image(systemName: "chevron.right").font(.system(size: 20, weight: .medium))
                }
                .accessibilityLabel("Right")
            }
            .frame(width: 113, height: 44)
            .background(.white.opacity(0.07))
            .clipShape(Capsule())
        }
        .frame(width: 113)
    }

    @ViewBuilder private var pageButton: some View {
        if showsPageButton {
            VStack {
                Spacer()
                Button {
                    onPageButton()
                } label: {
                    Image(systemName: "dpad").font(.system(size: 22)).frame(width: 48, height: 48)
                }
                .buttonStyle(.press(.clear, pressed: .white.opacity(0.08), scale: 1, shape: Circle()))
                .accessibilityLabel("Switch to arrow pad")
            }
        }
    }
}

/// The scroll strip: drag the thumb; it springs back to the middle on release.
struct ScrollStrip: View {
    let onScroll: (CGFloat) -> Void
    @State private var offset: CGFloat = 0
    @State private var lastY: CGFloat?

    var body: some View {
        GeometryReader { proxy in
            let height = proxy.size.height
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color(hex: 0x7A7A7E))
                RoundedRectangle(cornerRadius: 9, style: .continuous)
                    .fill(Color(hex: 0x050505))
                    .overlay(Rectangle().fill(Color(hex: 0x6B6B6F)).frame(height: 1))
                    .frame(height: height * 0.4)
                    .padding(.horizontal, 3)
                    .offset(y: offset)
            }
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        if lastY == nil {
                            Haptics.grab()
                            lastY = value.location.y
                        }
                        let dy = value.location.y - (lastY ?? value.location.y)
                        lastY = value.location.y
                        let limit = height * 0.3
                        offset = min(limit, max(-limit, offset + dy))
                        onScroll(dy)
                    }
                    .onEnded { _ in
                        lastY = nil
                        withAnimation(.spring(response: 0.25, dampingFraction: 1)) { offset = 0 }
                    }
            )
        }
        .accessibilityElement()
        .accessibilityLabel("Scroll")
        .accessibilityAdjustableAction { direction in
            onScroll(direction == .increment ? -40 : 40)
        }
    }
}

/// UIKit multi-touch surface (SwiftUI gestures can't tell one finger from two reliably).
/// One finger moves the pointer, a tap clicks, two fingers scroll, a two-finger tap is Back
/// (port of `controls/touchpad.js`).
struct TouchSurface: UIViewRepresentable {
    let model: RemoteModel
    let settings: AppSettings
    var onFirstTouch: () -> Void

    func makeUIView(context: Context) -> TouchSurfaceView {
        let view = TouchSurfaceView()
        view.handler = context.coordinator
        return view
    }

    func updateUIView(_ view: TouchSurfaceView, context: Context) {
        context.coordinator.parent = self
    }

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    final class Coordinator: TouchSurfaceHandler {
        var parent: TouchSurface

        init(parent: TouchSurface) {
            self.parent = parent
        }

        func began() { parent.onFirstTouch() }

        func moved(dx: CGFloat, dy: CGFloat) {
            let accel = 1 + min(hypot(dx, dy) / 14, 2)  // quick flicks travel further
            let speed = parent.settings.pointerSpeed
            parent.model.addMove(dx: dx * speed * accel, dy: dy * speed * accel)
        }

        func scrolled(dx: CGFloat, dy: CGFloat) { parent.model.addScroll(dx: dx, dy: dy) }

        func tapped(fingers: Int) {
            if fingers >= 2 { parent.model.press(.back) } else { parent.model.touchpadTap() }
        }
    }
}

protocol TouchSurfaceHandler: AnyObject {
    func began()
    func moved(dx: CGFloat, dy: CGFloat)
    func scrolled(dx: CGFloat, dy: CGFloat)
    func tapped(fingers: Int)
}

final class TouchSurfaceView: UIView {
    weak var handler: TouchSurfaceHandler?
    private var points: [ObjectIdentifier: (location: CGPoint, dot: CALayer)] = [:]
    private var gesture: (start: CFTimeInterval, origin: CGPoint, moved: Bool, fingers: Int)?
    private static let tapMaxDuration: CFTimeInterval = 0.28
    private static let tapMaxMove: CGFloat = 8

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        backgroundColor = .clear
        isAccessibilityElement = true
        accessibilityLabel = "Touchpad surface"
        accessibilityHint = "Double-tap to click on the TV"
        accessibilityTraits = .allowsDirectInteraction
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        for touch in touches {
            let location = touch.location(in: self)
            let dot = CALayer()
            dot.bounds = CGRect(x: 0, y: 0, width: 46, height: 46)
            dot.cornerRadius = 23
            dot.backgroundColor = UIColor(red: 0x8B / 255, green: 0x97 / 255, blue: 1, alpha: 0.25).cgColor
            dot.position = location
            layer.addSublayer(dot)
            let appear = CABasicAnimation(keyPath: "transform.scale")
            appear.fromValue = 0.6
            appear.duration = 0.2
            dot.add(appear, forKey: "appear")
            points[ObjectIdentifier(touch)] = (location, dot)
        }
        handler?.began()
        if gesture == nil, let first = touches.first {
            gesture = (CACurrentMediaTime(), first.location(in: self), false, points.count)
        } else if let fingers = gesture?.fingers {
            gesture?.fingers = max(fingers, points.count)
        }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        var sum = CGPoint.zero
        for touch in touches {
            let key = ObjectIdentifier(touch)
            guard let point = points[key] else { continue }
            let location = touch.location(in: self)
            sum.x += location.x - point.location.x
            sum.y += location.y - point.location.y
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            point.dot.position = location
            CATransaction.commit()
            points[key] = (location, point.dot)
            if let g = gesture, !g.moved, hypot(location.x - g.origin.x, location.y - g.origin.y) > Self.tapMaxMove {
                gesture?.moved = true
            }
        }
        let fingers = points.count
        if fingers >= 2 {
            handler?.scrolled(dx: sum.x / CGFloat(fingers), dy: sum.y / CGFloat(fingers))
        } else {
            handler?.moved(dx: sum.x, dy: sum.y)
        }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) { end(touches, cancelled: false) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { end(touches, cancelled: true) }

    private func end(_ touches: Set<UITouch>, cancelled: Bool) {
        for touch in touches {
            guard let point = points.removeValue(forKey: ObjectIdentifier(touch)) else { continue }
            let dot = point.dot
            CATransaction.begin()
            CATransaction.setAnimationDuration(0.2)
            CATransaction.setCompletionBlock { dot.removeFromSuperlayer() }
            dot.opacity = 0
            dot.transform = CATransform3DMakeScale(1.25, 1.25, 1)
            CATransaction.commit()
        }
        guard points.isEmpty, let g = gesture else { return }
        gesture = nil
        if !cancelled, !g.moved, CACurrentMediaTime() - g.start < Self.tapMaxDuration {
            handler?.tapped(fingers: g.fingers)
        }
    }

    override func accessibilityActivate() -> Bool {
        handler?.tapped(fingers: 1)
        return true
    }
}
