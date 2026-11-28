import SwiftUI
import TVKit

/// ☰ Menu: every other feature is a row that opens its own page (web `#sheet-menu`), with search over
/// rows and the controls inside the pages.
struct MenuSheet: View {
    @Environment(RemoteModel.self) private var model
    @State private var query = ""

    struct Row: Identifiable {
        let title: String
        let subtitle: String
        let symbol: String
        let keywords: String
        let destination: MenuDestination?
        var id: String { title }
    }

    /// Controls inside the pages that search can jump to (the web's `data-search`).
    struct Control: Identifiable {
        let label: String
        let keywords: String
        let destination: MenuDestination
        var id: String { label + "\(destination)" }
    }

    static let controls: [Control] = [
        .init(label: "Voice search", keywords: "microphone speech dictation", destination: .keyboard),
        .init(label: "Rewind", keywords: "back seek", destination: .playback),
        .init(label: "Play", keywords: "resume", destination: .playback),
        .init(label: "Pause", keywords: "hold", destination: .playback),
        .init(label: "Fast forward", keywords: "seek skip", destination: .playback),
        .init(label: "Stop", keywords: "", destination: .playback),
        .init(label: "TV Settings", keywords: "picture sound tv menu", destination: .tvButtons),
        .init(label: "Info", keywords: "information details", destination: .tvButtons),
        .init(label: "Exit", keywords: "close quit", destination: .tvButtons),
        .init(label: "Guide", keywords: "epg programme schedule", destination: .tvButtons),
        .init(label: "Channel list", keywords: "channels", destination: .tvButtons),
        .init(label: "Reconnect to TV", keywords: "connection pair status", destination: .settings),
        .init(label: "TV address", keywords: "ip mac wake find discover network", destination: .settings),
        .init(label: "Pointer speed", keywords: "mouse cursor sensitivity touchpad", destination: .settings),
        .init(label: "Scroll speed", keywords: "scrolling touchpad", destination: .settings),
        .init(label: "Left-handed layout", keywords: "left hand lefty scroll bar side mirror", destination: .settings),
        .init(label: "Natural scrolling", keywords: "scroll direction reverse invert", destination: .settings),
        .init(label: "Haptics", keywords: "vibration buzz feedback", destination: .settings),
        .init(label: "TV pairing", keywords: "pair unpair pairing forget remove key allow reset disconnect new tv", destination: .settings),
        .init(label: "Local Network access", keywords: "permission privacy", destination: .settings),
        .init(label: "Run diagnosis", keywords: "diagnostics debug log report problem help support", destination: .settings),
    ]

    private var groups: [[Row]] {
        let screenOff = model.status.power == .screenOff
        return [
            [
                Row(title: "Type on TV", subtitle: "Live typing and voice search", symbol: "keyboard", keywords: "keyboard text search voice dictation speak", destination: .keyboard),
                Row(title: "Play a YouTube link", subtitle: "Paste a link, it plays on the TV", symbol: "play.rectangle", keywords: "video link url play cast share", destination: .youtube),
                Row(title: "Message on TV", subtitle: "Pop up a message on the screen", symbol: "text.bubble", keywords: "toast notification text popup alert", destination: .message),
                Row(title: "Playback", subtitle: "Play, pause, rewind, fast forward", symbol: "playpause", keywords: "play pause stop rewind fast forward media", destination: .playback),
            ],
            [
                Row(title: "Sleep timer", subtitle: sleepSubtitle, symbol: "moon", keywords: "timer auto off shutdown bedtime", destination: .sleep),
                Row(title: screenOff ? "Screen on" : "Screen off",
                    subtitle: screenOff ? "The screen is off · tap to turn it on" : "Picture off, sound keeps playing",
                    symbol: "tv.slash", keywords: "display picture blank audio music black", destination: nil),
                Row(title: "More TV buttons", subtitle: "TV settings, info, exit, guide", symbol: "appletvremote.gen4", keywords: "menu info exit guide channel list", destination: .tvButtons),
            ],
            [
                Row(title: "About TV", subtitle: "Model, firmware, network, inputs", symbol: "info.circle", keywords: "info information details model firmware software version serial number mac address ip network hardware specs brand", destination: .about),
                Row(title: "Settings", subtitle: "TV address, pairing, pointer, scrolling", symbol: "gearshape", keywords: "preferences connection reconnect pointer scroll vibration haptics ip", destination: .settings),
            ],
        ]
    }

    private var sleepSubtitle: String {
        guard let timer = model.sleepTimer else { return "Off" }
        return "Turns off in \(SleepTimer.format(seconds: timer.remaining()))"
    }

    private func normalize(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
    }

    private var words: [String] {
        normalize(query).split(whereSeparator: \.isWhitespace).map(String.init)
    }

    private func matches(_ text: String) -> Bool {
        let haystack = normalize(text)
        return words.allSatisfy { haystack.contains($0) }
    }

    var body: some View {
        @Bindable var model = model
        NavigationStack(path: $model.menuPath) {
            List {
                let hits = words.isEmpty ? [] : Self.controls.filter { matches("\($0.label) \($0.keywords)") }
                if !hits.isEmpty {
                    Section {
                        ForEach(hits) { hit in
                            NavigationLink(value: hit.destination) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(hit.label)
                                    Text("In \(title(of: hit.destination))").font(.footnote).foregroundStyle(Theme.muted)
                                }
                            }
                        }
                    }
                }
                ForEach(Array(groups.enumerated()), id: \.offset) { _, group in
                    let rows = group.filter { words.isEmpty || matches("\($0.title) \($0.subtitle) \($0.keywords)") }
                    if !rows.isEmpty {
                        Section {
                            ForEach(rows) { row in rowView(row) }
                        }
                    }
                }
                if !words.isEmpty, hits.isEmpty, groups.joined().allSatisfy({ !matches("\($0.title) \($0.subtitle) \($0.keywords)") }) {
                    Text("Nothing matches. Try another word.").foregroundStyle(Theme.muted).frame(maxWidth: .infinity)
                        .listRowBackground(Color.clear)
                }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(Theme.sheet)
            .navigationTitle("Menu")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search features and settings")
            .navigationDestination(for: MenuDestination.self) { destination in
                destinationView(destination)
                    .navigationTitle(title(of: destination))
                    .navigationBarTitleDisplayMode(.inline)
                    .background(Theme.sheet)
            }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { model.sheet = nil }
                }
            }
        }
        .presentationDetents([.large])
    }

    @ViewBuilder
    private func rowView(_ row: Row) -> some View {
        let label = HStack(spacing: 14) {
            MenuIcon(symbol: row.symbol)
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title).foregroundStyle(Theme.text)
                Text(row.subtitle).font(.footnote)
                    .foregroundStyle(row.destination == .sleep && model.sleepTimer != nil || row.destination == nil && model.status.power == .screenOff ? Theme.accent : Theme.muted)
            }
        }
        .padding(.vertical, 2)
        if let destination = row.destination {
            NavigationLink(value: destination) { label }
                .listRowBackground(Theme.card)
        } else {
            Button {
                model.setScreen(on: model.status.power == .screenOff)
                model.sheet = nil
            } label: { label }
                .listRowBackground(Theme.card)
        }
    }

    private func title(of destination: MenuDestination) -> String {
        switch destination {
        case .keyboard: "Type on TV"
        case .youtube: "Play a YouTube link"
        case .message: "Message on TV"
        case .playback: "Playback"
        case .sleep: "Sleep timer"
        case .tvButtons: "More TV buttons"
        case .about: "About TV"
        case .settings: "Settings"
        }
    }

    @ViewBuilder
    private func destinationView(_ destination: MenuDestination) -> some View {
        switch destination {
        case .keyboard: TypeOnTVView()
        case .youtube: YouTubeView()
        case .message: MessageView()
        case .playback: PlaybackView()
        case .sleep: SleepTimerView()
        case .tvButtons: TVButtonsView()
        case .about: AboutTVView()
        case .settings: SettingsView()
        }
    }
}

/// A sheet page with the standard padding and background.
struct SheetPage<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                content()
            }
            .padding(20)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Theme.sheet)
    }
}

struct Hint: View {
    let text: String
    var color: Color = Theme.muted

    init(_ text: String, color: Color = Theme.muted) {
        self.text = text
        self.color = color
    }

    var body: some View {
        Text(text).font(.footnote).foregroundStyle(color).fixedSize(horizontal: false, vertical: true)
    }
}

struct PlaybackView: View {
    var body: some View {
        SheetPage {
            MediaRow()
            Hint("Works with apps that support the remote's playback keys.")
        }
    }
}

struct TVButtonsView: View {
    @Environment(RemoteModel.self) private var model

    var body: some View {
        SheetPage {
            Grid(horizontalSpacing: 8, verticalSpacing: 8) {
                GridRow { key("TV Settings", .menu); key("Info", .info) }
                GridRow { key("Exit", .exit); key("Guide", .guide) }
                GridRow { key("Channel list", .list); Color.clear.gridCellUnsizedAxes([.horizontal, .vertical]) }
            }
        }
    }

    private func key(_ title: String, _ button: RemoteButton) -> some View {
        Button { model.press(button) } label: {
            Text(title).font(.subheadline.weight(.medium)).frame(maxWidth: .infinity, minHeight: 52)
        }
        .buttonStyle(.press(shape: RoundedRectangle(cornerRadius: 16, style: .continuous)))
    }
}
