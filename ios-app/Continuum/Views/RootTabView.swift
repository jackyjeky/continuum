import SwiftUI

struct RootTabView: View {
    @EnvironmentObject private var session: ContinuumSessionManager

    var body: some View {
        ZStack(alignment: .top) {
            TabView {
                ConnectView()
                    .tabItem {
                        Label("Connect", systemImage: "dot.radiowaves.left.and.right")
                    }

                ChatView()
                    .tabItem {
                        Label("Messages", systemImage: "bubble.left.and.bubble.right.fill")
                    }

                TransfersView()
                    .tabItem {
                        Label("Transfers", systemImage: "arrow.left.arrow.right")
                    }

                RemoteView()
                    .tabItem {
                        Label("Remote", systemImage: "rectangle.and.hand.point.up.left")
                    }

                SettingsView()
                    .tabItem {
                        Label("Settings", systemImage: "gearshape.fill")
                    }
            }
            .tint(ContinuumTheme.systemBlue)

            if let banner = session.statusBanner {
                Text(banner)
                    .font(.footnote.weight(.semibold))
                    .foregroundColor(.primary)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(.ultraThinMaterial, in: Capsule())
                    .overlay(Capsule().strokeBorder(ContinuumTheme.hairline, lineWidth: 0.5))
                    .shadow(color: .black.opacity(0.12), radius: 10, y: 4)
                    .padding(.top, 8)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .animation(.spring(response: 0.35, dampingFraction: 0.82), value: session.statusBanner)
        .sheet(item: $session.pendingOffer) { offer in
            IncomingOfferSheet(offer: offer)
                .environmentObject(session)
        }
    }
}

private struct IncomingOfferSheet: View {
    @EnvironmentObject private var session: ContinuumSessionManager
    let offer: TransferItem

    var body: some View {
        VStack(spacing: 22) {
            Spacer().frame(height: 12)
            ZStack {
                Circle()
                    .fill(ContinuumTheme.systemBlue.opacity(0.14))
                    .frame(width: 96, height: 96)
                Image(systemName: offer.isFolderArchive ? "doc.zipper" : "doc.fill")
                    .font(.system(size: 40, weight: .semibold))
                    .foregroundColor(ContinuumTheme.systemBlue)
            }

            VStack(spacing: 6) {
                Text("Incoming from \(session.pairedPC?.pcName ?? "Windows PC")")
                    .font(.subheadline)
                    .foregroundColor(.secondary)
                Text(offer.fileName)
                    .font(.title3.weight(.semibold))
                    .multilineTextAlignment(.center)
                Text(ContinuumFormat.bytes(offer.totalBytes))
                    .font(.footnote.monospacedDigit())
                    .foregroundColor(.secondary)
            }
            .padding(.horizontal)

            HStack(spacing: 12) {
                Button(role: .cancel) {
                    session.declineOffer(offer)
                } label: {
                    Text("Decline")
                        .font(.body.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(Color.secondary.opacity(0.16), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                }
                .foregroundColor(.primary)

                Button {
                    session.acceptOffer(offer)
                } label: {
                    Text("Accept")
                        .font(.body.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(ContinuumTheme.systemBlue, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                }
                .foregroundColor(.white)
            }
            .padding(.horizontal, 20)
            Spacer()
        }
        .presentationDetents([.height(340)])
        .presentationDragIndicator(.visible)
    }
}
