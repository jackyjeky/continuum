import Photos
import SwiftUI

struct ConnectView: View {
    @EnvironmentObject private var session: ContinuumSessionManager
    @State private var showScanner = false
    @State private var pinTarget: DiscoveredPC?
    @State private var pinText = ""
    @State private var pairingBusy = false
    @State private var pairingError: String?
    @State private var urlDraft = ""
    @State private var pulse = false

    var body: some View {
        NavigationStack {
            List {
                // AirDrop-style circular target card
                Section {
                    VStack(spacing: 14) {
                        ZStack {
                            Circle()
                                .stroke(
                                    (session.isConnected ? ContinuumTheme.systemGreen : ContinuumTheme.systemBlue).opacity(0.22),
                                    lineWidth: 2
                                )
                                .frame(width: pulse ? 124 : 96, height: pulse ? 124 : 96)
                                .opacity(pulse ? 0 : 0.8)
                                .animation(.easeOut(duration: 1.9).repeatForever(autoreverses: false), value: pulse)

                            Circle()
                                .fill(
                                    LinearGradient(
                                        colors: session.isConnected
                                            ? [ContinuumTheme.systemGreen, ContinuumTheme.systemGreen.opacity(0.75)]
                                            : [ContinuumTheme.systemBlue, Color.indigo],
                                        startPoint: .topLeading,
                                        endPoint: .bottomTrailing
                                    )
                                )
                                .frame(width: 84, height: 84)
                                .shadow(color: (session.isConnected ? ContinuumTheme.systemGreen : ContinuumTheme.systemBlue).opacity(0.32), radius: 14, y: 6)

                            Image(systemName: session.isConnected ? "desktopcomputer" : "dot.radiowaves.left.and.right")
                                .font(.system(size: 32, weight: .semibold))
                                .foregroundColor(.white)
                        }
                        .frame(height: 126)

                        VStack(spacing: 4) {
                            Text(session.pairedPC?.pcName ?? "Find Your PC")
                                .font(.title3.weight(.semibold))
                            if let pc = session.pairedPC {
                                HStack(spacing: 6) {
                                    Circle()
                                        .fill(session.isConnected ? ContinuumTheme.systemGreen : Color.orange)
                                        .frame(width: 7, height: 7)
                                    Text(session.isConnected ? "Connected · \(pc.host)" : "Offline · Tap to reconnect")
                                        .font(.caption.monospacedDigit())
                                        .foregroundColor(.secondary)
                                    if let rtt = session.rttMs {
                                        Text("· \(rtt) ms")
                                            .font(.caption.monospacedDigit())
                                            .foregroundColor(.secondary)
                                    }
                                }
                            } else {
                                Text("Same Wi-Fi · Zero cloud account")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                        }

                        HStack(spacing: 10) {
                            if session.pairedPC != nil && !session.isConnected {
                                Button {
                                    session.connect()
                                } label: {
                                    Label("Reconnect", systemImage: "arrow.clockwise")
                                        .font(.subheadline.weight(.semibold))
                                        .padding(.horizontal, 16)
                                        .padding(.vertical, 9)
                                        .background(ContinuumTheme.systemBlue, in: Capsule())
                                        .foregroundColor(.white)
                                }
                                .buttonStyle(.plain)
                            }

                            Button {
                                showScanner = true
                            } label: {
                                Label(session.pairedPC == nil ? "Scan QR Code" : "Re-Pair QR", systemImage: "qrcode.viewfinder")
                                    .font(.subheadline.weight(.semibold))
                                    .padding(.horizontal, 16)
                                    .padding(.vertical, 9)
                                    .background(ContinuumTheme.systemBlue.opacity(session.pairedPC == nil ? 1 : 0.14), in: Capsule())
                                    .foregroundColor(session.pairedPC == nil ? .white : ContinuumTheme.systemBlue)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 12)
                    .listRowBackground(ContinuumTheme.card)
                }

                // Photo Library LAN Server Card
                Section("Photo Library LAN Server") {
                    HStack(spacing: 12) {
                        Image(systemName: "photo.stack.fill")
                            .font(.title3)
                            .foregroundColor(session.mediaServerActive ? ContinuumTheme.systemGreen : ContinuumTheme.systemBlue)
                            .frame(width: 30)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(session.mediaServerActive ? "Streaming Live to PC" : "Ready in Foreground")
                                .font(.subheadline.weight(.medium))
                            Text(photoStatusSubtitle)
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                        Spacer()
                        if session.photoPermission != .authorized && session.photoPermission != .limited {
                            Button("Allow") {
                                Task { await session.requestPhotoAccess() }
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.small)
                        } else if let port = session.mediaPort {
                            Text(":\(port)")
                                .font(.caption.monospacedDigit())
                                .foregroundColor(.secondary)
                        }
                    }
                }

                // Universal Clipboard & URL Handoff
                if session.pairedPC != nil {
                    Section("Universal Clipboard") {
                        HStack(spacing: 12) {
                            Button {
                                let gen = UIImpactFeedbackGenerator(style: .light)
                                gen.impactOccurred()
                                Task { await session.pushCurrentClipboard() }
                            } label: {
                                Label("Send to PC", systemImage: "doc.on.clipboard.fill")
                                    .font(.subheadline.weight(.semibold))
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 10)
                                    .background(ContinuumTheme.systemBlue, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    .foregroundColor(.white)
                            }
                            .buttonStyle(.plain)

                            Button {
                                let gen = UIImpactFeedbackGenerator(style: .light)
                                gen.impactOccurred()
                                Task { await session.pullPCClipboard() }
                            } label: {
                                Label("Get from PC", systemImage: "arrow.down.doc.fill")
                                    .font(.subheadline.weight(.semibold))
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 10)
                                    .background(Color.secondary.opacity(0.14), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    .foregroundColor(.primary)
                            }
                            .buttonStyle(.plain)
                        }
                        .padding(.vertical, 4)
                    }

                    Section("Open URL on Windows") {
                        HStack {
                            TextField("https://example.com", text: $urlDraft)
                                .keyboardType(.URL)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                            Button {
                                let target = urlDraft
                                urlDraft = ""
                                Task { await session.sendURLToPC(target) }
                            } label: {
                                Image(systemName: "arrow.up.circle.fill")
                                    .font(.title2)
                                    .foregroundColor(ContinuumTheme.systemBlue)
                            }
                            .disabled(urlDraft.trimmingCharacters(in: .whitespaces).isEmpty)
                        }
                    }
                }

                // Discovered PCs via Bonjour
                NearbyPCsSection(browser: session.browser) { pc in
                    pinText = ""
                    pairingError = nil
                    pinTarget = pc
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Continuum")
            .onAppear { pulse = true }
            .sheet(isPresented: $showScanner) {
                QRScannerView { payload in
                    Task {
                        do {
                            try await session.pair(host: payload.host, port: payload.port, pin: payload.pin)
                        } catch {
                            session.showBanner("Pairing failed: \(error.localizedDescription)")
                        }
                    }
                }
            }
            .sheet(item: $pinTarget) { target in
                PinEntrySheet(
                    target: target,
                    pinText: $pinText,
                    busy: $pairingBusy,
                    errorMessage: $pairingError
                ) {
                    Task {
                        pairingBusy = true
                        pairingError = nil
                        do {
                            try await session.pair(host: target.host, port: target.port, pin: pinText)
                            pinTarget = nil
                        } catch {
                            pairingError = error.localizedDescription
                        }
                        pairingBusy = false
                    }
                }
            }
        }
    }

    private var photoStatusSubtitle: String {
        switch session.photoPermission {
        case .authorized:
            return session.mediaServerActive
                ? "Albums, Videos & Live Photos accessible over LAN"
                : "Keep app open to browse Photos from Windows"
        case .limited:
            return "Limited Photo Library access granted"
        case .denied, .restricted:
            return "Permission denied — enable in iOS Settings"
        default:
            return "Allow access to stream Photos & Live Photos to Windows"
        }
    }
}

private struct NearbyPCsSection: View {
    @ObservedObject var browser: BonjourBrowser
    let onSelect: (DiscoveredPC) -> Void

    var body: some View {
        Section("Nearby Windows PCs") {
            if browser.discoveredPCs.isEmpty {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Searching _continuum._tcp on local Wi-Fi…")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                }
                .padding(.vertical, 4)
            } else {
                ForEach(browser.discoveredPCs) { pc in
                    Button {
                        onSelect(pc)
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: "laptopcomputer")
                                .font(.title3)
                                .foregroundColor(ContinuumTheme.systemBlue)
                                .frame(width: 28)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(pc.name)
                                    .font(.body.weight(.medium))
                                    .foregroundColor(.primary)
                                Text("\(pc.host):\(pc.port)")
                                    .font(.caption.monospacedDigit())
                                    .foregroundColor(.secondary)
                            }
                            Spacer()
                            Text("Pair")
                                .font(.subheadline.weight(.semibold))
                                .foregroundColor(ContinuumTheme.systemBlue)
                        }
                    }
                }
            }
        }
    }
}

private struct PinEntrySheet: View {
    let target: DiscoveredPC
    @Binding var pinText: String
    @Binding var busy: Bool
    @Binding var errorMessage: String?
    let onSubmit: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                Text("Enter the 6-digit PIN displayed in Continuum on \(target.name).")
                    .font(.subheadline)
                    .foregroundColor(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal)

                TextField("000000", text: $pinText)
                    .keyboardType(.numberPad)
                    .font(.system(size: 32, weight: .semibold, design: .rounded).monospacedDigit())
                    .multilineTextAlignment(.center)
                    .padding(.vertical, 12)
                    .padding(.horizontal, 24)
                    .background(Color.secondary.opacity(0.12), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .onChange(of: pinText) { val in
                        pinText = String(val.filter(\.isNumber).prefix(6))
                    }
                    .padding(.horizontal, 40)

                if let err = errorMessage {
                    Text(err)
                        .font(.footnote)
                        .foregroundColor(.red)
                }

                Button {
                    onSubmit()
                } label: {
                    Group {
                        if busy {
                            ProgressView().tint(.white)
                        } else {
                            Text("Pair PC").font(.body.weight(.semibold))
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(pinText.count == 6 ? ContinuumTheme.systemBlue : Color.gray.opacity(0.4), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .foregroundColor(.white)
                }
                .disabled(pinText.count != 6 || busy)
                .padding(.horizontal, 28)

                Spacer()
            }
            .padding(.top, 24)
            .navigationTitle("Pair \(target.name)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .presentationDetents([.height(320)])
    }
}
