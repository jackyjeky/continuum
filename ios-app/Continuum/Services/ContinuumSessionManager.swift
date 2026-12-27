import Combine
import Foundation
import Photos
import SwiftUI
import UIKit

@MainActor
public final class ContinuumSessionManager: ObservableObject {
    @Published public var pairedPC: PairedPC?
    @Published public var isConnected: Bool = false
    @Published public var rttMs: Int?
    @Published public var mediaServerActive: Bool = false
    @Published public var mediaPort: Int?
    @Published public var photoPermission: PHAuthorizationStatus = .notDetermined

    @Published public var transfers: [TransferItem] = []
    @Published public var pendingOffer: TransferItem?
    @Published public var lastClipboard: ClipboardPayload?
    @Published public var chatMessages: [ChatMessage] = []
    @Published public var statusBanner: String?

    @Published public var autoAcceptTransfers: Bool {
        didSet { SharedStore.shared.autoAcceptTransfers = autoAcceptTransfers }
    }
    @Published public var keepAwakeForeground: Bool {
        didSet {
            SharedStore.shared.keepAwakeForeground = keepAwakeForeground
            updateIdleTimer()
        }
    }
    @Published public var trackpadSensitivity: Double {
        didSet { SharedStore.shared.trackpadSensitivity = trackpadSensitivity }
    }
    @Published public var naturalScroll: Bool {
        didSet { SharedStore.shared.naturalScroll = naturalScroll }
    }

    public let browser = BonjourBrowser()

    private let mediaServer = LocalMediaHTTPServer()
    private var webSocketTask: URLSessionWebSocketTask?
    private var wsSession: URLSession?
    private var heartbeatTask: Task<Void, Never>?
    private var isInForeground = true

    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public init() {
        self.pairedPC = SharedStore.shared.pairedPC
        self.autoAcceptTransfers = SharedStore.shared.autoAcceptTransfers
        self.keepAwakeForeground = SharedStore.shared.keepAwakeForeground
        self.trackpadSensitivity = SharedStore.shared.trackpadSensitivity
        self.naturalScroll = SharedStore.shared.naturalScroll
        self.chatMessages = SharedStore.shared.loadChatMessages()
        self.photoPermission = PhotoLibraryService.shared.authorizationStatus()

        UIDevice.current.isBatteryMonitoringEnabled = true
        SharedStore.shared.deviceDisplayName = UIDevice.current.name
        browser.start()
        if pairedPC != nil {
            connect()
        }
    }

    public func handleScenePhase(_ phase: ScenePhase) {
        switch phase {
        case .active:
            isInForeground = true
            browser.start()
            photoPermission = PhotoLibraryService.shared.authorizationStatus()
            startMediaServerAndSync()
            if pairedPC != nil && !isConnected {
                connect()
            }
            updateIdleTimer()
        case .background:
            isInForeground = false
            mediaServer.stop()
            mediaServerActive = false
            mediaPort = nil
            sendStatusUpdate()
            UIApplication.shared.isIdleTimerDisabled = false
        case .inactive:
            break
        @unknown default:
            break
        }
    }

    private func updateIdleTimer() {
        let hasActiveTransfer = transfers.contains(where: { $0.status == .inProgress })
        UIApplication.shared.isIdleTimerDisabled = isInForeground && (keepAwakeForeground || hasActiveTransfer)
    }

    public func requestPhotoAccess() async {
        photoPermission = await PhotoLibraryService.shared.requestAuthorization()
        if photoPermission == .authorized || photoPermission == .limited {
            startMediaServerAndSync()
        }
    }

    public func pair(host: String, port: Int, pin: String) async throws {
        let device = UIDevice.current
        let pc = try await ContinuumHTTPClient.shared.verifyPairing(
            host: host,
            port: port,
            pin: pin,
            deviceId: SharedStore.shared.deviceID,
            deviceName: device.name,
            deviceModel: device.model,
            iosVersion: device.systemVersion
        )
        SharedStore.shared.pairedPC = pc
        self.pairedPC = pc
        showBanner("Paired with \(pc.pcName)")
        connect()
    }

    public func unpair() {
        disconnect()
        SharedStore.shared.pairedPC = nil
        pairedPC = nil
        pendingOffer = nil
        showBanner("Unpaired from PC")
    }

    public func connect() {
        disconnect()
        guard let pc = pairedPC, let wsURL = pc.webSocketURL else { return }

        let config = URLSessionConfiguration.default
        let session = URLSession(configuration: config)
        self.wsSession = session
        let task = session.webSocketTask(with: wsURL)
        self.webSocketTask = task
        task.resume()

        isConnected = true
        startMediaServerAndSync()
        sendDeviceHello()
        receiveLoop(task: task)
        startHeartbeat()
    }

    public func disconnect() {
        heartbeatTask?.cancel()
        heartbeatTask = nil
        webSocketTask?.cancel(with: .normalClosure, reason: nil)
        webSocketTask = nil
        wsSession?.invalidateAndCancel()
        wsSession = nil
        isConnected = false
        rttMs = nil
    }

    private func startMediaServerAndSync() {
        let authorized = photoPermission == .authorized || photoPermission == .limited
        guard isInForeground && pairedPC != nil && authorized else { return }
        mediaServer.start { [weak self] boundPort in
            Task { @MainActor in
                self?.mediaPort = boundPort
                self?.mediaServerActive = boundPort != nil
                self?.sendStatusUpdate()
            }
        }
    }

    private func batteryInfo() -> (Int, String) {
        let lvl = UIDevice.current.batteryLevel
        let pct = lvl >= 0 ? Int((lvl * 100).rounded()) : -1
        let state: String
        switch UIDevice.current.batteryState {
        case .charging: state = "charging"
        case .full: state = "full"
        case .unplugged: state = "unplugged"
        default: state = "unknown"
        }
        return (pct, state)
    }

    private func sendDeviceHello() {
        let (bat, batState) = batteryInfo()
        let d = UIDevice.current
        sendWS(
            .deviceHello(
                deviceId: SharedStore.shared.deviceID,
                deviceName: d.name,
                deviceModel: d.model,
                iosVersion: d.systemVersion,
                batteryLevel: bat,
                batteryState: batState,
                mediaPort: mediaPort,
                mediaServerActive: mediaServerActive
            )
        )
    }

    public func sendStatusUpdate() {
        let (bat, batState) = batteryInfo()
        sendWS(
            .deviceStatus(
                batteryLevel: bat,
                batteryState: batState,
                mediaPort: mediaPort,
                mediaServerActive: mediaServerActive
            )
        )
    }

    private func startHeartbeat() {
        heartbeatTask?.cancel()
        heartbeatTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                guard let self, self.isConnected else { break }
                self.sendWS(.ping())
                self.sendStatusUpdate()
            }
        }
    }

    private func receiveLoop(task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            guard let self else { return }
            Task { @MainActor in
                switch result {
                case .success(let message):
                    if case let .string(text) = message,
                       let data = text.data(using: .utf8),
                       let decoded = try? self.decoder.decode(WSMessage.self, from: data) {
                        self.handleIncoming(decoded)
                    }
                    if self.webSocketTask === task {
                        self.receiveLoop(task: task)
                    }
                case .failure:
                    if self.webSocketTask === task {
                        self.isConnected = false
                        self.rttMs = nil
                    }
                }
            }
        }
    }

    private func handleIncoming(_ msg: WSMessage) {
        switch msg.type {
        case "ping":
            if let ts = msg.timestamp {
                sendWS(.pong(timestamp: ts))
            }
        case "pong":
            if let ts = msg.timestamp {
                let now = UInt64(Date().timeIntervalSince1970 * 1000)
                rttMs = Int(now >= ts ? now - ts : 0)
            }
        case "clipboardSync":
            let payload = ClipboardPayload(
                kind: msg.kind ?? "text",
                text: msg.text,
                imageBase64: msg.imageBase64,
                mimeType: msg.mimeType,
                sourceDevice: msg.source,
                timestamp: msg.timestamp
            )
            lastClipboard = payload
            applyClipboardToPasteboard(payload)
            showBanner("Clipboard received from \(msg.source ?? "PC")")
        case "openUrl":
            if let raw = msg.url,
               let url = URL(string: raw),
               let scheme = url.scheme?.lowercased(),
               scheme == "http" || scheme == "https" {
                UIApplication.shared.open(url)
                showBanner("Opened link from PC")
            }
        case "transferOffer":
            guard let tid = msg.transferId,
                  let name = msg.fileName,
                  let dlPath = msg.downloadPath else { return }
            let item = TransferItem(
                id: tid,
                fileName: name,
                mimeType: msg.mimeType ?? "application/octet-stream",
                direction: .download,
                totalBytes: msg.sizeBytes ?? 0,
                status: .queued,
                isFolderArchive: msg.isFolderArchive ?? false,
                downloadPath: dlPath
            )
            transfers.insert(item, at: 0)
            if autoAcceptTransfers {
                acceptOffer(item)
            } else {
                pendingOffer = item
            }
        case "chatMessage":
            guard var incoming = msg.message else { return }
            incoming.delivered = true
            mergeChatMessage(incoming)
            sendWS(.chatAck(messageId: incoming.id))
            showBanner("Message from \(incoming.senderName)")
        case "chatHistorySync":
            guard let list = msg.messages else { return }
            for item in list {
                mergeChatMessage(item, save: false)
            }
            SharedStore.shared.saveChatMessages(chatMessages)
        case "chatAck":
            guard let id = msg.messageId else { return }
            if let idx = chatMessages.firstIndex(where: { $0.id == id }) {
                chatMessages[idx].delivered = true
                SharedStore.shared.saveChatMessages(chatMessages)
            }
        default:
            break
        }
    }

    private func mergeChatMessage(_ msg: ChatMessage, save: Bool = true) {
        if let idx = chatMessages.firstIndex(where: { $0.id == msg.id }) {
            chatMessages[idx].delivered = chatMessages[idx].delivered || msg.delivered
            if chatMessages[idx].attachment == nil {
                chatMessages[idx].attachment = msg.attachment
            }
        } else {
            chatMessages.append(msg)
            chatMessages.sort(by: { $0.timestamp < $1.timestamp })
            if chatMessages.count > 200 {
                chatMessages.removeFirst(chatMessages.count - 200)
            }
        }
        if save {
            SharedStore.shared.saveChatMessages(chatMessages)
        }
    }

    public func sendChatMessage(
        text: String,
        attachmentURL: URL? = nil,
        fileName: String? = nil,
        mimeType: String = "application/octet-stream"
    ) async {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || attachmentURL != nil else { return }
        guard let pc = pairedPC else {
            showBanner("Pair with a Windows PC first")
            return
        }

        var attachment: ChatAttachment?
        if let fileURL = attachmentURL, let name = fileName {
            let transferId = UUID().uuidString
            let size = ((try? FileManager.default.attributesOfItem(atPath: fileURL.path)[.size]) as? NSNumber)?.int64Value ?? 0
            let thumbB64 = makeThumbnailBase64(from: fileURL, mimeType: mimeType)
            do {
                _ = try await ContinuumHTTPClient.shared.uploadFile(
                    fileURL: fileURL,
                    fileName: name,
                    mimeType: mimeType,
                    transferId: transferId,
                    to: pc
                )
                attachment = ChatAttachment(
                    transferId: transferId,
                    fileName: name,
                    mimeType: mimeType,
                    sizeBytes: size,
                    downloadPath: nil,
                    localPath: fileURL.path,
                    thumbnailBase64: thumbB64
                )
            } catch {
                showBanner("Attachment upload failed")
                return
            }
        }

        let msg = ChatMessage(
            sender: "mobile",
            senderName: UIDevice.current.name,
            text: trimmed,
            delivered: false,
            attachment: attachment
        )
        mergeChatMessage(msg)

        if isConnected {
            sendWS(.chatMessage(msg))
        } else {
            do {
                try await ContinuumHTTPClient.shared.postChatMessage(msg, to: pc)
                if let idx = chatMessages.firstIndex(where: { $0.id == msg.id }) {
                    chatMessages[idx].delivered = true
                    SharedStore.shared.saveChatMessages(chatMessages)
                }
            } catch {
                showBanner("Saved locally — will sync on reconnect")
            }
        }
    }

    public func downloadChatAttachment(_ attachment: ChatAttachment) async -> URL? {
        guard let pc = pairedPC, let path = attachment.downloadPath else { return nil }
        do {
            let saved = try await ContinuumHTTPClient.shared.downloadTransfer(
                downloadPath: path,
                fileName: attachment.fileName,
                from: pc
            )
            showBanner("Saved \(attachment.fileName)")
            return saved
        } catch {
            showBanner("Download failed")
            return nil
        }
    }

    public func clearChatHistory() {
        chatMessages.removeAll()
        SharedStore.shared.saveChatMessages([])
    }

    private func makeThumbnailBase64(from fileURL: URL, mimeType: String) -> String? {
        guard mimeType.hasPrefix("image/"),
              let image = UIImage(contentsOfFile: fileURL.path) else { return nil }
        let maxEdge: CGFloat = 320
        let scale = min(1.0, maxEdge / max(image.size.width, image.size.height))
        let target = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        let renderer = UIGraphicsImageRenderer(size: target)
        let resized = renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: target))
        }
        return resized.jpegData(compressionQuality: 0.72)?.base64EncodedString()
    }

    public func sendWS(_ message: WSMessage) {
        guard let task = webSocketTask,
              let data = try? encoder.encode(message),
              let str = String(data: data, encoding: .utf8) else {
            return
        }
        task.send(.string(str)) { _ in }
    }

    // MARK: - Clipboard & URL Handoff

    public func pushCurrentClipboard() async {
        guard let pc = pairedPC else {
            showBanner("Pair with a Windows PC first")
            return
        }
        let pb = UIPasteboard.general
        let payload: ClipboardPayload
        if let str = pb.string, !str.isEmpty {
            payload = ClipboardPayload(
                kind: "text",
                text: str,
                mimeType: "text/plain",
                sourceDevice: UIDevice.current.name,
                timestamp: UInt64(Date().timeIntervalSince1970 * 1000)
            )
        } else if let img = pb.image, let png = img.pngData() {
            payload = ClipboardPayload(
                kind: "image",
                imageBase64: png.base64EncodedString(),
                mimeType: "image/png",
                sourceDevice: UIDevice.current.name,
                timestamp: UInt64(Date().timeIntervalSince1970 * 1000)
            )
        } else {
            showBanner("Clipboard is empty")
            return
        }

        lastClipboard = payload
        if isConnected {
            sendWS(.clipboardSync(payload, source: UIDevice.current.name))
            showBanner("Sent clipboard to \(pc.pcName)")
        } else {
            do {
                try await ContinuumHTTPClient.shared.pushClipboard(payload, to: pc)
                showBanner("Sent clipboard to \(pc.pcName)")
            } catch {
                showBanner("Failed: \(error.localizedDescription)")
            }
        }
    }

    public func pullPCClipboard() async {
        guard let pc = pairedPC else { return }
        do {
            let payload = try await ContinuumHTTPClient.shared.fetchClipboard(from: pc)
            lastClipboard = payload
            applyClipboardToPasteboard(payload)
            showBanner("Copied from \(pc.pcName)")
        } catch {
            showBanner("Could not read PC clipboard")
        }
    }

    private func applyClipboardToPasteboard(_ payload: ClipboardPayload) {
        if payload.kind == "image",
           let b64 = payload.imageBase64,
           let data = Data(base64Encoded: b64),
           let img = UIImage(data: data) {
            UIPasteboard.general.image = img
        } else if let text = payload.text {
            UIPasteboard.general.string = text
        }
    }

    public func sendURLToPC(_ raw: String) async {
        guard let pc = pairedPC else {
            showBanner("Pair with a Windows PC first")
            return
        }
        let candidate = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalized = candidate.lowercased().hasPrefix("http://") || candidate.lowercased().hasPrefix("https://")
            ? candidate
            : "https://\(candidate)"
        guard let url = URL(string: normalized) else {
            showBanner("Invalid URL")
            return
        }
        do {
            try await ContinuumHTTPClient.shared.openURLOnWindows(url, to: pc)
            showBanner("Opened URL on \(pc.pcName)")
        } catch {
            showBanner("Handoff failed: \(error.localizedDescription)")
        }
    }

    // MARK: - Transfers

    public func sendFileToPC(fileURL: URL, fileName: String, mimeType: String = "application/octet-stream") {
        guard let pc = pairedPC else {
            showBanner("Pair with a Windows PC first")
            return
        }
        let transferId = UUID().uuidString
        let size = ((try? FileManager.default.attributesOfItem(atPath: fileURL.path)[.size]) as? NSNumber)?.int64Value ?? 0
        let item = TransferItem(
            id: transferId,
            fileName: fileName,
            mimeType: mimeType,
            direction: .upload,
            totalBytes: size,
            status: .inProgress,
            localURL: fileURL
        )
        transfers.insert(item, at: 0)
        updateIdleTimer()

        Task {
            do {
                _ = try await ContinuumHTTPClient.shared.uploadFile(
                    fileURL: fileURL,
                    fileName: fileName,
                    mimeType: mimeType,
                    transferId: transferId,
                    to: pc
                ) { [weak self] done, total, speed in
                    Task { @MainActor in
                        self?.updateTransfer(id: transferId) { t in
                            t.bytesTransferred = done
                            t.totalBytes = max(total, done)
                            t.speedBytesPerSec = speed
                            t.status = .inProgress
                        }
                    }
                }
                updateTransfer(id: transferId) { t in
                    t.bytesTransferred = t.totalBytes
                    t.status = .completed
                }
                showBanner("Sent \(fileName)")
            } catch {
                updateTransfer(id: transferId) { t in
                    t.status = .failed
                    t.error = error.localizedDescription
                }
                showBanner("Upload failed: \(fileName)")
            }
            updateIdleTimer()
        }
    }

    public func acceptOffer(_ offer: TransferItem) {
        if pendingOffer?.id == offer.id { pendingOffer = nil }
        guard let pc = pairedPC, let dlPath = offer.downloadPath else { return }
        updateTransfer(id: offer.id) { $0.status = .inProgress }
        updateIdleTimer()

        Task {
            do {
                let savedURL = try await ContinuumHTTPClient.shared.downloadTransfer(
                    downloadPath: dlPath,
                    fileName: offer.fileName,
                    from: pc
                ) { [weak self] done, total, speed in
                    Task { @MainActor in
                        self?.updateTransfer(id: offer.id) { t in
                            t.bytesTransferred = done
                            t.totalBytes = max(total, done)
                            t.speedBytesPerSec = speed
                        }
                    }
                }
                updateTransfer(id: offer.id) { t in
                    t.bytesTransferred = t.totalBytes
                    t.status = .completed
                    t.localURL = savedURL
                }
                showBanner("Saved \(offer.fileName)")
            } catch {
                updateTransfer(id: offer.id) { t in
                    t.status = .failed
                    t.error = error.localizedDescription
                }
            }
            updateIdleTimer()
        }
    }

    public func declineOffer(_ offer: TransferItem) {
        if pendingOffer?.id == offer.id { pendingOffer = nil }
        updateTransfer(id: offer.id) { $0.status = .cancelled }
    }

    private func updateTransfer(id: String, mutate: (inout TransferItem) -> Void) {
        if let idx = transfers.firstIndex(where: { $0.id == id }) {
            mutate(&transfers[idx])
        }
    }

    public func showBanner(_ text: String) {
        statusBanner = text
        Task {
            try? await Task.sleep(nanoseconds: 2_800_000_000)
            if statusBanner == text {
                statusBanner = nil
            }
        }
    }

    // MARK: - Remote Actions

    public func triggerMediaOrPower(_ command: String, isPower: Bool = false) {
        if isConnected {
            sendWS(isPower ? .remotePower(command) : .remoteMedia(command))
        } else if let pc = pairedPC {
            Task {
                try? await ContinuumHTTPClient.shared.sendRemoteAction(command, to: pc)
            }
        }
    }
}
