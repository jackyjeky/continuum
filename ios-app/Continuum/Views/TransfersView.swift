import Photos
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct TransfersView: View {
    @EnvironmentObject private var session: ContinuumSessionManager
    @State private var selectedPhotos: [PhotosPickerItem] = []
    @State private var showDocumentPicker = false
    @State private var shareURL: URL?

    var body: some View {
        NavigationStack {
            List {
                Section("Send to Windows") {
                    PhotosPicker(
                        selection: $selectedPhotos,
                        maxSelectionCount: 20,
                        matching: .any(of: [.images, .videos])
                    ) {
                        Label("Send Photos & Videos", systemImage: "photo.on.rectangle.angled")
                            .font(.body.weight(.medium))
                            .foregroundColor(ContinuumTheme.systemBlue)
                    }
                    .onChange(of: selectedPhotos) { items in
                        Task {
                            for item in items {
                                if let data = try? await item.loadTransferable(type: Data.self) {
                                    let ext = item.supportedContentTypes.first?.preferredFilenameExtension ?? "jpg"
                                    let filename = "IMG_\(Int(Date().timeIntervalSince1970))_\(UUID().uuidString.prefix(4)).\(ext)"
                                    let tmp = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
                                    try? data.write(to: tmp)
                                    let mime = item.supportedContentTypes.first?.preferredMIMEType ?? "application/octet-stream"
                                    session.sendFileToPC(fileURL: tmp, fileName: filename, mimeType: mime)
                                }
                            }
                            selectedPhotos.removeAll()
                        }
                    }

                    Button {
                        showDocumentPicker = true
                    } label: {
                        Label("Send Files from Files App", systemImage: "folder.fill")
                            .font(.body.weight(.medium))
                            .foregroundColor(ContinuumTheme.systemBlue)
                    }
                }

                Section("Activity") {
                    if session.transfers.isEmpty {
                        VStack(spacing: 8) {
                            Image(systemName: "arrow.up.arrow.down.circle")
                                .font(.largeTitle)
                                .foregroundColor(.secondary.opacity(0.6))
                            Text("No Transfers Yet")
                                .font(.headline)
                            Text("Send media above or use the iOS Share Sheet from any app to send straight to Windows.")
                                .font(.caption)
                                .foregroundColor(.secondary)
                                .multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 20)
                    } else {
                        ForEach(session.transfers) { item in
                            TransferRow(item: item) { url in
                                shareURL = url
                            } onSavePhoto: { url in
                                saveToPhotos(url: url)
                            }
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Transfers")
            .sheet(isPresented: $showDocumentPicker) {
                DocumentPickerView { urls in
                    for url in urls {
                        let name = url.lastPathComponent
                        let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
                        session.sendFileToPC(fileURL: url, fileName: name, mimeType: mime)
                    }
                }
            }
            .sheet(item: Binding(
                get: { shareURL.map { IdentifiableURL(url: $0) } },
                set: { shareURL = $0?.url }
            )) { wrapped in
                ActivityShareView(url: wrapped.url)
            }
        }
    }

    private func saveToPhotos(url: URL) {
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { status in
            guard status == .authorized || status == .limited else { return }
            let ext = url.pathExtension.lowercased()
            let isVideo = ["mov", "mp4", "m4v"].contains(ext)
            PHPhotoLibrary.shared().performChanges({
                if isVideo {
                    PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url)
                } else {
                    PHAssetChangeRequest.creationRequestForAssetFromImage(atFileURL: url)
                }
            }) { success, _ in
                Task { @MainActor in
                    session.showBanner(success ? "Saved to Photos" : "Could not save to Photos")
                }
            }
        }
    }
}

private struct TransferRow: View {
    let item: TransferItem
    let onShare: (URL) -> Void
    let onSavePhoto: (URL) -> Void

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                Circle()
                    .stroke(Color.secondary.opacity(0.2), lineWidth: 3)
                Circle()
                    .trim(from: 0, to: item.status == .completed ? 1 : item.progress)
                    .stroke(
                        item.status == .completed ? ContinuumTheme.systemGreen :
                        item.status == .failed || item.status == .cancelled ? Color.red :
                        ContinuumTheme.systemBlue,
                        style: StrokeStyle(lineWidth: 3, lineCap: .round)
                    )
                    .rotationEffect(.degrees(-90))
                    .animation(.easeOut(duration: 0.18), value: item.progress)
                if item.status == .completed {
                    Image(systemName: "checkmark")
                        .font(.caption.weight(.bold))
                        .foregroundColor(ContinuumTheme.systemGreen)
                } else {
                    Image(systemName: item.direction == .upload ? "arrow.up" : "arrow.down")
                        .font(.caption2.weight(.bold))
                        .foregroundColor(ContinuumTheme.systemBlue)
                }
            }
            .frame(width: 36, height: 36)

            VStack(alignment: .leading, spacing: 2) {
                Text(item.fileName)
                    .font(.subheadline.weight(.medium))
                    .lineLimit(1)
                HStack(spacing: 6) {
                    Text(item.direction == .upload ? "iPhone → PC" : "PC → iPhone")
                    Text("·")
                    Text(ContinuumFormat.bytes(item.totalBytes))
                    if item.status == .inProgress && item.speedBytesPerSec > 0 {
                        Text("· \(ContinuumFormat.speed(item.speedBytesPerSec))")
                    }
                }
                .font(.caption.monospacedDigit())
                .foregroundColor(.secondary)
            }

            Spacer()

            if item.direction == .download, item.status == .completed, let url = item.localURL {
                Menu {
                    Button {
                        onShare(url)
                    } label: {
                        Label("Share / Save to Files", systemImage: "square.and.arrow.up")
                    }
                    if item.mimeType.hasPrefix("image/") || item.mimeType.hasPrefix("video/") {
                        Button {
                            onSavePhoto(url)
                        } label: {
                            Label("Save to Photos", systemImage: "photo.badge.plus")
                        }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                        .font(.title3)
                        .foregroundColor(ContinuumTheme.systemBlue)
                }
            }
        }
        .padding(.vertical, 3)
    }
}

private struct IdentifiableURL: Identifiable {
    let id = UUID()
    let url: URL
}

private struct DocumentPickerView: UIViewControllerRepresentable {
    let onPicked: ([URL]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onPicked: onPicked) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let vc = UIDocumentPickerViewController(forOpeningContentTypes: [.item], asCopy: false)
        vc.allowsMultipleSelection = true
        vc.delegate = context.coordinator
        return vc
    }

    func updateUIViewController(_ uiViewController: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onPicked: ([URL]) -> Void
        init(onPicked: @escaping ([URL]) -> Void) { self.onPicked = onPicked }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            onPicked(urls)
        }
    }
}

private struct ActivityShareView: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url], applicationActivities: nil)
    }
    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
