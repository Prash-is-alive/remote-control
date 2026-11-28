import SwiftUI
import TVKit

/// Power · Inputs · ☰
struct TopBar: View {
    @Environment(RemoteModel.self) private var model
    @Environment(\.compactControls) private var compact

    var body: some View {
        let size: CGFloat = compact ? 46 : 52
        HStack(spacing: 12) {
            Button(action: model.togglePower) {
                Image(systemName: "power")
                    .font(.system(size: 22, weight: .semibold))
                    .frame(width: size, height: size)
            }
            .buttonStyle(.press(Theme.power, pressed: Theme.powerPress, foreground: .white, scale: 0.94, shape: Circle()))
            .accessibilityLabel("Power")

            Spacer(minLength: 0)

            Button {
                Haptics.tap()
                model.sheet = .inputs
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: "cable.connector.horizontal")
                    Text("Inputs").font(.system(size: compact ? 17 : 19, weight: .medium))
                    Image(systemName: "chevron.down").font(.system(size: 14, weight: .semibold))
                }
                .padding(.horizontal, 22)
                .frame(height: size)
            }
            .buttonStyle(.press(Theme.pill, pressed: Theme.pillPress))
            .accessibilityLabel("Choose input")

            Spacer(minLength: 0)

            Button {
                Haptics.tap()
                model.openMenu()
            } label: {
                Image(systemName: "line.3.horizontal")
                    .font(.system(size: 20, weight: .medium))
                    .frame(width: size, height: size)
            }
            .buttonStyle(.press(Theme.pill, pressed: Theme.pillPress, scale: 0.94, shape: Circle()))
            .accessibilityLabel("Menu")
        }
    }
}

/// What's on screen, or the connection banner when something is wrong (never both).
struct StatusLine: View {
    @Environment(RemoteModel.self) private var model

    /// One line replaces another without the two ever overlapping: the old one fades out quickly, the new one
    /// fades in just after.
    static let swap = AnyTransition.asymmetric(
        insertion: .opacity.animation(.easeOut(duration: 0.18).delay(0.1)),
        removal: .opacity.animation(.easeIn(duration: 0.1)))

    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.25)) { context in
            Group {
                if let toast = model.toast {
                    // Messages take the status line for a moment: they never cover a control.
                    Text(toast.text)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(Theme.text)
                        .lineLimit(2)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 6)
                        .frame(maxWidth: .infinity, minHeight: 30)
                        .background(Theme.cardPress, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .id(toast.id)
                        .transition(Self.swap)
                        .accessibilityAddTraits(.updatesFrequently)
                } else if let banner = model.banner(at: context.date) {
                    BannerView(banner: banner, action: model.retry)
                        .transition(Self.swap)
                } else {
                    NowBar()
                        .transition(Self.swap)
                }
            }
            .animation(Theme.moveSpring, value: model.banner(at: context.date))
            .animation(Theme.moveSpring, value: model.toast)
        }
        .frame(minHeight: 30)
        .onChange(of: model.toast) { _, new in
            if let new, model.sheet == nil { UIAccessibility.post(notification: .announcement, argument: new.text) }
        }
    }
}

struct BannerView: View {
    let banner: Banner
    let action: () -> Void

    var body: some View {
        Button {
            Haptics.tap()
            action()
        } label: {
            HStack(spacing: 10) {
                if banner == .connecting { ProgressView().controlSize(.small).tint(Theme.text) }
                Text(text)
                    .font(.footnote)
                    .multilineTextAlignment(.center)
            }
            .foregroundStyle(color)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity, minHeight: 30)
        }
        .buttonStyle(.press(Theme.card, pressed: Theme.cardPress, scale: 1, shape: RoundedRectangle(cornerRadius: 12, style: .continuous)))
        .disabled(banner == .connecting)
    }

    private var text: String {
        switch banner {
        case .connecting: "Connecting…"
        case .failed(let t), .action(let t), .problem(let t): t
        }
    }

    private var color: Color {
        switch banner {
        case .connecting: Theme.muted
        case .failed, .problem: Theme.danger
        case .action: Theme.accent
        }
    }
}

/// Green dot + app on screen, and the screen-off / sleep-timer chips.
struct NowBar: View {
    @Environment(RemoteModel.self) private var model

    var body: some View {
        HStack(spacing: 10) {
            HStack(spacing: 8) {
                Circle()
                    .fill(model.isLive ? Theme.ok : Theme.faint)
                    .frame(width: 8, height: 8)
                Text(model.nowPlaying)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .foregroundStyle(model.isLive ? Theme.text : Theme.muted)
                    .contentTransition(.opacity)
            }
            .font(.subheadline)
            .accessibilityElement(children: .combine)
            .accessibilityLabel("On screen: \(model.nowPlaying)")
            Spacer(minLength: 0)
            if model.status.power == .screenOff {
                chip("Screen off · tap to wake", symbol: "tv.slash") { model.setScreen(on: true) }
            }
            if let timer = model.sleepTimer {
                TimelineView(.periodic(from: .now, by: 15)) { context in
                    chip(SleepTimer.format(seconds: timer.remaining(now: context.date)), symbol: "moon") {
                        model.openMenu(at: .sleep)
                    }
                }
            }
        }
        .padding(.horizontal, 2)
        .animation(Theme.moveSpring, value: model.status.power)
    }

    private func chip(_ text: String, symbol: String, action: @escaping () -> Void) -> some View {
        Button {
            Haptics.tap()
            action()
        } label: {
            Label(text, systemImage: symbol)
                .font(.footnote)
                .labelStyle(.titleAndIcon)
                .padding(.horizontal, 12)
                .frame(height: 30)
                .contentShape(Rectangle().inset(by: -7))  // 44 pt tall tap target
        }
        .buttonStyle(.press(Theme.card, pressed: Theme.cardPress))
    }
}

/// VOL rocker/slider · 123 and MUTE · CH rocker.
struct ControlCluster: View {
    @Environment(RemoteModel.self) private var model
    @Environment(\.compactControls) private var compact

    var body: some View {
        HStack(spacing: compact ? 10 : 12) {
            VolumeRocker()
            VStack(spacing: compact ? 10 : 12) {
                Button {
                    Haptics.tap()
                    model.sheet = .numpad
                } label: {
                    VStack(spacing: 6) {
                        Text("123").font(.system(size: 22, weight: .bold)).tracking(1)
                        HStack(spacing: 4) {
                            ForEach([Theme.keyRed, Theme.keyGreen, Theme.keyYellow, Theme.keyBlue], id: \.self) {
                                Circle().fill($0).frame(width: 6, height: 6)
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
                .buttonStyle(.press(shape: RoundedRectangle(cornerRadius: 30, style: .continuous)))
                .accessibilityLabel("Number pad and colour keys")

                MuteButton()
            }
            Rocker(label: "CH") {
                HoldButton(action: { model.press(.channelUp) }) {
                    Image(systemName: "chevron.up").font(.system(size: 26, weight: .regular))
                }
                .accessibilityLabel("Channel up")
            } bottom: {
                HoldButton(action: { model.press(.channelDown) }) {
                    Image(systemName: "chevron.down").font(.system(size: 26, weight: .regular))
                }
                .accessibilityLabel("Channel down")
            }
        }
    }
}

struct MuteButton: View {
    @Environment(RemoteModel.self) private var model

    var body: some View {
        let muted = model.status.muted == true && model.isLive
        Button { model.press(.mute) } label: {
            VStack(spacing: 5) {
                Image(systemName: muted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                    .font(.system(size: 22))
                    .contentTransition(.symbolEffect(.replace))
                Text(muted ? "MUTED" : "MUTE").font(.system(size: 11, weight: .heavy)).tracking(0.3)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .buttonStyle(.press(
            muted ? Theme.mutedBackground : Theme.surface, pressed: muted ? Color(hex: 0x6B3232) : Theme.surfacePress,
            foreground: muted ? Theme.mutedForeground : Theme.text, scale: 0.97,
            shape: RoundedRectangle(cornerRadius: 30, style: .continuous)))
        .animation(.easeOut(duration: 0.2), value: muted)
        .accessibilityLabel(muted ? "Unmute" : "Mute")
    }
}

/// A tall pill with a button at each end and a label in the middle.
struct Rocker<Top: View, Bottom: View>: View {
    let label: String
    @ViewBuilder let top: () -> Top
    @ViewBuilder let bottom: () -> Bottom

    var body: some View {
        VStack(spacing: 0) {
            top()
            Text(label).font(.system(size: 17)).tracking(0.5).padding(.vertical, 4).allowsHitTesting(false)
            bottom()
        }
        .background(Theme.surface)
        .clipShape(RoundedRectangle(cornerRadius: 30, style: .continuous))
    }
}

/// Back · Apps · Home
struct BottomBar: View {
    @Environment(RemoteModel.self) private var model
    @Environment(\.compactControls) private var compact

    var body: some View {
        HStack(spacing: 12) {
            bar("arrow.uturn.backward", "Back") { model.press(.back) }
            bar("square.grid.2x2", "Apps") {
                Haptics.tap()
                model.sheet = .apps
            }
            bar("house", "Home") { model.press(.home) }
        }
    }

    private func bar(_ symbol: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 24, weight: .medium))
                .frame(maxWidth: .infinity)
                .frame(height: compact ? 52 : 64)
        }
        .buttonStyle(.press(Theme.pill, pressed: Theme.pillPress, scale: 0.97))
        .accessibilityLabel(label)
    }
}

/// ⏪ ▶ ⏸ ⏩ ⏹
struct MediaRow: View {
    @Environment(RemoteModel.self) private var model

    var body: some View {
        HStack(spacing: 8) {
            key("backward.fill", "Rewind", .rewind)
            key("play.fill", "Play", .play)
            key("pause.fill", "Pause", .pause)
            key("forward.fill", "Fast forward", .fastForward)
            key("stop.fill", "Stop", .stop)
        }
    }

    private func key(_ symbol: String, _ label: String, _ button: RemoteButton) -> some View {
        Button { model.press(button) } label: {
            Image(systemName: symbol)
                .font(.system(size: 20))
                .frame(maxWidth: .infinity, minHeight: 52)
        }
        .buttonStyle(.press(shape: RoundedRectangle(cornerRadius: 16, style: .continuous)))
        .accessibilityLabel(label)
    }
}

/// The rounded-square icon used in menu rows and tiles.
struct MenuIcon: View {
    let symbol: String
    var tint: Color = Theme.text

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: 17, weight: .medium))
            .foregroundStyle(tint)
            .frame(width: 34, height: 34)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }
}
