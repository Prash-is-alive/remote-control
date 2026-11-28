import SwiftUI

@main
struct SmartRemoteApp: App {
    @State private var model = RemoteModel.shared
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(model.settings)
                .preferredColorScheme(.dark)
                .tint(Theme.accent)
                .onAppear { model.start() }
                .onOpenURL { url in
                    // The island's Apps button.
                    if url.scheme == IslandLink.scheme, url.host() == "apps", model.settings.isConfigured {
                        model.sheet = .apps
                    }
                }
                .onChange(of: scenePhase) { _, phase in
                    switch phase {
                    case .active: model.sceneBecameActive()
                    case .background: model.sceneEnteredBackground()
                    default: break
                    }
                }
        }
    }
}

struct RootView: View {
    @Environment(RemoteModel.self) private var model

    var body: some View {
        @Bindable var model = model
        RemoteScreen()  // shows toasts in its status line
            .sheet(item: $model.sheet) { route in
                Group {
                    switch route {
                    case .menu: MenuSheet()
                    case .apps: AppsSheet()
                    case .inputs: InputsSheet()
                    case .numpad: NumpadSheet()
                    }
                }
                .presentationBackground(Theme.sheet)
                .presentationCornerRadius(28)
                .presentationDragIndicator(.visible)
                .overlay(alignment: .top) { ToastView(toast: model.toast) }
            }
            .fullScreenCover(isPresented: $model.showSetup) {
                SetupView()
                    .overlay(alignment: .top) { ToastView(toast: model.toast) }
            }
    }
}

/// The small message pill for sheets and the setup screen (the web app's `#toast`), dropping in at their
/// top edge. On the remote itself, toasts show in the status line instead (`StatusLine`).
struct ToastView: View {
    let toast: ToastMessage?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack {
            if let toast {
                Text(toast.text)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(Theme.text)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 11)
                    .background(.ultraThinMaterial, in: Capsule())
                    .overlay(Capsule().strokeBorder(.white.opacity(0.08)))
                    .shadow(color: .black.opacity(0.35), radius: 16, y: 6)
                    .padding(.horizontal, 24)
                    .id(toast.id)
                    .transition(reduceMotion ? .opacity : .move(edge: .top).combined(with: .opacity))
                    .accessibilityAddTraits(.updatesFrequently)
            }
        }
        .padding(.top, 6)
        .animation(Theme.moveSpring, value: toast)
        .allowsHitTesting(false)
        .onChange(of: toast) { _, new in
            if let new { UIAccessibility.post(notification: .announcement, argument: new.text) }
        }
    }
}
