import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

@main
struct RemoteWidgets: WidgetBundle {
    var body: some Widget {
        RemoteLiveActivity()
    }
}

/// iOS performs `IslandButtonIntent` in the app, never here; this only lets the shared file compile.
enum IslandActionHandler {
    static func perform(_ action: IslandAction) async {}
}

private enum Palette {
    static let accent = Color(red: 0x8B / 255, green: 0x97 / 255, blue: 1)
    static let power = Color(red: 0xE5 / 255, green: 0x48 / 255, blue: 0x3E / 255)
    static let control = Color.white.opacity(0.14)
    static let secondary = Color.white.opacity(0.6)
}

/// The remote in the Dynamic Island and on the Lock Screen.
///
/// * Compact: the TV glyph, and the volume (or "Off").
/// * Expanded (touch and hold the island): what's on the TV, the volume, and one of three button pages,
///   switched with the tile at the top left: playback, arrows, shortcuts. Tapping anywhere else opens the app.
struct RemoteLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RemoteActivityAttributes.self) { context in
            LockScreenView(state: context.state)
                .activityBackgroundTint(Color.black.opacity(0.8))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            let state = context.state
            return DynamicIsland {
                // The expanded island is at most 160 pt tall, system margins included: the top row is 36 pt,
                // the controls 44 pt, and text sizes are capped so a larger Text Size can't push the controls out.
                DynamicIslandExpandedRegion(.leading) {
                    PageTile(state: state, side: 36)
                        .padding(.leading, 6)
                        .dynamicTypeSize(...DynamicTypeSize.large)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    VolumeReadout(state: state, size: 20)
                        .frame(height: 36)
                        .padding(.trailing, 8)
                        .dynamicTypeSize(...DynamicTypeSize.large)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(spacing: 0) {
                        Text(state.title)
                            .font(.system(size: 15, weight: .semibold, design: .rounded))
                            .lineLimit(1)
                            .contentTransition(.opacity)
                        Text(subtitle(state))
                            .font(.system(size: 12))
                            .foregroundStyle(Palette.secondary)
                            .lineLimit(1)
                    }
                    .frame(height: 36)
                    .dynamicTypeSize(...DynamicTypeSize.large)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    ControlRow(state: state, side: 44)
                        .padding(.top, 6)
                        .padding(.horizontal, 6)
                        .dynamicTypeSize(...DynamicTypeSize.large)
                }
            } compactLeading: {
                Image(systemName: "tv.fill")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(state.isOn ? Palette.accent : Palette.secondary)
                    .padding(.leading, 2)
            } compactTrailing: {
                VolumeReadout(state: state, size: 13)
                    .padding(.trailing, 2)
            } minimal: {
                Image(systemName: state.muted && state.isOn ? "speaker.slash.fill" : "tv.fill")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(state.isOn ? Palette.accent : Palette.secondary)
            }
            .keylineTint(Palette.accent)
        }
    }
}

private func subtitle(_ state: RemoteActivityAttributes.ContentState) -> String {
    state.busy ? "Sending…" : state.detail
}

/// Lock Screen and notification banner.
private struct LockScreenView: View {
    let state: RemoteActivityAttributes.ContentState

    var body: some View {
        VStack(spacing: 14) {
            HStack(spacing: 12) {
                PageTile(state: state, side: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text(state.title)
                        .font(.system(.headline, design: .rounded))
                        .lineLimit(1)
                    Text(subtitle(state))
                        .font(.caption)
                        .foregroundStyle(Palette.secondary)
                }
                Spacer(minLength: 8)
                VolumeReadout(state: state, size: 22)
            }
            ControlRow(state: state, side: 48)
        }
        .padding(16)
        .foregroundStyle(.white)
    }
}

/// The page switch: the current page's glyph over three dots. Tapping shows the next page.
private struct PageTile: View {
    let state: RemoteActivityAttributes.ContentState
    let side: CGFloat

    var body: some View {
        Button(intent: IslandButtonIntent(.nextPage)) {
            VStack(spacing: side * 0.1) {
                Image(systemName: state.page.symbol)
                    .font(.system(size: side * 0.36, weight: .semibold))
                    .foregroundStyle(state.isOn ? Palette.accent : Palette.secondary)
                    .contentTransition(.symbolEffect(.replace))
                HStack(spacing: 3) {
                    ForEach(IslandPage.allCases, id: \.self) { page in
                        Circle()
                            .fill(page == state.page ? Color.white : Color.white.opacity(0.3))
                            .frame(width: 4, height: 4)
                    }
                }
            }
            .frame(width: side, height: side)
            .background(
                state.isOn ? Palette.accent.opacity(0.2) : Palette.control,
                in: RoundedRectangle(cornerRadius: side * 0.3, style: .continuous)
            )
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(state.page.name) buttons")
        .accessibilityHint("Shows the \(state.page.next.name.lowercased()) buttons")
    }
}

/// Speaker glyph and level; "Off" when the TV is off.
private struct VolumeReadout: View {
    let state: RemoteActivityAttributes.ContentState
    let size: CGFloat

    var body: some View {
        HStack(spacing: size * 0.25) {
            if state.isOn {
                Image(systemName: state.muted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                    .font(.system(size: size * 0.62, weight: .semibold))
                    .foregroundStyle(state.muted ? Palette.power : Palette.secondary)
                if let volume = state.volume, !state.muted {
                    Text("\(volume)")
                        .font(.system(size: size, weight: .semibold, design: .rounded))
                        .monospacedDigit()
                        .contentTransition(.numericText(value: Double(volume)))
                }
            } else {
                Text("Off")
                    .font(.system(size: size * 0.8, weight: .semibold, design: .rounded))
                    .foregroundStyle(Palette.secondary)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(state.isOn ? (state.muted ? "Muted" : "Volume \(state.volume ?? 0)") : "TV off")
    }
}

/// One page of buttons, always in the same rhythm: a round key, a capsule of three keys, a round key.
///
/// * Playback: power · [ − | mute | + ] · play/pause
/// * Arrows: ◀ · [ ▲ | OK | ▼ ] · ▶
/// * Shortcuts: back · [ CH − | home | CH + ] · apps (opens the app's Apps sheet)
private struct ControlRow: View {
    let state: RemoteActivityAttributes.ContentState
    /// Height of every control (the round keys are this wide too).
    let side: CGFloat

    var body: some View {
        HStack(spacing: 10) {
            switch state.page {
            case .playback:
                Button(intent: IslandButtonIntent(.power)) {
                    glyph("power", weight: .bold)
                        .frame(width: side, height: side)
                        .background(state.isOn ? Palette.power : Palette.accent, in: Circle())
                        .opacity(state.busy ? 0.5 : 1)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(state.isOn ? "Turn the TV off" : "Turn the TV on")
                group {
                    key(.volumeDown) { glyph("minus") }
                    divider
                    key(.mute) {
                        glyph(state.muted ? "speaker.slash.fill" : "speaker.fill", tint: state.muted ? Palette.power : .white)
                    }
                    divider
                    key(.volumeUp) { glyph("plus") }
                }
                round(.playPause, label: state.paused ? "Play" : "Pause") { glyph(state.paused ? "play.fill" : "pause.fill") }
            case .arrows:
                round(.left) { glyph("chevron.left") }
                group {
                    key(.up) { glyph("chevron.up") }
                    divider
                    key(.ok) {
                        Text("OK").font(.system(size: side * 0.34, weight: .bold, design: .rounded))
                    }
                    divider
                    key(.down) { glyph("chevron.down") }
                }
                round(.right) { glyph("chevron.right") }
            case .shortcuts:
                round(.back) { glyph("arrow.uturn.backward") }
                group {
                    key(.channelDown) { channel("chevron.down") }
                    divider
                    key(.home) { glyph("house.fill") }
                    divider
                    key(.channelUp) { channel("chevron.up") }
                }
                Link(destination: IslandLink.apps) {
                    glyph("square.grid.2x2.fill")
                        .frame(width: side, height: side)
                        .background(Palette.control, in: Circle())
                }
                .accessibilityLabel("Apps")
            }
        }
        .foregroundStyle(.white)
    }

    private func glyph(_ symbol: String, weight: Font.Weight = .bold, tint: Color = .white) -> some View {
        Image(systemName: symbol)
            .font(.system(size: side * 0.36, weight: weight))
            .foregroundStyle(tint)
            .contentTransition(.symbolEffect(.replace))
    }

    /// A channel key: the arrow with a small "CH" under it.
    private func channel(_ symbol: String) -> some View {
        VStack(spacing: 0) {
            Image(systemName: symbol).font(.system(size: side * 0.3, weight: .bold))
            Text("CH").font(.system(size: side * 0.2, weight: .semibold, design: .rounded))
                .foregroundStyle(Palette.secondary)
        }
    }

    private var divider: some View {
        Rectangle().fill(.white.opacity(0.12)).frame(width: 1, height: side * 0.45)
    }

    /// Dimmed while the TV is off (power is the key that matters then).
    private func group(@ViewBuilder _ keys: () -> some View) -> some View {
        HStack(spacing: 0) { keys() }
            .frame(height: side)
            .background(Palette.control, in: Capsule())
            .opacity(state.isOn ? 1 : 0.4)
    }

    private func round(_ action: IslandAction, label: String? = nil, @ViewBuilder _ content: () -> some View) -> some View {
        Button(intent: IslandButtonIntent(action)) {
            content()
                .frame(width: side, height: side)
                .background(Palette.control, in: Circle())
        }
        .buttonStyle(.plain)
        .opacity(state.isOn ? 1 : 0.4)
        .accessibilityLabel(label ?? action.label)
    }

    private func key(_ action: IslandAction, @ViewBuilder _ content: () -> some View) -> some View {
        Button(intent: IslandButtonIntent(action)) {
            content()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(action.label)
    }
}
