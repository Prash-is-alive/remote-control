import SwiftUI

/// The two pads (touchpad, arrow pad) side by side, one visible at a time, with page dots.
///
/// The touchpad keeps every touch for itself (like the web's `touch-action: none`), so pages switch with the
/// corner button, the dots, or a horizontal swipe on the arrow pad. The swipe tracks the finger 1:1,
/// rubber-bands past the last page, and on release projects the flick's momentum to pick the page, then
/// hands its velocity to a critically damped spring.
struct PadPager: View {
    enum DotsPlacement {
        /// Above the pads (phone portrait).
        case top
        /// Below the pads in a row of this height, so they line up with the bottom bar beside them
        /// (phone landscape, like the web app's grid).
        case bottom(rowHeight: CGFloat)
    }

    var dotsPlacement: DotsPlacement = .top
    @Environment(AppSettings.self) private var settings
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var drag: CGFloat = 0
    private let gap: CGFloat = 16
    private let pageCount = 2

    var body: some View {
        VStack(spacing: rowSpacing) {
            if case .top = dotsPlacement { dots }
            pages
            if case .bottom(let height) = dotsPlacement {
                dots.frame(height: height)
            }
        }
    }

    /// Bottom placement uses the landscape column's spacing (10), so the pad's bottom edge lines up with the
    /// controls beside it.
    private var rowSpacing: CGFloat {
        if case .bottom = dotsPlacement { return 10 }
        return 6
    }

    private var pages: some View {
        GeometryReader { proxy in
                let width = proxy.size.width
                HStack(spacing: gap) {
                    TouchpadCard(showsPageButton: true) { go(to: 1) }
                        .frame(width: width)
                    DPadView(showsPageButton: true, onPageButton: { go(to: 0) }, onSwipe: { swipe($0, width: width) })
                        .frame(width: width)
                }
                .offset(x: -CGFloat(page) * (width + gap) + drag)
                .frame(width: width, alignment: .leading)
        }
        .clipped()
    }

    private var page: Int { min(max(settings.page, 0), pageCount - 1) }

    private var dots: some View {
        HStack(spacing: 0) {
            ForEach(0..<pageCount, id: \.self) { index in
                Button { go(to: index) } label: {
                    Circle()
                        .fill(index == page ? Color(hex: 0xB9B9BD) : Theme.faint)
                        .frame(width: 9, height: 9)
                        .scaleEffect(index == page ? 1.25 : 1)
                        .padding(.horizontal, 10)
                        .frame(height: 30)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(index == 0 ? "Touchpad" : "Arrow pad")
                .accessibilityAddTraits(index == page ? .isSelected : [])
            }
        }
        .animation(Theme.pressSpring, value: page)
    }

    private func go(to index: Int, velocity: CGFloat = 0, width: CGFloat = 1) {
        guard index != page || drag != 0 else { return }
        if index != page { Haptics.tick() }
        let distance = (CGFloat(page - index) * (width + gap)) - drag
        let relative = distance == 0 ? 0 : Double(velocity / distance)
        let animation: Animation = reduceMotion
            ? .easeOut(duration: 0.2)
            : .interpolatingSpring(Spring(response: 0.38, dampingRatio: 1), initialVelocity: relative)
        withAnimation(animation) {
            settings.page = index
            drag = 0
        }
    }

    enum Swipe {
        case changed(CGFloat)
        case ended(translation: CGFloat, velocity: CGFloat)
    }

    private func swipe(_ event: Swipe, width: CGFloat) {
        switch event {
        case .changed(let dx):
            // Past the first or last page: resist, the further the less it follows.
            let atStart = page == 0 && dx > 0
            let atEnd = page == pageCount - 1 && dx < 0
            drag = atStart || atEnd ? rubberband(dx, dimension: width) : dx
        case .ended(let dx, let velocity):
            let projected = dx + project(velocity)
            var target = page
            if projected < -width / 2 { target = min(page + 1, pageCount - 1) }
            if projected > width / 2 { target = max(page - 1, 0) }
            go(to: target, velocity: velocity, width: width)
        }
    }

    /// Where a flick would come to rest (Apple's projection, deceleration rate 0.998).
    private func project(_ velocity: CGFloat, rate: CGFloat = 0.998) -> CGFloat {
        (velocity / 1000) * rate / (1 - rate)
    }
}

/// Rubber-band resistance: the further past the boundary, the less the content follows.
func rubberband(_ overshoot: CGFloat, dimension: CGFloat, constant: CGFloat = 0.55) -> CGFloat {
    let sign: CGFloat = overshoot < 0 ? -1 : 1
    let distance = abs(overshoot)
    return sign * (distance * dimension * constant) / (dimension + constant * distance)
}
