import SwiftUI

/// The main remote, laid out like the web app's CSS grid for each kind of screen:
/// * phone portrait: one column, the two pads in a swipeable pager;
/// * phone landscape: controls in a column beside the pager;
/// * iPad portrait: controls and shortcuts side by side, then both pads;
/// * iPad landscape: touchpad, arrow pad and a control rail.
/// The left-handed setting (on by default) mirrors which side the pads sit on.
struct RemoteScreen: View {
    @Environment(AppSettings.self) private var settings

    enum Layout {
        case phonePortrait, phoneLandscape, widePortrait, wideLandscape
    }

    static func layout(for size: CGSize) -> Layout {
        let landscape = size.width > size.height
        if landscape, size.width >= 900, size.height >= 561 { return .wideLandscape }
        if !landscape, size.width >= 700, size.height >= 700 { return .widePortrait }
        return landscape ? .phoneLandscape : .phonePortrait
    }

    var body: some View {
        GeometryReader { proxy in
            let layout = Self.layout(for: proxy.size)
            Group {
                switch layout {
                case .phonePortrait: phonePortrait(proxy.size)
                case .phoneLandscape: phoneLandscape(proxy.size)
                case .widePortrait: widePortrait(proxy.size)
                case .wideLandscape: wideLandscape(proxy.size)
                }
            }
            .environment(\.compactControls, layout == .phoneLandscape)
            .frame(width: proxy.size.width, height: proxy.size.height)
        }
        .background(Theme.bg.ignoresSafeArea())
        .animation(Theme.moveSpring, value: settings.leftHanded)
    }

    private func phonePortrait(_ size: CGSize) -> some View {
        VStack(spacing: 12) {
            TopBar()
            StatusLine()
            ControlCluster()
                .frame(height: min(220, max(160, size.height * 0.25)))
            PadPager(navigation: .dotsAbove)
            BottomBar()
        }
        .padding(.horizontal, 16)
        .padding(.top, 12)
        .padding(.bottom, 4)
        .frame(maxWidth: 440)
        .frame(maxWidth: .infinity)
    }

    /// Phone landscape: the pad column is sized to its pad (about 1.2 × its height, so the arrow pad doesn't
    /// float in empty space) and the controls take the rest. Both columns share one grid: the same top edge,
    /// a flexible middle, and a 52 pt bottom row (page switch | Back · Apps · Home). The iPhone's own safe area
    /// is the only side margin.
    private func phoneLandscape(_ size: CGSize) -> some View {
        let spacing: CGFloat = 10
        let bottomRow: CGFloat = 52
        let vertical: CGFloat = 8
        let padHeight = size.height - 2 * vertical - bottomRow - spacing
        let padsWidth = min(max(padHeight * 1.2, 280), (size.width - 20) * 0.52)

        let controls = VStack(spacing: spacing) {
            TopBar()
            StatusLine()
            ControlCluster()
                .frame(maxHeight: .infinity)
            BottomBar()
                .frame(height: bottomRow)
        }
        .frame(maxWidth: .infinity)

        let pads = PadPager(navigation: .switcherBelow(rowHeight: bottomRow, spacing: spacing))
            .frame(width: padsWidth)

        return HStack(spacing: 20) {
            if settings.leftHanded {
                pads
                controls
            } else {
                controls
                pads
            }
        }
        .padding(.vertical, vertical)
        .padding(.horizontal, 4)
    }

    private func widePortrait(_ size: CGSize) -> some View {
        let controls = ControlCluster().frame(maxWidth: .infinity)
        let quick = QuickPanel().frame(maxWidth: .infinity)
        let touchpad = TouchpadCard(showsPageButton: false)
        let dpadColumn = VStack(spacing: 16) {
            DPadView(showsPageButton: false)
            BottomBar()
        }
        return VStack(spacing: 16) {
            TopBar()
            StatusLine()
            HStack(spacing: 20) {
                if settings.leftHanded { controls; quick } else { quick; controls }
            }
            .frame(height: min(300, max(220, size.height * 0.26)))
            HStack(spacing: 20) {
                if settings.leftHanded { touchpad; dpadColumn } else { dpadColumn; touchpad }
            }
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 20)
        .frame(maxWidth: 900)
        .frame(maxWidth: .infinity)
    }

    private func wideLandscape(_ size: CGSize) -> some View {
        let rail = VStack(spacing: 16) {
            TopBar()
            StatusLine()
            ControlCluster()
                .frame(height: min(320, max(200, size.height * 0.32)))
            QuickPanel()
            Spacer(minLength: 0)
        }
        .frame(width: 340)
        let touchpad = TouchpadCard(showsPageButton: false)
            .frame(maxWidth: .infinity)
        let dpadColumn = VStack(spacing: 16) {
            DPadView(showsPageButton: false)
            BottomBar()
        }
        .frame(width: min(420, size.width * 0.3))
        return HStack(spacing: 24) {
            if settings.leftHanded { touchpad; dpadColumn; rail } else { rail; dpadColumn; touchpad }
        }
        .padding(24)
        .frame(maxWidth: 1360)
        .frame(maxWidth: .infinity)
    }
}

private struct CompactControlsKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    /// Phone landscape: slightly smaller round buttons and bars, as the web app's landscape CSS.
    var compactControls: Bool {
        get { self[CompactControlsKey.self] }
        set { self[CompactControlsKey.self] = newValue }
    }
}

/// Media keys and the most used menu features, for screens with room to show them (web `.quick`).
struct QuickPanel: View {
    @Environment(RemoteModel.self) private var model

    var body: some View {
        VStack(spacing: 12) {
            MediaRow()
            Grid(horizontalSpacing: 10, verticalSpacing: 10) {
                GridRow {
                    tile("Type on TV", "keyboard", .keyboard)
                    tile("YouTube link", "play.rectangle", .youtube)
                }
                GridRow {
                    tile("Message", "text.bubble", .message)
                    tile("Sleep timer", "moon", .sleep)
                }
            }
        }
    }

    private func tile(_ title: String, _ symbol: String, _ destination: MenuDestination) -> some View {
        Button {
            Haptics.tap()
            model.openMenu(at: destination)
        } label: {
            HStack(spacing: 10) {
                MenuIcon(symbol: symbol)
                Text(title).font(.subheadline.weight(.medium))
                Spacer(minLength: 0)
            }
            .padding(10)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .buttonStyle(.press(Theme.card, pressed: Theme.cardPress, shape: RoundedRectangle(cornerRadius: 18, style: .continuous)))
    }
}
