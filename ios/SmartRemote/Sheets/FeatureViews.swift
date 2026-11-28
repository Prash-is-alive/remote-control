import SwiftUI
import TVKit

/// Live typing: edits in the phone's text field are mirrored into the TV's focused text field by diffing
/// against what the TV already has and sending only "delete N" and "insert text" (port of `keyboard.js`).
struct TypeOnTVView: View {
    @Environment(RemoteModel.self) private var model
    @State private var text = ""
    @State private var onTV = ""
    @State private var hint = "Open a search box on the TV first. Text appears there as you type."
    @FocusState private var focused: Bool

    var body: some View {
        SheetPage {
            HStack(spacing: 10) {
                TextField("Start typing…", text: $text)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .focused($focused)
                    .onSubmit(pressEnter)
                    .fieldStyle()
                Button(action: pressEnter) {
                    Image(systemName: "return").font(.system(size: 18, weight: .semibold)).frame(width: 46, height: 46)
                }
                .buttonStyle(.press(Theme.pill, pressed: Theme.pillPress, shape: Circle()))
                .accessibilityLabel("Press Enter on TV")
            }
            HStack(spacing: 10) {
                Button {
                    Haptics.tap()
                    model.voice.toggle { heard in
                        text = heard
                        sync()
                        pressEnter()
                    }
                } label: {
                    Label(model.voice.isListening ? "Listening…" : "Voice", systemImage: model.voice.isListening ? "waveform" : "mic")
                        .symbolEffect(.variableColor.iterative, isActive: model.voice.isListening)
                        .frame(maxWidth: .infinity, minHeight: 40)
                }
                .buttonStyle(.press(model.voice.isListening ? Theme.power : Theme.surface, pressed: Theme.surfacePress))
                Button(action: clear) {
                    Text("Clear").frame(maxWidth: .infinity, minHeight: 40)
                }
                .buttonStyle(.press())
            }
            .font(.subheadline)
            if model.voice.isListening, !model.voice.partial.isEmpty {
                Hint("“\(model.voice.partial)”", color: Theme.text)
            }
            Hint(model.voice.message ?? hint)
        }
        .onChange(of: text) { sync() }
        .onAppear { focused = true }
        .onDisappear { model.voice.stop() }
    }

    private func sync() {
        let edit = KeyboardEdit.between(onTV, text)
        onTV = text
        model.sendKeyboard(edit)
    }

    private func pressEnter() {
        Haptics.tap()
        model.sendKeyboard(KeyboardEdit(delete: 0, insert: ""), enter: true)
        text = ""
        onTV = ""
        focused = true  // keep the keyboard up
        hint = "Sent. Keep typing for a new search."
    }

    private func clear() {
        Haptics.tap()
        model.sendKeyboard(KeyboardEdit(delete: onTV.unicodeScalars.count, insert: ""))
        text = ""
        onTV = ""
        focused = true
    }
}

struct YouTubeView: View {
    @Environment(RemoteModel.self) private var model
    @State private var link = ""
    @State private var sending = false
    @FocusState private var focused: Bool

    var body: some View {
        SheetPage {
            HStack(spacing: 10) {
                TextField("Paste a youtube.com or youtu.be link", text: $link)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.go)
                    .focused($focused)
                    .onSubmit(play)
                    .fieldStyle()
                Button(action: play) {
                    Image(systemName: "play.fill").font(.system(size: 18)).frame(width: 46, height: 46)
                }
                .buttonStyle(.press(Theme.power, pressed: Theme.powerPress, foreground: .white, shape: Circle()))
                .disabled(sending)
                .accessibilityLabel("Play on TV")
            }
            if UIPasteboard.general.hasURLs || UIPasteboard.general.hasStrings {
                PasteButton(payloadType: String.self) { strings in
                    link = strings.first ?? ""
                    play()
                }
                .buttonBorderShape(.capsule)
                .tint(Theme.surface)
            }
            Hint("Works with youtube.com, youtu.be, Shorts and live links.")
        }
        .onAppear { focused = true }
    }

    private func play() {
        let text = link.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else {
            focused = true
            return
        }
        Haptics.tap()
        sending = true
        Task {
            if await model.playYouTube(text) {
                link = ""
                model.sheet = nil
            }
            sending = false
        }
    }
}

/// A short message in the corner of the TV screen. The field and keyboard stay up after sending, so several
/// messages can go out in a row.
struct MessageView: View {
    @Environment(RemoteModel.self) private var model
    @State private var message = ""
    @FocusState private var focused: Bool

    var body: some View {
        SheetPage {
            HStack(spacing: 10) {
                TextField("e.g. Dinner's ready!", text: $message)
                    .submitLabel(.send)
                    .focused($focused)
                    .onSubmit(send)
                    .onChange(of: message) { _, new in
                        if new.count > TVController.toastMaxCharacters { message = String(new.prefix(TVController.toastMaxCharacters)) }
                    }
                    .fieldStyle()
                Button(action: send) {
                    Image(systemName: "paperplane.fill").font(.system(size: 17)).frame(width: 46, height: 46)
                }
                .buttonStyle(.press(Theme.pill, pressed: Theme.pillPress, shape: Circle()))
                .accessibilityLabel("Show message on TV")
            }
            Hint("Shows for a few seconds in the corner of the TV screen.")
        }
        .onAppear { focused = true }
    }

    private func send() {
        let text = message.trimmingCharacters(in: .whitespacesAndNewlines)
        focused = true
        guard !text.isEmpty else { return }
        Haptics.tap()
        message = ""  // cleared now, restored if sending fails
        Task {
            if await !model.sendMessage(text) { message = text }
        }
    }
}

struct SleepTimerView: View {
    @Environment(RemoteModel.self) private var model
    @State private var busy = false

    var body: some View {
        SheetPage {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                Hint(statusText(at: context.date))
            }
            LazyVGrid(columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible(), spacing: 8)], spacing: 8) {
                ForEach(SleepTimer.choices, id: \.self) { minutes in
                    Button { set(minutes) } label: {
                        Text(label(minutes)).font(.subheadline.weight(.medium)).frame(maxWidth: .infinity, minHeight: 52)
                    }
                    .buttonStyle(.press(shape: RoundedRectangle(cornerRadius: 16, style: .continuous)))
                    .disabled(busy)
                }
            }
            if model.sleepTimer != nil {
                Button { set(nil) } label: {
                    Text("Turn off sleep timer").frame(maxWidth: .infinity, minHeight: 48)
                }
                .buttonStyle(.press(foreground: Theme.danger))
                .padding(.top, 4)
            }
            if model.sleepTimer?.mode != .onTV {
                Label {
                    Text("Keep Remote open: iOS pauses apps in the background, so the phone can't switch the TV off while Remote is closed. You'll get a notification when the time is up. Opening Remote within 10 minutes of it turns the TV off.")
                } icon: {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(Theme.keyYellow)
                }
                .font(.footnote)
                .foregroundStyle(Theme.muted)
                .padding(12)
                .background(Theme.card, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
    }

    private func statusText(at date: Date) -> String {
        guard let timer = model.sleepTimer else { return "The TV turns itself off when the timer ends." }
        let left = SleepTimer.format(seconds: timer.remaining(now: date))
        return timer.mode == .onTV
            ? "The TV turns off in \(left). The TV runs this timer itself."
            : "The TV turns off in \(left)."
    }

    private func label(_ minutes: Int) -> String {
        switch minutes {
        case 60: "1 hour"
        case 90: "1.5 hours"
        case 120: "2 hours"
        default: "\(minutes) min"
        }
    }

    private func set(_ minutes: Int?) {
        busy = true
        Task {
            await model.setSleepTimer(minutes: minutes)
            busy = false
            model.sheet = nil
        }
    }
}

/// About TV: renders whatever sections the TV reports.
struct AboutTVView: View {
    @Environment(RemoteModel.self) private var model
    @State private var info: TVInfo?
    @State private var error: String?

    var body: some View {
        List {
            if let info {
                ForEach(info.sections) { section in
                    Section(section.title) {
                        ForEach(section.items) { item in
                            LabeledContent(item.label) {
                                Text(item.value).textSelection(.enabled).multilineTextAlignment(.trailing)
                            }
                            .listRowBackground(Theme.card)
                        }
                    }
                }
                if !info.errors.isEmpty {
                    Section {
                        Hint("Some details couldn't be read: \(info.errors.joined(separator: "; "))")
                    }
                    .listRowBackground(Color.clear)
                }
            } else if let error {
                Text(error).foregroundStyle(Theme.muted).listRowBackground(Color.clear)
            } else {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Reading TV info…").foregroundStyle(Theme.muted)
                }
                .listRowBackground(Color.clear)
            }
        }
        .scrollContentBackground(.hidden)
        .refreshable { await load() }
        .task { await load() }
    }

    private func load() async {
        do {
            info = try await model.controller.info()
            error = nil
        } catch {
            self.error = TVError(error).message
        }
    }
}

extension View {
    /// The web app's `.field`: a dark pill text field.
    func fieldStyle() -> some View {
        padding(.horizontal, 16)
            .frame(height: 46)
            .background(Theme.pill, in: Capsule())
            .foregroundStyle(Theme.text)
    }
}
