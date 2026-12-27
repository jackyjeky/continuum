import CryptoKit
import Foundation

public enum ContinuumHTTPError: LocalizedError {
    case invalidURL
    case serverError(Int, String)
    case missingData

    public var errorDescription: String? {
        switch self {
        case .invalidURL:
            return "Invalid PC address."
        case .serverError(let code, let msg):
            return msg.isEmpty ? "Server returned HTTP \(code)." : msg
        case .missingData:
            return "Empty response from PC."
        }
    }
}

public final class ContinuumHTTPClient: Sendable {
    public static let shared = ContinuumHTTPClient()

    private let session: URLSession
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public init() {
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 30
        cfg.timeoutIntervalForResource = 600
        cfg.waitsForConnectivity = false
        self.session = URLSession(configuration: cfg)
    }

    public func fetchInfo(host: String, port: Int) async throws -> ServerInfoResponse {
        guard let url = URL(string: "http://\(host):\(port)/api/v1/info") else {
            throw ContinuumHTTPError.invalidURL
        }
        let (data, resp) = try await session.data(from: url)
        try ensureOK(resp, data: data)
        return try decoder.decode(ServerInfoResponse.self, from: data)
    }

    public func verifyPairing(
        host: String,
        port: Int,
        pin: String,
        deviceId: String,
        deviceName: String,
        deviceModel: String,
        iosVersion: String
    ) async throws -> PairedPC {
        guard let url = URL(string: "http://\(host):\(port)/api/v1/pair/verify") else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let body = PairVerifyRequest(
            pin: pin,
            deviceId: deviceId,
            deviceName: deviceName,
            deviceModel: deviceModel,
            iosVersion: iosVersion
        )
        req.httpBody = try encoder.encode(body)

        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
        let decoded = try decoder.decode(PairVerifyResponse.self, from: data)
        return PairedPC(
            pcId: decoded.pcId,
            pcName: decoded.pcName,
            host: host,
            port: port,
            token: decoded.token
        )
    }

    /// Uploads small files single-shot or large files in resumable 4 MiB chunks with live progress callbacks.
    public func uploadFile(
        fileURL: URL,
        fileName: String,
        mimeType: String,
        transferId: String = UUID().uuidString,
        to pc: PairedPC,
        onProgress: (@Sendable (Int64, Int64, Double) -> Void)? = nil
    ) async throws -> UploadCompleteResponse {
        let accessed = fileURL.startAccessingSecurityScopedResource()
        defer { if accessed { fileURL.stopAccessingSecurityScopedResource() } }

        let attrs = try FileManager.default.attributesOfItem(atPath: fileURL.path)
        let fileSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0

        if fileSize <= Int64(ContinuumProtocol.chunkSizeBytes) {
            return try await uploadSingleShot(
                fileURL: fileURL,
                fileName: fileName,
                mimeType: mimeType,
                fileSize: fileSize,
                transferId: transferId,
                to: pc,
                onProgress: onProgress
            )
        } else {
            return try await uploadChunked(
                fileURL: fileURL,
                fileName: fileName,
                mimeType: mimeType,
                fileSize: fileSize,
                transferId: transferId,
                to: pc,
                onProgress: onProgress
            )
        }
    }

    private func uploadSingleShot(
        fileURL: URL,
        fileName: String,
        mimeType: String,
        fileSize: Int64,
        transferId: String,
        to pc: PairedPC,
        onProgress: (@Sendable (Int64, Int64, Double) -> Void)?
    ) async throws -> UploadCompleteResponse {
        guard let url = pc.baseURL?.appendingPathComponent("api/v1/transfers/upload") else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        req.setValue(transferId, forHTTPHeaderField: "X-Transfer-Id")
        let encodedName = fileName.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? fileName
        req.setValue(encodedName, forHTTPHeaderField: "X-File-Name")
        req.setValue("\(fileSize)", forHTTPHeaderField: "X-File-Size")
        req.setValue(mimeType, forHTTPHeaderField: "X-Mime-Type")
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")

        let started = Date()
        let (data, resp) = try await session.upload(for: req, fromFile: fileURL)
        try ensureOK(resp, data: data)
        let elapsed = max(0.001, Date().timeIntervalSince(started))
        onProgress?(fileSize, fileSize, Double(fileSize) / elapsed)
        return try decoder.decode(UploadCompleteResponse.self, from: data)
    }

    private func uploadChunked(
        fileURL: URL,
        fileName: String,
        mimeType: String,
        fileSize: Int64,
        transferId: String,
        to pc: PairedPC,
        onProgress: (@Sendable (Int64, Int64, Double) -> Void)?
    ) async throws -> UploadCompleteResponse {
        let chunkSize = ContinuumProtocol.chunkSizeBytes
        let totalChunks = max(1, Int((fileSize + Int64(chunkSize) - 1) / Int64(chunkSize)))
        let digestHex = try sha256Hex(of: fileURL)

        guard let initURL = pc.baseURL?.appendingPathComponent("api/v1/transfers/upload/init") else {
            throw ContinuumHTTPError.invalidURL
        }
        var initReq = URLRequest(url: initURL)
        initReq.httpMethod = "POST"
        initReq.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        initReq.setValue("application/json", forHTTPHeaderField: "Content-Type")
        initReq.httpBody = try encoder.encode(
            UploadInitRequest(
                transferId: transferId,
                fileName: fileName,
                mimeType: mimeType,
                sizeBytes: fileSize,
                totalChunks: totalChunks,
                sha256: digestHex
            )
        )
        let (initData, initResp) = try await session.data(for: initReq)
        try ensureOK(initResp, data: initData)

        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }

        let started = Date()
        var uploaded: Int64 = 0

        for idx in 0..<totalChunks {
            let chunkData = handle.readData(ofLength: chunkSize)
            guard let chunkURL = pc.baseURL?.appendingPathComponent("api/v1/transfers/upload/\(transferId)/chunk/\(idx)") else {
                throw ContinuumHTTPError.invalidURL
            }
            var chunkReq = URLRequest(url: chunkURL)
            chunkReq.httpMethod = "PUT"
            chunkReq.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
            chunkReq.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
            let (cData, cResp) = try await session.upload(for: chunkReq, from: chunkData)
            try ensureOK(cResp, data: cData)

            uploaded += Int64(chunkData.count)
            let elapsed = max(0.001, Date().timeIntervalSince(started))
            onProgress?(uploaded, fileSize, Double(uploaded) / elapsed)
        }

        guard let doneURL = pc.baseURL?.appendingPathComponent("api/v1/transfers/upload/\(transferId)/complete") else {
            throw ContinuumHTTPError.invalidURL
        }
        var doneReq = URLRequest(url: doneURL)
        doneReq.httpMethod = "POST"
        doneReq.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        doneReq.setValue("application/json", forHTTPHeaderField: "Content-Type")
        doneReq.httpBody = try encoder.encode(UploadCompleteRequest(sha256: digestHex))
        let (doneData, doneResp) = try await session.data(for: doneReq)
        try ensureOK(doneResp, data: doneData)
        return try decoder.decode(UploadCompleteResponse.self, from: doneData)
    }

    public func downloadTransfer(
        downloadPath: String,
        fileName: String,
        from pc: PairedPC,
        onProgress: (@Sendable (Int64, Int64, Double) -> Void)? = nil
    ) async throws -> URL {
        let trimmed = downloadPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = pc.baseURL?.appendingPathComponent(trimmed) else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")

        let started = Date()
        let (tempURL, resp) = try await session.download(for: req)
        try ensureOK(resp, data: Data())

        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let inbox = docs.appendingPathComponent("ContinuumInbox", isDirectory: true)
        try? FileManager.default.createDirectory(at: inbox, withIntermediateDirectories: true)

        var dest = inbox.appendingPathComponent(fileName)
        if FileManager.default.fileExists(atPath: dest.path) {
            let stem = dest.deletingPathExtension().lastPathComponent
            let ext = dest.pathExtension
            let suffix = UUID().uuidString.prefix(6)
            dest = inbox.appendingPathComponent(ext.isEmpty ? "\(stem)-\(suffix)" : "\(stem)-\(suffix).\(ext)")
        }
        try FileManager.default.moveItem(at: tempURL, to: dest)

        let size = ((try? FileManager.default.attributesOfItem(atPath: dest.path)[.size]) as? NSNumber)?.int64Value ?? 0
        let elapsed = max(0.001, Date().timeIntervalSince(started))
        onProgress?(size, size, Double(size) / elapsed)
        return dest
    }

    public func pushClipboard(_ payload: ClipboardPayload, to pc: PairedPC) async throws {
        guard let url = pc.baseURL?.appendingPathComponent("api/v1/clipboard") else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try encoder.encode(payload)
        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
    }

    public func fetchClipboard(from pc: PairedPC) async throws -> ClipboardPayload {
        guard let url = pc.baseURL?.appendingPathComponent("api/v1/clipboard") else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
        return try decoder.decode(ClipboardPayload.self, from: data)
    }

    public func openURLOnWindows(_ targetURL: URL, to pc: PairedPC) async throws {
        guard let url = pc.baseURL?.appendingPathComponent("api/v1/handoff/url") else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try encoder.encode(HandoffUrlRequest(url: targetURL.absoluteString))
        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
    }

    public func sendRemoteAction(_ action: String, to pc: PairedPC) async throws {
        guard let url = pc.baseURL?.appendingPathComponent("api/v1/remote/action") else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try encoder.encode(RemoteActionRequest(action: action))
        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
    }

    public func fetchChatMessages(from pc: PairedPC) async throws -> [ChatMessage] {
        guard let url = pc.baseURL?.appendingPathComponent("api/v1/chat/messages") else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
        return try decoder.decode(ChatMessagesResponse.self, from: data).messages
    }

    public func postChatMessage(_ message: ChatMessage, to pc: PairedPC) async throws {
        guard let url = pc.baseURL?.appendingPathComponent("api/v1/chat/messages") else {
            throw ContinuumHTTPError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("Bearer \(pc.token)", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try encoder.encode(message)
        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
    }

    private func ensureOK(_ response: URLResponse, data: Data) throws {
        guard let http = response as? HTTPURLResponse else { return }
        guard (200...299).contains(http.statusCode) else {
            let errText = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String
                ?? String(data: data, encoding: .utf8)
                ?? ""
            throw ContinuumHTTPError.serverError(http.statusCode, errText)
        }
    }

    private func sha256Hex(of fileURL: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: fileURL)
        defer { try? handle.close() }
        var hasher = SHA256()
        while autoreleasepool(invoking: {
            let data = handle.readData(ofLength: 1024 * 1024)
            if data.isEmpty { return false }
            hasher.update(data: data)
            return true
        }) {}
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }
}
