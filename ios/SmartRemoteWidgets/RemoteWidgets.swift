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
/// * Expanded (touch and hold the island): what's on the TV, the volume, and power, volume −, mute,
///   volume +, play/pause. Tapping anywhere else opens the app.
struct RemoteLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RemoteActivityAttributes.self) { context in
            LockScreenView(state: context.state)
                .activityBackgroundTint(Color.black.opacity(0.8))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            let state = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    TVBadge(isOn: state.isOn)
                        .padding(.leading, 6)
                        .padding(.top, 2)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    VolumeReadout(state: state, size: 22)
                        .padding(.trailing, 8)
                        .padding(.top, 8)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(spacing: 1) {
                        Text(state.title)
                            .font(.system(.headline, design: .rounded))
                            .lineLimit(1)
                            .contentTransition(.opacity)
                        Text(subtitle(state))
                            .font(.caption)
                            .foregroundStyle(Palette.secondary)
                            .lineLimit(1)
                    }
                    .padding(.top, 2)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    ControlRow(state: state)
                        .padding(.top, 10)
                        .padding(.horizontal, 4)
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
                TVBadge(isOn: state.isOn)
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
            ControlRow(state: state)
        }
        .padding(16)
        .foregroundStyle(.white)
    }
}

/// A rounded tile with the TV glyph, tinted when the TV is on.
private struct TVBadge: View {
    let isOn: Bool

    var body: some View {
        Image(systemName: "tv.fill")
            .font(.system(size: 17, weight: .semibold))
            .foregroundStyle(isOn ? Palette.accent : Palette.secondary)
            .frame(width: 40, height: 40)
            .background(
                (isOn ? Palette.accent.opacity(0.2) : Palette.control),
                in: RoundedRectangle(cornerRadius: 12, style: .continuous)
            )
            .accessibilityLabel(isOn ? "TV on" : "TV off")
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

/// Power · [ − | mute | + ] · play/pause. The volume keys share one capsule, like the app's rocker.
private struct ControlRow: View {
    let state: RemoteActivityAttributes.ContentState

    var body: some View {
        HStack(spacing: 10) {
            Button(intent: IslandButtonIntent(.power)) {
                Image(systemName: "power")
                    .font(.system(size: 18, weight: .bold))
                    .foregroundStyle(.white)
                    .frame(width: 50, height: 50)
                    .background(state.isOn ? Palette.power : Palette.accent, in: Circle())
                    .opacity(state.busy ? 0.5 : 1)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(state.isOn ? "Turn the TV off" : "Turn the TV on")

            HStack(spacing: 0) {
                key(.volumeDown, symbol: "minus")
                divider
                key(.mute, symbol: state.muted ? "speaker.slash.fill" : "speaker.fill", tint: state.muted ? Palette.power : .white)
                divider
                key(.volumeUp, symbol: "plus")
            }
            .frame(height: 50)
            .background(Palette.control, in: Capsule())
            .opacity(state.isOn ? 1 : 0.4)

            Button(intent: IslandButtonIntent(.playPause)) {
                Image(systemName: state.paused ? "play.fill" : "pause.fill")
                    .font(.system(size: 18, weight: .bold))
                    .foregroundStyle(.white)
                    .contentTransition(.symbolEffect(.replace))
                    .frame(width: 50, height: 50)
                    .background(Palette.control, in: Circle())
            }
            .buttonStyle(.plain)
            .opacity(state.isOn ? 1 : 0.4)
            .accessibilityLabel(state.paused ? "Play" : "Pause")
        }
    }

    private var divider: some View {
        Rectangle().fill(.white.opacity(0.12)).frame(width: 1, height: 22)
    }

    private func key(_ action: IslandAction, symbol: String, tint: Color = .white) -> some View {
        Button(intent: IslandButtonIntent(action)) {
            Image(systemName: symbol)
                .font(.system(size: 17, weight: .bold))
                .foregroundStyle(tint)
                .contentTransition(.symbolEffect(.replace))
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(action.label)
    }
}
