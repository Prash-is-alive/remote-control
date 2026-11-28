import SwiftUI
import TVKit

/// Apps (bottom bar): installed apps with search; the app on screen is outlined.
struct AppsSheet: View {
    @Environment(RemoteModel.self) private var model
    @State private var apps: [TVApp] = []
    @State private var query = ""
    @State private var error: String?
    @State private var loading = true

    var body: some View {
        NavigationStack {
            ScrollView {
                let shown = apps.filter { query.isEmpty || $0.title.localizedCaseInsensitiveContains(query) }
                if loading && apps.isEmpty {
                    ProgressView("Loading apps…").padding(.top, 40).frame(maxWidth: .infinity)
                } else if let error, apps.isEmpty {
                    Text(error).foregroundStyle(Theme.muted).padding(.top, 40).frame(maxWidth: .infinity)
                } else if shown.isEmpty {
                    Text("No apps match.").foregroundStyle(Theme.muted).padding(.top, 40).frame(maxWidth: .infinity)
                } else {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 82, maximum: 110), spacing: 14)], spacing: 18) {
                        ForEach(shown) { app in
                            Button { model.launch(app) } label: { AppTile(app: app, running: app.id == model.status.appID) }
                                .buttonStyle(TileStyle())
                        }
                    }
                    .padding(16)
                }
            }
            .background(Theme.sheet)
            .navigationTitle("Apps")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search apps")
            .refreshable { await load() }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { Task { await load() } } label: { Image(systemName: "arrow.clockwise") }
                        .accessibilityLabel("Refresh apps")
                }
                ToolbarItem(placement: .topBarTrailing) { Button("Done") { model.sheet = nil } }
            }
        }
        .presentationDetents([.medium, .large])
        .task { await load() }
    }

    private func load() async {
        loading = true
        do {
            apps = try await model.controller.listApps()
            error = nil
        } catch {
            self.error = TVError(error).message
        }
        loading = false
    }
}

struct AppTile: View {
    let app: TVApp
    let running: Bool

    var body: some View {
        VStack(spacing: 8) {
            TVIcon(itemID: app.id, name: app.title, background: Color(css: app.backgroundColor))
                .frame(width: 64, height: 64)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .strokeBorder(running ? Theme.accent : .white.opacity(0.06), lineWidth: running ? 2.5 : 1)
                }
            Text(app.title).font(.caption).lineLimit(2).multilineTextAlignment(.center).foregroundStyle(Theme.text)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(app.title + (running ? ", on screen" : ""))
    }
}

struct TileStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.94 : 1)
            .opacity(configuration.isPressed ? 0.85 : 1)
            .animation(Theme.pressSpring, value: configuration.isPressed)
    }
}

/// An app or input icon from the TV, with the first letter of the name as a fallback.
struct TVIcon: View {
    let itemID: String
    let name: String
    var background: Color?
    @Environment(RemoteModel.self) private var model
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            (background ?? Theme.surface)
            if let image {
                Image(uiImage: image).resizable().scaledToFit()
            } else {
                Text(name.prefix(1).uppercased()).font(.title2.weight(.semibold)).foregroundStyle(Theme.text)
            }
        }
        .task(id: itemID) {
            if let cached = IconCache.shared[itemID] {
                image = cached
                return
            }
            guard let data = try? await model.controller.icon(for: itemID), let loaded = UIImage(data: data) else { return }
            IconCache.shared[itemID] = loaded
            image = loaded
        }
    }
}

final class IconCache {
    static let shared = IconCache()
    private var images: [String: UIImage] = [:]
    subscript(id: String) -> UIImage? {
        get { images[id] }
        set { images[id] = newValue }
    }
}

/// HDMI / AV sources, with the current one highlighted.
struct InputsSheet: View {
    @Environment(RemoteModel.self) private var model
    @State private var inputs: [TVInput] = []
    @State private var error: String?
    @State private var loading = true

    var body: some View {
        NavigationStack {
            List {
                if loading && inputs.isEmpty {
                    ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
                } else if let error, inputs.isEmpty {
                    Text(error).foregroundStyle(Theme.muted).listRowBackground(Color.clear)
                }
                ForEach(inputs) { input in
                    let current = input.appID != nil && input.appID == model.status.appID
                    Button { model.switchInput(input) } label: {
                        HStack(spacing: 14) {
                            TVIcon(itemID: input.id, name: input.label)
                                .frame(width: 36, height: 36)
                                .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                            Text(input.label).foregroundStyle(Theme.text)
                            Spacer()
                            if input.connected {
                                Text("Plugged in")
                                    .font(.caption.weight(.medium))
                                    .padding(.horizontal, 8).padding(.vertical, 3)
                                    .background(Theme.ok.opacity(0.18), in: Capsule())
                                    .foregroundStyle(Theme.ok)
                            }
                            if current { Image(systemName: "checkmark").foregroundStyle(Theme.accent) }
                        }
                    }
                    .listRowBackground(current ? Theme.cardPress : Theme.card)
                    .accessibilityAddTraits(current ? .isSelected : [])
                }
            }
            .scrollContentBackground(.hidden)
            .background(Theme.sheet)
            .navigationTitle("Inputs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { model.sheet = nil } } }
        }
        .presentationDetents([.medium, .large])
        .task {
            do {
                inputs = try await model.controller.listInputs()
                error = nil
            } catch {
                self.error = TVError(error).message
            }
            loading = false
        }
    }
}

/// 1–9, dash, 0, more keys; colour keys.
struct NumpadSheet: View {
    @Environment(RemoteModel.self) private var model
    @State private var extra = false

    var body: some View {
        VStack(spacing: 16) {
            Grid(horizontalSpacing: 10, verticalSpacing: 10) {
                ForEach(0..<3) { row in
                    GridRow {
                        ForEach(1...3, id: \.self) { col in
                            let n = row * 3 + col
                            digit("\(n)") { model.press(RemoteButton.digit(n)!) }
                        }
                    }
                }
                GridRow {
                    digit("-", label: "Dash") { model.press(.dash) }
                    digit("0") { model.press(.digit0) }
                    digit("•••", label: "More keys") {
                        Haptics.tap()
                        withAnimation(Theme.moveSpring) { extra.toggle() }
                    }
                }
            }
            if extra {
                HStack(spacing: 8) {
                    ForEach([("List", RemoteButton.list), ("Info", .info), ("CC", .cc), ("Exit", .exit)], id: \.0) { title, button in
                        Button { model.press(button) } label: {
                            Text(title).font(.subheadline.weight(.medium)).frame(maxWidth: .infinity, minHeight: 48)
                        }
                        .buttonStyle(.press(shape: RoundedRectangle(cornerRadius: 16, style: .continuous)))
                    }
                }
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
            HStack(spacing: 10) {
                colorKey(Theme.keyRed, "Red", .red, dots: 1)
                colorKey(Theme.keyGreen, "Green", .green, dots: 2)
                colorKey(Theme.keyYellow, "Yellow", .yellow, dots: 3)
                colorKey(Theme.keyBlue, "Blue", .blue, dots: 4)
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 28)
        .padding(.bottom, 12)
        .presentationDetents([.height(extra ? 520 : 460)])
        .animation(Theme.moveSpring, value: extra)
    }

    private func digit(_ text: String, label: String? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(text).font(.system(size: 28, weight: .regular)).frame(maxWidth: .infinity, minHeight: 62)
        }
        .buttonStyle(.press(.clear, pressed: .white.opacity(0.08), shape: RoundedRectangle(cornerRadius: 18, style: .continuous)))
        .accessibilityLabel(label ?? text)
    }

    private func colorKey(_ color: Color, _ name: String, _ button: RemoteButton, dots: Int) -> some View {
        Button { model.press(button) } label: {
            HStack(spacing: 4) {
                ForEach(0..<dots, id: \.self) { _ in Circle().fill(.black.opacity(0.55)).frame(width: 5, height: 5) }
            }
            .frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.press(color, pressed: color.opacity(0.8), shape: Capsule()))
        .accessibilityLabel(name)
    }
}
