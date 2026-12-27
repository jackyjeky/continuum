import SwiftUI
import UIKit
import UniformTypeIdentifiers

@objc(ShareViewController)
final class ShareViewController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear

        let model = ShareSheetViewModel(context: extensionContext)
        let host = UIHostingController(rootView: ShareSheetContentView(model: model))
        addChild(host)
        host.view.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(host.view)
        NSLayoutConstraint.activate([
            host.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            host.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            host.view.topAnchor.constraint(equalTo: view.topAnchor),
            host.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        host.didMove(toParent: self)
    }
}

private enum SharePayloadItem: Identifiable {
    case file(url: URL, name: String, mime: String)
    case url(URL)
    case text(String)

    var id: String {
        switch self {
        case .file(let url, _, _): return "file-\(url.absoluteString)"
        case .url(let u): return "url-\(u.absoluteString)"
        case .text(let t): return "text-\(t.hashValue)"
        }
    }

    var label: String {
        switch self {
        case .file(_, let name, _): return name
        case .url(let u): return u.absoluteString
        case .text(let t): return String(t.prefix(60))
        }
    }

    var icon: String {
        switch self {
        case .file: return "doc.fill"
        case .url: return "link"
        case .text: return "text.quote"
        }
    }
}

@MainActor
private final class ShareSheetViewModel: ObservableObject {
    @Published var items: [SharePayloadItem] = []
    @Published var pairedPC: PairedPC?
    @Published var isSending = false
    @Published var progress: Double = 0
    @Published var statusText = "Ready to send over local Wi-Fi"
    @Published var didFinish = false
    @Published var errorText: String?

    private weak var extensionContext: NSExtensionContext?

    init(context: NSExtensionContext?) {
        self.extensionContext = context
        self.pairedPC = SharedStore.shared.pairedPC
        Task { await extractItems() }
    }

    func cancel() {
        extensionContext?.completeRequest(returningItems: nil)
    }

    private func extractItems() async {
        guard let inputItems = extensionContext?.inputItems as? [NSExtensionItem] else { return }
        var collected: [SharePayloadItem] = []

        for extItem in inputItems {
            for provider in extItem.attachments ?? [] {
                if provider.hasItemConformingToTypeIdentifier(UTType.movie.identifier),
                   let url = await loadFileCopy(provider: provider, typeId: UTType.movie.identifier, fallbackExt: "mov") {
                    collected.append(.file(url: url, name: url.lastPathComponent, mime: "video/quicktime"))
                } else if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier),
                          let url = await loadFileCopy(provider: provider, typeId: UTType.image.identifier, fallbackExt: "jpg") {
                    let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "image/jpeg"
                    collected.append(.file(url: url, name: url.lastPathComponent, mime: mime))
                } else if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier),
                          let url = await loadURL(provider: provider, typeId: UTType.fileURL.identifier) {
                    let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
                    collected.append(.file(url: url, name: url.lastPathComponent, mime: mime))
                } else if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier),
                          let url = await loadURL(provider: provider, typeId: UTType.url.identifier),
                          !url.isFileURL {
                    collected.append(.url(url))
                } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
                          let text = await loadText(provider: provider) {
                    collected.append(.text(text))
                }
            }
        }
        self.items = collected
    }

    func sendAll() {
        guard let pc = pairedPC else {
            errorText = "Open Continuum and pair with your Windows PC first."
            return
        }
        guard !items.isEmpty else { return }
        isSending = true
        errorText = nil
        progress = 0

        Task {
            let total = Double(items.count)
            for (idx, item) in items.enumerated() {
                do {
                    switch item {
                    case .file(let url, let name, let mime):
                        statusText = "Sending \(name)…"
                        _ = try await ContinuumHTTPClient.shared.uploadFile(
                            fileURL: url,
                            fileName: name,
                            mimeType: mime,
                            to: pc
                        ) { [weak self] done, size, _ in
                            let itemFrac = size > 0 ? Double(done) / Double(size) : 1.0
                            Task { @MainActor in
                                self?.progress = (Double(idx) + itemFrac) / total
                            }
                        }
                    case .url(let u):
                        statusText = "Opening link on \(pc.pcName)…"
                        try await ContinuumHTTPClient.shared.openURLOnWindows(u, to: pc)
                    case .text(let t):
                        statusText = "Syncing text to clipboard…"
                        try await ContinuumHTTPClient.shared.pushClipboard(
                            ClipboardPayload(kind: "text", text: t, mimeType: "text/plain", sourceDevice: SharedStore.shared.deviceDisplayName),
                            to: pc
                        )
                    }
                    progress = Double(idx + 1) / total
                } catch {
                    errorText = error.localizedDescription
                    isSending = false
                    UINotificationFeedbackGenerator().notificationOccurred(.error)
                    return
                }
            }

            isSending = false
            didFinish = true
            statusText = "Sent to \(pc.pcName)"
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            try? await Task.sleep(nanoseconds: 900_000_000)
            extensionContext?.completeRequest(returningItems: nil)
        }
    }

    private func loadFileCopy(provider: NSItemProvider, typeId: String, fallbackExt: String) async -> URL? {
        await withCheckedContinuation { continuation in
            provider.loadFileRepresentation(forTypeIdentifier: typeId) { url, _ in
                guard let url else {
                    continuation.resume(returning: nil)
                    return
                }
                let ext = url.pathExtension.isEmpty ? fallbackExt : url.pathExtension
                let name = url.deletingPathExtension().lastPathComponent + ".\(ext)"
                let dest = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString.prefix(6))_\(name)")
                do {
                    if FileManager.default.fileExists(atPath: dest.path) {
                        try FileManager.default.removeItem(at: dest)
                    }
                    try FileManager.default.copyItem(at: url, to: dest)
                    continuation.resume(returning: dest)
                } catch {
                    continuation.resume(returning: nil)
                }
            }
        }
    }

    private func loadURL(provider: NSItemProvider, typeId: String) async -> URL? {
        await withCheckedContinuation { continuation in
            provider.loadItem(forTypeIdentifier: typeId, options: nil) { item, _ in
                if let url = item as? URL {
                    continuation.resume(returning: url)
                } else if let str = item as? String, let url = URL(string: str) {
                    continuation.resume(returning: url)
                } else {
                    continuation.resume(returning: nil)
                }
            }
        }
    }

    private func loadText(provider: NSItemProvider) async -> String? {
        await withCheckedContinuation { continuation in
            provider.loadItem(forTypeIdentifier: UTType.plainText.identifier, options: nil) { item, _ in
                continuation.resume(returning: item as? String)
            }
        }
    }
}

private struct ShareSheetContentView: View {
    @ObservedObject var model: ShareSheetViewModel

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                ZStack {
                    Circle()
                        .stroke(Color.secondary.opacity(0.2), lineWidth: 5)
                        .frame(width: 92, height: 92)
                    Circle()
                        .trim(from: 0, to: model.didFinish ? 1 : model.progress)
                        .stroke(model.didFinish ? Color.green : Color.accentColor, style: StrokeStyle(lineWidth: 5, lineCap: .round))
                        .frame(width: 92, height: 92)
                        .rotationEffect(.degrees(-90))
                        .animation(.easeOut(duration: 0.2), value: model.progress)
                    Image(systemName: model.didFinish ? "checkmark" : "desktopcomputer")
                        .font(.system(size: 32, weight: .semibold))
                        .foregroundColor(model.didFinish ? .green : .accentColor)
                }
                .padding(.top, 12)

                VStack(spacing: 4) {
                    Text(model.pairedPC?.pcName ?? "No PC Paired")
                        .font(.title3.weight(.semibold))
                    Text(model.errorText ?? model.statusText)
                        .font(.footnote)
                        .foregroundColor(model.errorText != nil ? .red : .secondary)
                        .multilineTextAlignment(.center)
                }
                .padding(.horizontal)

                if !model.items.isEmpty {
                    List(model.items) { item in
                        Label(item.label, systemImage: item.icon)
                            .font(.subheadline)
                            .lineLimit(1)
                    }
                    .listStyle(.insetGrouped)
                    .frame(maxHeight: 190)
                }

                Button {
                    model.sendAll()
                } label: {
                    Text(model.isSending ? "Sending…" : model.didFinish ? "Sent!" : "Send \(model.items.count) Item\(model.items.count == 1 ? "" : "s")")
                        .font(.body.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(model.pairedPC != nil && !model.didFinish ? Color.accentColor : Color.gray.opacity(0.4), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .foregroundColor(.white)
                }
                .disabled(model.pairedPC == nil || model.isSending || model.didFinish || model.items.isEmpty)
                .padding(.horizontal, 20)

                Spacer()
            }
            .navigationTitle("Continuum Share")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { model.cancel() }
                }
            }
        }
    }
}
