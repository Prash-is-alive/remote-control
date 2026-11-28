import SwiftUI
import TVKit

struct SettingsView: View {
    @Environment(RemoteModel.self) private var model
    @Environment(AppSettings.self) private var settings
    @State private var host = ""
    @State private var mac = ""
    @State private var confirmUnpair = false
    @State private var showDiscovery = false
    @State private var probe: TVDiscovery.Reachability?
    @State private var pointerEvents: [String] = []

    var body: some View {
        @Bindable var settings = settings
        Form {
            connectionSection
            tvSection
            Section("Remote") {
                VStack(alignment: .leading) {
                    Text("Pointer speed")
                    Slider(value: $settings.pointerSpeed, in: 0.5...4, step: 0.25)
                }
                VStack(alignment: .leading) {
                    Text("Scroll speed")
                    Slider(value: $settings.scrollSpeed, in: 0.25...3, step: 0.25)
                }
                Toggle(isOn: $settings.leftHanded) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Left-handed layout")
                        Text("Scroll bar and ◀ ▶ on the left of the touchpad").font(.footnote).foregroundStyle(Theme.muted)
                    }
                }
                Toggle(isOn: $settings.naturalScrolling) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Natural scrolling")
                        Text("Content follows your finger").font(.footnote).foregroundStyle(Theme.muted)
                    }
                }
                Toggle("Haptics", isOn: $settings.haptics)
                if settings.haptics {
                    Button("Test haptics") {
                        Haptics.tap()
                        Task {
                            try? await Task.sleep(for: .milliseconds(350))
                            Haptics.heavy()
                            try? await Task.sleep(for: .milliseconds(350))
                            Haptics.success()
                        }
                    }
                    Text("Feel nothing? Turn on System Haptics in the iPhone's Settings → Sounds & Haptics. iOS mutes app haptics when it's off.")
                        .font(.footnote).foregroundStyle(Theme.muted)
                }
            }
            .listRowBackground(Theme.card)
            pairingSection
            Section("Wake-on-LAN") {
                Hint(
                    "Power on needs \"Turn on via Wi-Fi\" (or \"Mobile TV On\") enabled on the TV. "
                        + "iOS only allows the usual broadcast wake packet with Apple's multicast entitlement, so Remote also "
                        + "sends it straight to the TV's address. That works when the TV still answers on the network in "
                        + "standby (Quick Start+ helps).")
                if let wake = model.lastWake {
                    Hint(wake.broadcastBlocked ? "Last wake: sent directly; broadcast was blocked by iOS." : "Last wake: sent (broadcast and direct).")
                }
            }
            .listRowBackground(Theme.card)
            Section {
                Toggle(isOn: Binding(get: { settings.demoMode }, set: { on in
                    settings.demoMode = on
                    Task { await model.applyConfiguration() }
                })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Demo TV")
                        Text("A pretend TV inside the app, to try Remote without one").font(.footnote).foregroundStyle(Theme.muted)
                    }
                }
            }
            .listRowBackground(Theme.card)
            Section {
                if let error = model.pointerError {
                    Text(error).font(.footnote).foregroundStyle(Theme.danger).textSelection(.enabled)
                }
                if pointerEvents.isEmpty {
                    Text("No remote-button activity yet. Press a button, then refresh.").font(.footnote).foregroundStyle(Theme.muted)
                } else {
                    ForEach(Array(pointerEvents.enumerated()), id: \.offset) { _, line in
                        Text(line).font(.caption.monospaced()).foregroundStyle(Theme.muted).textSelection(.enabled)
                    }
                }
                Button("Refresh") { Task { pointerEvents = await model.controller.pointerEvents() } }
                Button {
                    model.runDiagnosis()
                } label: {
                    HStack {
                        Text(model.diagnosing ? "Running diagnosis…" : "Run diagnosis")
                        if model.diagnosing { Spacer(); ProgressView() }
                    }
                }
                .disabled(model.diagnosing)
                if !model.diagnosis.isEmpty {
                    Text(model.diagnosis.joined(separator: "\n"))
                        .font(.caption2.monospaced())
                        .foregroundStyle(Theme.muted)
                        .textSelection(.enabled)
                }
            } header: {
                Text("Diagnostics: remote buttons")
            } footer: {
                Text("Buttons, the touchpad and the arrow keys use a second connection to the TV. Run diagnosis checks it step by step and saves the result in the app (diagnostics.txt).")
            }
            .listRowBackground(Theme.card)
            Section {
                LabeledContent("Version", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0")
            }
            .listRowBackground(Theme.card)
        }
        .scrollContentBackground(.hidden)
        .onAppear {
            host = settings.tvHost
            mac = settings.tvMAC
        }
        .task { pointerEvents = await model.controller.pointerEvents() }
        .sheet(isPresented: $showDiscovery) {
            DiscoverySheet { tv in
                host = tv.host
                saveAddress()
            }
            .presentationBackground(Theme.sheet)
        }
        .confirmationDialog("Unpair from this TV?", isPresented: $confirmUnpair, titleVisibility: .visible) {
            Button("Unpair", role: .destructive) { model.unpair() }
        } message: {
            Text("Unpairing removes this remote's key. To use it again you'll pair once more and press Allow on the TV.")
        }
    }

    private var connectionSection: some View {
        Section("Connection") {
            HStack {
                Circle().fill(model.status.connected ? Theme.ok : Theme.faint).frame(width: 9, height: 9)
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.status.connected ? "Connected" : model.status.tvIsOff ? "TV is off" : "Not connected")
                    if let error = model.status.lastError, !model.status.connected, !error.meansTVIsOff {
                        Text(error.message).font(.footnote).foregroundStyle(Theme.muted)
                    }
                }
                Spacer()
                Button("Reconnect") {
                    Haptics.tap()
                    model.retry()
                }
                .buttonStyle(.bordered)
            }
            if model.status.lastError == .localNetworkDenied || probe == .localNetworkDenied {
                VStack(alignment: .leading, spacing: 8) {
                    Label("Local Network access is off", systemImage: "wifi.exclamationmark").foregroundStyle(Theme.danger)
                    Hint("Remote needs it to reach the TV. Turn it on in Settings → Privacy & Security → Local Network → Remote.")
                    Button("Open Settings", action: model.openSystemSettings).buttonStyle(.borderedProminent)
                }
            }
            if model.status.lastError == .certificateChanged {
                VStack(alignment: .leading, spacing: 8) {
                    Label("The TV's security certificate changed", systemImage: "lock.trianglebadge.exclamationmark").foregroundStyle(Theme.danger)
                    Hint("This happens after some firmware updates, or if a different device now uses the TV's address. Only trust it if this is your TV and you just updated it.")
                    Button("Trust the TV's new certificate", action: model.trustNewCertificate).buttonStyle(.bordered)
                }
            }
        }
        .listRowBackground(Theme.card)
    }

    private var tvSection: some View {
        Section {
            if settings.demoMode {
                Hint("Using the demo TV. Turn off Demo TV below to use your own.")
            } else {
                LabeledContent("IP address") {
                    TextField("192.168.1.50", text: $host)
                        .keyboardType(.decimalPad)
                        .multilineTextAlignment(.trailing)
                        .onSubmit(saveAddress)
                }
                LabeledContent("MAC address") {
                    TextField("Filled in after pairing", text: $mac)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .multilineTextAlignment(.trailing)
                        .onSubmit(saveAddress)
                }
                if host != settings.tvHost || mac != settings.tvMAC {
                    Button("Save address", action: saveAddress)
                        .disabled(!AppSettings.isValidIPv4(host) || (!mac.isEmpty && WakeOnLAN.normalizedMAC(mac) == nil))
                }
                Button("Find TVs on this network") { showDiscovery = true }
            }
        } header: {
            Text("TV")
        } footer: {
            if !settings.demoMode {
                Text("The MAC address is only needed to turn the TV on. Remote reads it from the TV once paired.")
            }
        }
        .listRowBackground(Theme.card)
    }

    private var pairingSection: some View {
        Section("TV pairing") {
            if model.status.paired {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Paired with this TV")
                        Text("Unpairing removes this remote's key.").font(.footnote).foregroundStyle(Theme.muted)
                    }
                    Spacer()
                    Button("Unpair", role: .destructive) { confirmUnpair = true }.buttonStyle(.bordered)
                }
            } else {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Not paired")
                        Text(model.pairingMessage ?? "Pair once so this remote can control the TV.")
                            .font(.footnote)
                            .foregroundStyle(model.pairingMessage != nil && !model.pairing ? Theme.danger : Theme.muted)
                    }
                    Spacer()
                    Button(model.pairing ? "Waiting…" : "Pair", action: model.pair)
                        .buttonStyle(.borderedProminent)
                        .disabled(model.pairing || !settings.isConfigured)
                }
                VStack(alignment: .leading, spacing: 6) {
                    step(1, "Turn the TV on. It must be on the same Wi-Fi as this iPhone.")
                    step(2, "Tap Pair.")
                    step(3, "A prompt appears on the TV. Choose Allow (or Accept) with the TV's own remote within 60 seconds.")
                    step(4, "That's it: Remote connects, and remembers the TV from then on.")
                }
                .font(.footnote)
                .foregroundStyle(Theme.muted)
            }
        }
        .listRowBackground(Theme.card)
    }

    private func step(_ n: Int, _ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text("\(n).").monospacedDigit()
            Text(text)
        }
    }

    private func saveAddress() {
        let newHost = host.trimmingCharacters(in: .whitespaces)
        guard AppSettings.isValidIPv4(newHost) else {
            model.show("That isn't an IP address like 192.168.1.50")
            return
        }
        let normalizedMAC = mac.isEmpty ? "" : (WakeOnLAN.normalizedMAC(mac) ?? mac)
        settings.tvHost = newHost
        settings.tvMAC = normalizedMAC
        host = newHost
        mac = normalizedMAC
        Task {
            await model.applyConfiguration()
            probe = await TVDiscovery.isReachable(host: newHost, port: 3001, timeout: .seconds(3))
        }
    }
}

/// "Find TVs on this network": Bonjour (AirPlay) browse, keeping hosts that answer on the webOS port.
struct DiscoverySheet: View {
    let onPick: (DiscoveredTV) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var found: [DiscoveredTV] = []
    @State private var searching = true
    @State private var denied = false

    var body: some View {
        NavigationStack {
            List {
                if denied {
                    Text("Local Network access is off for Remote. Turn it on in Settings → Privacy & Security → Local Network.")
                        .foregroundStyle(Theme.danger)
                }
                ForEach(found) { tv in
                    Button {
                        onPick(tv)
                        dismiss()
                    } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(tv.name).foregroundStyle(Theme.text)
                            Text([tv.host, tv.model].compactMap { $0 }.joined(separator: " · ")).font(.footnote).foregroundStyle(Theme.muted)
                        }
                    }
                    .listRowBackground(Theme.card)
                }
                if searching {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text("Looking for TVs…").foregroundStyle(Theme.muted)
                    }
                    .listRowBackground(Color.clear)
                } else if found.isEmpty, !denied {
                    Text("No TVs found. Older webOS TVs don't announce themselves: type the IP address instead (TV: Settings → Network → Wi-Fi/Wired → Advanced).")
                        .foregroundStyle(Theme.muted)
                        .listRowBackground(Color.clear)
                }
            }
            .scrollContentBackground(.hidden)
            .navigationTitle("Find TVs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .task {
            do {
                for try await tv in TVDiscovery.browse() where !found.contains(tv) {
                    found.append(tv)
                }
            } catch {
                denied = TVError(error) == .localNetworkDenied
            }
            searching = false
        }
    }
}

/// First run: pick a TV (or the demo), then pair.
struct SetupView: View {
    @Environment(RemoteModel.self) private var model
    @Environment(AppSettings.self) private var settings
    @State private var host = ""
    @State private var found: [DiscoveredTV] = []
    @State private var searching = true
    @State private var denied = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 10) {
                        Image(systemName: "appletvremote.gen4.fill").font(.system(size: 40)).foregroundStyle(Theme.accent)
                        Text("Set up your TV").font(.title2.bold())
                        Text("Remote controls an LG webOS TV directly over your Wi-Fi. Pick your TV, then press Allow on the TV when it asks.")
                            .foregroundStyle(Theme.muted)
                    }
                    .padding(.vertical, 8)
                }
                .listRowBackground(Color.clear)

                Section("TVs on this network") {
                    if denied {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Local Network access is off for Remote.").foregroundStyle(Theme.danger)
                            Button("Open Settings", action: model.openSystemSettings)
                        }
                    }
                    ForEach(found) { tv in
                        Button { use(tv.host) } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(tv.name).foregroundStyle(Theme.text)
                                Text(tv.host).font(.footnote).foregroundStyle(Theme.muted)
                            }
                        }
                    }
                    if searching {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("Looking for TVs…").foregroundStyle(Theme.muted)
                        }
                    } else if found.isEmpty, !denied {
                        Text("None found. Type the TV's IP address below.").foregroundStyle(Theme.muted)
                    }
                }
                .listRowBackground(Theme.card)

                Section {
                    TextField("TV IP address, e.g. 192.168.1.50", text: $host)
                        .keyboardType(.decimalPad)
                    Button("Use this address") { use(host) }
                        .disabled(!AppSettings.isValidIPv4(host.trimmingCharacters(in: .whitespaces)))
                } header: {
                    Text("Or enter it")
                } footer: {
                    Text("On the TV: Settings → Network → Wi-Fi Connection (or Wired) → Advanced Wi-Fi Settings.")
                }
                .listRowBackground(Theme.card)

                Section {
                    Button("Try the demo TV (no TV needed)") {
                        settings.demoMode = true
                        finish()
                    }
                }
                .listRowBackground(Theme.card)
            }
            .scrollContentBackground(.hidden)
            .background(Theme.bg)
            .toolbar {
                if settings.isConfigured {
                    ToolbarItem(placement: .topBarTrailing) { Button("Close") { model.showSetup = false } }
                }
            }
        }
        .task {
            do {
                for try await tv in TVDiscovery.browse(timeout: .seconds(15)) where !found.contains(tv) {
                    found.append(tv)
                }
            } catch {
                denied = TVError(error) == .localNetworkDenied
            }
            searching = false
        }
    }

    private func use(_ address: String) {
        let trimmed = address.trimmingCharacters(in: .whitespaces)
        guard AppSettings.isValidIPv4(trimmed) else { return }
        settings.demoMode = false
        settings.tvHost = trimmed
        finish()
    }

    private func finish() {
        Haptics.success()
        model.showSetup = false
        Task {
            await model.applyConfiguration()
            model.openMenu(at: .settings)  // pairing is right there
        }
    }
}
