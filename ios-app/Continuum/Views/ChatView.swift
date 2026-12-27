import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct ChatView: View {
    @EnvironmentObject private var session: ContinuumSessionManager
    @State private var draft = ""
    @State private var selectedPhoto: PhotosPickerItem?
    @State private var isSending = false
    @State private var shareURL: URL?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 10) {
                            if session.chatMessages.isEmpty {
                                VStack(spacing: 10) {
                                    Image(systemName: "bubble.left.and.bubble.right.fill")
                                        .font(.system(size: 40))
                                        .foregroundColor(ContinuumTheme.systemBlue.opacity(0.6))
                                    Text("Local Quick Chat")
                                        .font(.headline)
                                    Text("Send notes, clickable links, or photos straight to your Windows PC over Wi-Fi.")
                                        .font(.footnote)
                                        .foregroundColor(.secondary)
                                        .multilineTextAlignment(.center)
                                        .padding(.horizontal, 32)
                                }
                                .frame(maxWidth: .infinity)
                                .padding(.top, 90)
                            } else {
                                ForEach(session.chatMessages) { msg in
                                    ChatBubbleRow(
                                        message: msg,
                                        onCopy: {
                                            UIPasteboard.general.string = msg.text
                                            session.showBanner("Copied text")
                                        },
                                        onSaveAttachment: { att in
                                            Task {
                                                if let saved = await session.downloadChatAttachment(att) {
                                                    shareURL = saved
                                                }
                                            }
                                        },
                                        onShareAttachment: { att in
                                            if let path = att.localPath, FileManager.default.fileExists(atPath: path) {
                                                shareURL = URL(fileURLWithPath: path)
                                            } else {
                                                Task {
                                                    if let saved = await session.downloadChatAttachment(att) {
                                                        shareURL = saved
                                                    }
                                                }
                                            }
                                        }
                                    )
                                    .id(msg.id)
                                }
                            }
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 12)
                    }
                    .onChange(of: session.chatMessages.count) { _ in
                        if let lastId = session.chatMessages.last?.id {
                            withAnimation(.easeOut(duration: 0.22)) {
                                proxy.scrollTo(lastId, anchor: .bottom)
                            }
                        }
                    }
                }

                Divider().opacity(0.5)

                // Composer bar
                HStack(alignment: .bottom, spacing: 10) {
                    PhotosPicker(selection: $selectedPhoto, matching: .any(of: [.images, .videos])) {
                        Image(systemName: "plus.circle.fill")
                            .font(.system(size: 28))
                            .foregroundColor(ContinuumTheme.systemBlue)
                    }
                    .disabled(isSending)
                    .onChange(of: selectedPhoto) { item in
                        guard let item else { return }
                        Task {
                            isSending = true
                            if let data = try? await item.loadTransferable(type: Data.self) {
                                let ext = item.supportedContentTypes.first?.preferredFilenameExtension ?? "jpg"
                                let filename = "CHAT_\(Int(Date().timeIntervalSince1970)).\(ext)"
                                let tmp = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
                                try? data.write(to: tmp)
                                let mime = item.supportedContentTypes.first?.preferredMIMEType ?? "image/jpeg"
                                let text = draft
                                draft = ""
                                await session.sendChatMessage(
                                    text: text,
                                    attachmentURL: tmp,
                                    fileName: filename,
                                    mimeType: mime
                                )
                            }
                            selectedPhoto = nil
                            isSending = false
                        }
                    }

                    TextField("Message PC…", text: $draft, axis: .vertical)
                        .lineLimit(1...4)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 9)
                        .background(
                            RoundedRectangle(cornerRadius: 20, style: .continuous)
                                .fill(Color(UIColor.secondarySystemFill))
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 20, style: .continuous)
                                .strokeBorder(ContinuumTheme.hairline, lineWidth: 0.5)
                        )

                    Button {
                        sendDraft()
                    } label: {
                        Image(systemName: "arrow.up.circle.fill")
                            .font(.system(size: 30))
                            .foregroundColor(
                                draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                    ? Color.secondary.opacity(0.4)
                                    : ContinuumTheme.systemBlue
                            )
                    }
                    .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || isSending)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 10)
                .background(.ultraThinMaterial)
            }
            .background(ContinuumTheme.background)
            .navigationTitle("Messages")
            .toolbar {
                if !session.chatMessages.isEmpty {
                    ToolbarItem(placement: .navigationBarTrailing) {
                        Button("Clear", role: .destructive) {
                            session.clearChatHistory()
                        }
                        .font(.subheadline)
                    }
                }
            }
            .sheet(item: Binding(
                get: { shareURL.map { ChatShareURL(url: $0) } },
                set: { shareURL = $0?.url }
            )) { wrapped in
                ChatActivitySheet(url: wrapped.url)
            }
        }
    }

    private func sendDraft() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        draft = ""
        isSending = true
        Task {
            await session.sendChatMessage(text: text)
            isSending = false
        }
    }
}

private struct ChatBubbleRow: View {
    let message: ChatMessage
    let onCopy: () -> Void
    let onSaveAttachment: (ChatAttachment) -> Void
    let onShareAttachment: (ChatAttachment) -> Void

    private var isOutgoing: Bool { message.sender == "mobile" }

    private var timeLabel: String {
        let date = Date(timeIntervalSince1970: Double(message.timestamp) / 1000.0)
        return DateFormatter.localizedString(from: date, dateStyle: .none, timeStyle: .short)
    }

    var body: some View {
        HStack {
            if isOutgoing { Spacer(minLength: 48) }

            VStack(alignment: isOutgoing ? .trailing : .leading, spacing: 3) {
                VStack(alignment: .leading, spacing: 6) {
                    if let att = message.attachment {
                        if let b64 = att.thumbnailBase64,
                           let data = Data(base64Encoded: b64),
                           let uiImg = UIImage(data: data) {
                            Image(uiImage: uiImg)
                                .resizable()
                                .scaledToFill()
                                .frame(maxWidth: 220, maxHeight: 190)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }

                        HStack(spacing: 8) {
                            Image(systemName: "doc.fill")
                                .font(.caption)
                            VStack(alignment: .leading, spacing: 1) {
                                Text(att.fileName)
                                    .font(.caption.weight(.semibold))
                                    .lineLimit(1)
                                Text(ContinuumFormat.bytes(att.sizeBytes))
                                    .font(.caption2.monospacedDigit())
                                    .opacity(0.75)
                            }
                            if att.downloadPath != nil {
                                Button {
                                    onSaveAttachment(att)
                                } label: {
                                    Image(systemName: "arrow.down.circle.fill")
                                        .font(.body)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 7)
                        .background(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .fill(isOutgoing ? Color.white.opacity(0.18) : ContinuumTheme.card)
                        )
                    }

                    if !message.text.isEmpty {
                        Text(LocalizedStringKey(message.text))
                            .font(.body)
                            .tint(isOutgoing ? .white : ContinuumTheme.systemBlue)
                    }
                }
                .padding(.horizontal, 13)
                .padding(.vertical, 9)
                .foregroundColor(isOutgoing ? .white : .primary)
                .background(
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .fill(isOutgoing ? ContinuumTheme.systemBlue : Color(UIColor.secondarySystemFill))
                )
                .contextMenu {
                    if !message.text.isEmpty {
                        Button {
                            onCopy()
                        } label: {
                            Label("Copy Text", systemImage: "doc.on.doc")
                        }
                    }
                    if let att = message.attachment {
                        if att.downloadPath != nil {
                            Button {
                                onSaveAttachment(att)
                            } label: {
                                Label("Save Attachment", systemImage: "arrow.down.circle")
                            }
                        }
                        Button {
                            onShareAttachment(att)
                        } label: {
                            Label("Share", systemImage: "square.and.arrow.up")
                        }
                    }
                }

                HStack(spacing: 4) {
                    Text(timeLabel)
                    if isOutgoing {
                        Image(systemName: message.delivered ? "checkmark.circle.fill" : "clock")
                    }
                }
                .font(.caption2.monospacedDigit())
                .foregroundColor(.secondary)
                .padding(.horizontal, 4)
            }

            if !isOutgoing { Spacer(minLength: 48) }
        }
    }
}

private struct ChatShareURL: Identifiable {
    let id = UUID()
    let url: URL
}

private struct ChatActivitySheet: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url], applicationActivities: nil)
    }
    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
