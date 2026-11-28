import SwiftUI

@main
struct SmartRemoteApp: App {
    @State private var model = RemoteModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(model.settings)
                .preferredColorScheme(.dark)
                .tint(Theme.accent)
                .onAppear { model.start() }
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
        RemoteScreen()
            .overlay(alignment: .bottom) { ToastView(toast: model.toast) }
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
                .overlay(alignment: .bottom) { ToastView(toast: model.toast) }
            }
            .fullScreenCover(isPresented: $model.showSetup) {
                SetupView()
                    .overlay(alignment: .bottom) { ToastView(toast: model.toast) }
            }
    }
}

/// The small message that pops up at the bottom (the web app's `#toast`).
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
                    .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
                    .accessibilityAddTraits(.updatesFrequently)
            }
        }
        .padding(.bottom, 96)
        .animation(Theme.moveSpring, value: toast)
        .allowsHitTesting(false)
        .onChange(of: toast) { _, new in
            if let new { UIAccessibility.post(notification: .announcement, argument: new.text) }
        }
    }
}
