import SwiftUI

struct RemoteView: View {
    @EnvironmentObject private var session: ContinuumSessionManager
    @State private var textInput = ""
    @State private var dragLocked = false
    @State private var pendingPowerAction: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    // Full-Area Trackpad Card
                    VStack(spacing: 0) {
                        ZStack {
                            TrackpadSurface(
                                sensitivity: session.trackpadSensitivity,
                                naturalScroll: session.naturalScroll,
                                onMove: { dx, dy in
                                    session.sendWS(.mouseMove(dx: dx, dy: dy))
                                },
                                onClick: { button, action in
                                    let gen = UIImpactFeedbackGenerator(style: button == "right" ? .medium : .light)
                                    gen.impactOccurred()
                                    session.sendWS(.mouseClick(button: button, action: action))
                                },
                                onScroll: { dx, dy in
                                    session.sendWS(.scroll(dx: dx, dy: dy))
                                }
                            )
                            .frame(height: 300)

                            VStack(spacing: 6) {
                                Image(systemName: session.isConnected ? "hand.draw.fill" : "wifi.slash")
                                    .font(.title2)
                                    .foregroundColor(.secondary.opacity(0.45))
                                Text(session.isConnected ? "1 finger move · 2 finger scroll" : "Connect to PC to use Trackpad")
                                    .font(.caption.weight(.medium))
                                    .foregroundColor(.secondary.opacity(0.75))
                            }
                            .allowsHitTesting(false)
                        }

                        Divider().opacity(0.45)

                        HStack(spacing: 0) {
                            Button {
                                UIImpactFeedbackGenerator(style: .light).impactOccurred()
                                session.sendWS(.mouseClick(button: "left", action: "click"))
                            } label: {
                                Text("Left Click")
                                    .font(.subheadline.weight(.medium))
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 12)
                            }
                            Divider().frame(height: 24).opacity(0.45)
                            Button {
                                dragLocked.toggle()
                                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                                session.sendWS(.mouseClick(button: "left", action: dragLocked ? "press" : "release"))
                            } label: {
                                Label(dragLocked ? "Dragging" : "Drag", systemImage: dragLocked ? "lock.fill" : "hand.pinch")
                                    .font(.subheadline.weight(.medium))
                                    .foregroundColor(dragLocked ? .orange : ContinuumTheme.systemBlue)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 12)
                            }
                            Divider().frame(height: 24).opacity(0.45)
                            Button {
                                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                                session.sendWS(.mouseClick(button: "right", action: "click"))
                            } label: {
                                Text("Right Click")
                                    .font(.subheadline.weight(.medium))
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 12)
                            }
                        }
                    }
                    .continuumCard(cornerRadius: 26)

                    // Keyboard Bar
                    VStack(spacing: 10) {
                        HStack(spacing: 8) {
                            TextField("Type text on Windows PC…", text: $textInput)
                                .textFieldStyle(.plain)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 9)
                                .background(Color.secondary.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                                .submitLabel(.send)
                                .onSubmit { sendTypedText() }
                            Button {
                                sendTypedText()
                            } label: {
                                Image(systemName: "paperplane.fill")
                                    .font(.body.weight(.semibold))
                                    .padding(10)
                                    .background(ContinuumTheme.systemBlue, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                                    .foregroundColor(.white)
                            }
                        }

                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                keyButton("Esc", key: "escape")
                                keyButton("Tab", key: "tab")
                                keyButton("Win", key: "win")
                                keyButton("⌫", key: "backspace")
                                keyButton("↵", key: "return")
                                keyButton("←", key: "left")
                                keyButton("↑", key: "up")
                                keyButton("↓", key: "down")
                                keyButton("→", key: "right")
                            }
                        }
                    }
                    .padding(14)
                    .continuumCard(cornerRadius: 22)

                    // Control Center–style Media & Power Grid
                    LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                        mediaTile("Prev", icon: "backward.fill", cmd: "previous")
                        mediaTile("Play / Pause", icon: "playpause.fill", cmd: "playPause")
                        mediaTile("Next", icon: "forward.fill", cmd: "next")
                        mediaTile("Vol −", icon: "speaker.wave.1.fill", cmd: "volumeDown")
                        mediaTile("Mute", icon: "speaker.slash.fill", cmd: "mute")
                        mediaTile("Vol +", icon: "speaker.wave.3.fill", cmd: "volumeUp")
                    }

                    HStack(spacing: 12) {
                        Button {
                            pendingPowerAction = "lock"
                        } label: {
                            Label("Lock PC", systemImage: "lock.fill")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 13)
                        }
                        .continuumCard(cornerRadius: 18)
                        .foregroundColor(.primary)

                        Button {
                            pendingPowerAction = "sleep"
                        } label: {
                            Label("Sleep PC", systemImage: "moon.zzz.fill")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 13)
                        }
                        .continuumCard(cornerRadius: 18)
                        .foregroundColor(.orange)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
            }
            .background(ContinuumTheme.background)
            .navigationTitle("Remote")
            .alert(
                pendingPowerAction == "sleep" ? "Sleep Windows PC?" : "Lock Windows PC?",
                isPresented: Binding(
                    get: { pendingPowerAction != nil },
                    set: { if !$0 { pendingPowerAction = nil } }
                )
            ) {
                Button("Cancel", role: .cancel) { pendingPowerAction = nil }
                Button("Confirm", role: .destructive) {
                    if let cmd = pendingPowerAction {
                        UINotificationFeedbackGenerator().notificationOccurred(.warning)
                        session.triggerMediaOrPower(cmd, isPower: true)
                    }
                    pendingPowerAction = nil
                }
            } message: {
                Text("Requires \"Allow Remote Lock & Sleep\" enabled in Continuum Desktop Settings.")
            }
        }
    }

    private func sendTypedText() {
        let trimmed = textInput
        guard !trimmed.isEmpty else { return }
        session.sendWS(.remoteText(trimmed))
        textInput = ""
        UIImpactFeedbackGenerator(style: .soft).impactOccurred()
    }

    private func keyButton(_ label: String, key: String) -> some View {
        Button {
            UIImpactFeedbackGenerator(style: .rigid).impactOccurred()
            session.sendWS(.remoteKey(key: key))
        } label: {
            Text(label)
                .font(.caption.weight(.semibold))
                .padding(.horizontal, 13)
                .padding(.vertical, 8)
                .background(Color.secondary.opacity(0.14), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
        .foregroundColor(.primary)
    }

    private func mediaTile(_ label: String, icon: String, cmd: String) -> some View {
        Button {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            session.triggerMediaOrPower(cmd, isPower: false)
        } label: {
            VStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.title3.weight(.semibold))
                    .foregroundColor(ContinuumTheme.systemBlue)
                Text(label)
                    .font(.caption.weight(.medium))
                    .foregroundColor(.primary)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
        }
        .continuumCard(cornerRadius: 20)
    }
}

private struct TrackpadSurface: UIViewRepresentable {
    let sensitivity: Double
    let naturalScroll: Bool
    let onMove: (Double, Double) -> Void
    let onClick: (String, String) -> Void
    let onScroll: (Double, Double) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(parent: self)
    }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .clear
        view.isMultipleTouchEnabled = true

        let pan1 = UIPanGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.handlePan1(_:)))
        pan1.minimumNumberOfTouches = 1
        pan1.maximumNumberOfTouches = 1
        view.addGestureRecognizer(pan1)

        let pan2 = UIPanGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.handlePan2(_:)))
        pan2.minimumNumberOfTouches = 2
        pan2.maximumNumberOfTouches = 2
        view.addGestureRecognizer(pan2)

        let tap1 = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.handleTap1))
        tap1.numberOfTouchesRequired = 1
        view.addGestureRecognizer(tap1)

        let tap2 = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.handleTap2))
        tap2.numberOfTouchesRequired = 2
        view.addGestureRecognizer(tap2)

        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        context.coordinator.parent = self
    }

    final class Coordinator: NSObject {
        var parent: TrackpadSurface
        private var lastPan1: CGPoint = .zero
        private var lastPan2: CGPoint = .zero

        init(parent: TrackpadSurface) {
            self.parent = parent
        }

        @objc func handlePan1(_ g: UIPanGestureRecognizer) {
            let point = g.translation(in: g.view)
            switch g.state {
            case .began:
                lastPan1 = .zero
            case .changed:
                let dx = Double(point.x - lastPan1.x) * parent.sensitivity
                let dy = Double(point.y - lastPan1.y) * parent.sensitivity
                lastPan1 = point
                parent.onMove(dx, dy)
            default:
                lastPan1 = .zero
            }
        }

        @objc func handlePan2(_ g: UIPanGestureRecognizer) {
            let point = g.translation(in: g.view)
            switch g.state {
            case .began:
                lastPan2 = .zero
            case .changed:
                let dx = Double(point.x - lastPan2.x) * (parent.naturalScroll ? 1 : -1)
                let dy = Double(point.y - lastPan2.y) * (parent.naturalScroll ? 1 : -1)
                lastPan2 = point
                parent.onScroll(dx, dy)
            default:
                lastPan2 = .zero
            }
        }

        @objc func handleTap1() {
            parent.onClick("left", "click")
        }

        @objc func handleTap2() {
            parent.onClick("right", "click")
        }
    }
}
