import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var session: ContinuumSessionManager
    @State private var manualHost = ""
    @State private var manualPort = "\(ContinuumProtocol.defaultPort)"
    @State private var manualPin = ""
    @State private var manualError: String?
    @State private var confirmUnpair = false

    var body: some View {
        NavigationStack {
            List {
                if let pc = session.pairedPC {
                    Section("Paired Windows PC") {
                        LabeledContent("Name", value: pc.pcName)
                        LabeledContent("Address", value: "\(pc.host):\(pc.port)")
                        LabeledContent("Status", value: session.isConnected ? "Connected" : "Offline")
                        Button("Unpair This PC", role: .destructive) {
                            confirmUnpair = true
                        }
                    }
                }

                Section("Manual LAN Pairing") {
                    TextField("PC IPv4 (e.g. 192.168.1.42)", text: $manualHost)
                        .keyboardType(.numbersAndPunctuation)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    TextField("Port (47474)", text: $manualPort)
                        .keyboardType(.numberPad)
                    TextField("6-digit PIN", text: $manualPin)
                        .keyboardType(.numberPad)
                    if let manualError {
                        Text(manualError)
                            .font(.caption)
                            .foregroundColor(.red)
                    }
                    Button("Pair Manually") {
                        manualError = nil
                        guard let port = Int(manualPort), !manualHost.isEmpty, manualPin.count == 6 else {
                            manualError = "Enter IP, port, and 6-digit PIN."
                            return
                        }
                        Task {
                            do {
                                try await session.pair(host: manualHost.trimmingCharacters(in: .whitespaces), port: port, pin: manualPin)
                                manualPin = ""
                            } catch {
                                manualError = error.localizedDescription
                            }
                        }
                    }
                    .foregroundColor(ContinuumTheme.systemBlue)
                }

                Section("Behavior") {
                    Toggle("Auto-Accept Incoming Transfers", isOn: $session.autoAcceptTransfers)
                    Toggle("Keep Screen Awake in Foreground", isOn: $session.keepAwakeForeground)
                    Toggle("Natural Trackpad Scrolling", isOn: $session.naturalScroll)
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text("Trackpad Sensitivity")
                            Spacer()
                            Text(String(format: "%.1f×", session.trackpadSensitivity))
                                .foregroundColor(.secondary)
                                .monospacedDigit()
                        }
                        Slider(value: $session.trackpadSensitivity, in: 0.5...3.0, step: 0.1)
                    }
                }

                Section("Apple Shortcuts (AppIntents)") {
                    VStack(alignment: .leading, spacing: 6) {
                        Label("Open URL on Windows", systemImage: "arrow.up.forward.app")
                        Label("Send Clipboard to Windows", systemImage: "doc.on.clipboard")
                        Label("Control Windows PC", systemImage: "playpause.fill")
                    }
                    .font(.subheadline)
                    .foregroundColor(.secondary)
                    .padding(.vertical, 2)
                }

                Section("About") {
                    LabeledContent("Continuum", value: "v0.1.0 (Protocol v1)")
                    Text("100% local Wi-Fi companion. No telemetry, no cloud accounts. Only pair on trusted private networks.")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Settings")
            .alert("Unpair \(session.pairedPC?.pcName ?? "PC")?", isPresented: $confirmUnpair) {
                Button("Cancel", role: .cancel) {}
                Button("Unpair", role: .destructive) { session.unpair() }
            } message: {
                Text("You can re-pair anytime using the 6-digit PIN or QR code.")
            }
        }
    }
}
