import Foundation
import Network

/// Lightweight HTTP/1.1 LAN media server running while Continuum is in the foreground on iPhone.
/// Exposes `/media/v1/*` protected by the paired PC's bearer token.
public final class LocalMediaHTTPServer {
    private var listener: NWListener?
    private let queue = DispatchQueue(label: "com.continuum.mediaserver", qos: .userInitiated)
    private let encoder = JSONEncoder()
    private let photoService = PhotoLibraryService.shared

    public private(set) var port: Int?
    public private(set) var isRunning: Bool = false

    public init() {}

    public func start(onReady: @escaping (Int?) -> Void) {
        stop()
        do {
            let params = NWParameters.tcp
            params.allowLocalEndpointReuse = true
            let listener = try NWListener(using: params, on: .any)
            self.listener = listener

            listener.stateUpdateHandler = { [weak self] state in
                switch state {
                case .ready:
                    let bound = listener.port.map { Int($0.rawValue) }
                    self?.port = bound
                    self?.isRunning = bound != nil
                    onReady(bound)
                case .failed, .cancelled:
                    self?.isRunning = false
                    self?.port = nil
                    onReady(nil)
                default:
                    break
                }
            }

            listener.newConnectionHandler = { [weak self] conn in
                self?.handleConnection(conn)
            }

            listener.start(queue: queue)
        } catch {
            isRunning = false
            port = nil
            onReady(nil)
        }
    }

    public func stop() {
        listener?.cancel()
        listener = nil
        port = nil
        isRunning = false
    }

    private func handleConnection(_ connection: NWConnection) {
        connection.start(queue: queue)
        readHTTPRequest(connection: connection, buffer: Data())
    }

    private func readHTTPRequest(connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 16384) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if error != nil {
                connection.cancel()
                return
            }
            var acc = buffer
            if let data { acc.append(data) }

            if let headerEnd = acc.range(of: Data("\r\n\r\n".utf8)) {
                let headData = acc[..<headerEnd.lowerBound]
                guard let headString = String(data: headData, encoding: .utf8) else {
                    self.sendError(connection, status: 400, message: "Bad Request")
                    return
                }
                self.dispatchRequest(connection: connection, rawHeaders: headString)
                return
            }

            if isComplete || acc.count > 65536 {
                connection.cancel()
                return
            }
            self.readHTTPRequest(connection: connection, buffer: acc)
        }
    }

    private func dispatchRequest(connection: NWConnection, rawHeaders: String) {
        let lines = rawHeaders.components(separatedBy: "\r\n")
        guard let requestLine = lines.first else {
            sendError(connection, status: 400, message: "Empty request")
            return
        }
        let parts = requestLine.split(separator: " ")
        guard parts.count >= 2 else {
            sendError(connection, status: 400, message: "Malformed request line")
            return
        }
        let method = String(parts[0])
        let target = String(parts[1])

        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            if let idx = line.firstIndex(of: ":") {
                let k = line[..<idx].trimmingCharacters(in: .whitespaces).lowercased()
                let v = line[line.index(after: idx)...].trimmingCharacters(in: .whitespaces)
                headers[k] = v
            }
        }

        guard method == "GET" else {
            sendError(connection, status: 405, message: "Method Not Allowed")
            return
        }

        // Authenticate against paired PC bearer token
        guard let expectedToken = SharedStore.shared.pairedPC?.token,
              let authHeader = headers["authorization"],
              authHeader.lowercased().hasPrefix("bearer ") else {
            sendError(connection, status: 401, message: "Unauthorized")
            return
        }
        let providedToken = String(authHeader.dropFirst(7)).trimmingCharacters(in: .whitespaces)
        guard providedToken == expectedToken else {
            sendError(connection, status: 401, message: "Invalid token")
            return
        }

        guard let comps = URLComponents(string: "http://localhost\(target)") else {
            sendError(connection, status: 400, message: "Invalid URL")
            return
        }
        let pathParts = comps.path.split(separator: "/").map { String($0).removingPercentEncoding ?? String($0) }
        let query = Dictionary(comps.queryItems?.compactMap { q in q.value.map { (q.name, $0) } } ?? [], uniquingKeysWith: { _, latest in latest })

        // GET /media/v1/albums
        if pathParts == ["media", "v1", "albums"] {
            let albums = photoService.listAlbums()
            sendJSON(connection, value: AlbumsResponse(albums: albums))
            return
        }

        // GET /media/v1/albums/{albumId}/assets?offset=0&limit=60
        if pathParts.count == 5,
           pathParts[0] == "media",
           pathParts[1] == "v1",
           pathParts[2] == "albums",
           pathParts[4] == "assets" {
            let albumId = pathParts[3]
            let offset = Int(query["offset"] ?? "0") ?? 0
            let limit = Int(query["limit"] ?? "60") ?? 60
            let page = photoService.fetchAssets(albumId: albumId, offset: offset, limit: limit)
            sendJSON(connection, value: page)
            return
        }

        // GET /media/v1/assets/{assetId}/thumbnail?size=360
        if pathParts.count == 5,
           pathParts[0] == "media",
           pathParts[1] == "v1",
           pathParts[2] == "assets",
           pathParts[4] == "thumbnail" {
            let assetId = pathParts[3]
            let size = CGFloat(Int(query["size"] ?? "360") ?? 360)
            Task {
                guard let jpeg = await self.photoService.renderThumbnailJPEG(assetId: assetId, targetSize: min(max(size, 64), 1280)) else {
                    self.sendError(connection, status: 404, message: "Thumbnail unavailable")
                    return
                }
                self.sendBinary(
                    connection,
                    data: jpeg,
                    contentType: "image/jpeg",
                    extraHeaders: ["Cache-Control": "private, max-age=300"]
                )
            }
            return
        }

        // GET /media/v1/assets/{assetId}/original?component=primary|pairedVideo
        if pathParts.count == 5,
           pathParts[0] == "media",
           pathParts[1] == "v1",
           pathParts[2] == "assets",
           pathParts[4] == "original" {
            let assetId = pathParts[3]
            let component = query["component"] == "pairedVideo" ? "pairedVideo" : "primary"
            guard let meta = photoService.resolveResource(assetId: assetId, component: component) else {
                sendError(connection, status: 404, message: "Asset resource not found")
                return
            }
            streamAssetResponse(connection, meta: meta)
            return
        }

        sendError(connection, status: 404, message: "Not Found")
    }

    private func streamAssetResponse(_ connection: NWConnection, meta: PhotoLibraryService.ResourceMeta) {
        let encodedName = meta.filename.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? meta.filename
        var headerLines = [
            "HTTP/1.1 200 OK",
            "Content-Type: \(meta.mimeType)",
            "X-Continuum-Filename: \(encodedName)",
            "Connection: close",
        ]
        if meta.fileSize > 0 {
            headerLines.append("Content-Length: \(meta.fileSize)")
        }
        let headerBlock = (headerLines.joined(separator: "\r\n") + "\r\n\r\n").data(using: .utf8)!

        connection.send(content: headerBlock, completion: .contentProcessed { [weak self] err in
            guard let self, err == nil else {
                connection.cancel()
                return
            }
            self.photoService.streamResource(
                meta,
                onChunk: { chunk in
                    connection.send(content: chunk, completion: .contentProcessed { _ in })
                },
                onComplete: { _ in
                    connection.send(content: nil, isComplete: true, completion: .contentProcessed { _ in
                        connection.cancel()
                    })
                }
            )
        })
    }

    private func sendJSON<T: Encodable>(_ connection: NWConnection, value: T) {
        guard let data = try? encoder.encode(value) else {
            sendError(connection, status: 500, message: "Encoding failure")
            return
        }
        sendBinary(connection, data: data, contentType: "application/json; charset=utf-8")
    }

    private func sendBinary(
        _ connection: NWConnection,
        data: Data,
        contentType: String,
        extraHeaders: [String: String] = [:]
    ) {
        var lines = [
            "HTTP/1.1 200 OK",
            "Content-Type: \(contentType)",
            "Content-Length: \(data.count)",
            "Connection: close",
        ]
        for (k, v) in extraHeaders {
            lines.append("\(k): \(v)")
        }
        let headerData = (lines.joined(separator: "\r\n") + "\r\n\r\n").data(using: .utf8)!
        var packet = headerData
        packet.append(data)
        connection.send(content: packet, isComplete: true, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    private func sendError(_ connection: NWConnection, status: Int, message: String) {
        let reason: String
        switch status {
        case 400: reason = "Bad Request"
        case 401: reason = "Unauthorized"
        case 404: reason = "Not Found"
        case 405: reason = "Method Not Allowed"
        default: reason = "Internal Server Error"
        }
        let body = "{\"error\":\"\(message)\"}".data(using: .utf8)!
        let header = "HTTP/1.1 \(status) \(reason)\r\nContent-Type: application/json\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n".data(using: .utf8)!
        var packet = header
        packet.append(body)
        connection.send(content: packet, isComplete: true, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }
}
