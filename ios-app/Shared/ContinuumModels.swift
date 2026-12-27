import Foundation

public enum ContinuumProtocol {
    public static let version = 1
    public static let serviceType = "_continuum._tcp"
    public static let defaultPort = 47474
    public static let chunkSizeBytes = 4 * 1024 * 1024 // 4 MiB
    public static let appGroupID = "group.com.continuum.shared"
}

// MARK: - Pairing & Discovery

public struct ServerInfoResponse: Codable, Sendable {
    public let pcId: String
    public let pcName: String
    public let protocolVersion: Int
    public let pairingActive: Bool
    public let os: String
}

public struct PairVerifyRequest: Codable, Sendable {
    public let pin: String
    public let deviceId: String
    public let deviceName: String
    public let deviceModel: String
    public let iosVersion: String

    public init(pin: String, deviceId: String, deviceName: String, deviceModel: String, iosVersion: String) {
        self.pin = pin
        self.deviceId = deviceId
        self.deviceName = deviceName
        self.deviceModel = deviceModel
        self.iosVersion = iosVersion
    }
}

public struct PairVerifyResponse: Codable, Sendable {
    public let token: String
    public let pcId: String
    public let pcName: String
    public let protocolVersion: Int
}

public struct PairedPC: Codable, Identifiable, Equatable, Sendable {
    public var id: String { pcId }
    public let pcId: String
    public var pcName: String
    public var host: String
    public var port: Int
    public let token: String
    public let pairedAt: Date

    public init(pcId: String, pcName: String, host: String, port: Int, token: String, pairedAt: Date = Date()) {
        self.pcId = pcId
        self.pcName = pcName
        self.host = host
        self.port = port
        self.token = token
        self.pairedAt = pairedAt
    }

    public var baseURL: URL? {
        URL(string: "http://\(host):\(port)")
    }

    public var webSocketURL: URL? {
        var components = URLComponents()
        components.scheme = "ws"
        components.host = host
        components.port = port
        components.path = "/api/v1/ws"
        components.queryItems = [URLQueryItem(name: "token", value: token)]
        return components.url
    }
}

public struct DiscoveredPC: Identifiable, Equatable, Sendable {
    public let id: String
    public let name: String
    public let host: String
    public let port: Int
    public let pcId: String?
    public let protocolVersion: Int

    public init(id: String, name: String, host: String, port: Int, pcId: String?, protocolVersion: Int = 1) {
        self.id = id
        self.name = name
        self.host = host
        self.port = port
        self.pcId = pcId
        self.protocolVersion = protocolVersion
    }
}

public struct PairingQRPayload: Equatable, Sendable {
    public let host: String
    public let port: Int
    public let pin: String
    public let name: String
    public let pcId: String?

    public static func parse(_ raw: String) -> PairingQRPayload? {
        guard let url = URL(string: raw.trimmingCharacters(in: .whitespacesAndNewlines)),
              url.scheme?.lowercased() == "continuum",
              url.host?.lowercased() == "pair",
              let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems else {
            return nil
        }
        let dict = Dictionary(items.compactMap { item in
            item.value.map { (item.name, $0) }
        }, uniquingKeysWith: { _, latest in latest })

        guard let host = dict["host"],
              let portStr = dict["port"],
              let port = Int(portStr),
              let pin = dict["pin"],
              pin.count == 6 else {
            return nil
        }
        let name = dict["name"] ?? "Windows PC"
        return PairingQRPayload(host: host, port: port, pin: pin, name: name, pcId: dict["id"])
    }
}

// MARK: - Transfers

public struct UploadInitRequest: Codable, Sendable {
    public let transferId: String
    public let fileName: String
    public let mimeType: String
    public let sizeBytes: Int64
    public let totalChunks: Int
    public let sha256: String?
}

public struct UploadInitResponse: Codable, Sendable {
    public let transferId: String
    public let chunkSizeBytes: Int
    public let receivedChunks: [Int]
}

public struct UploadChunkResponse: Codable, Sendable {
    public let transferId: String
    public let index: Int
    public let bytesReceived: Int64
}

public struct UploadCompleteRequest: Codable, Sendable {
    public let sha256: String?
}

public struct UploadCompleteResponse: Codable, Sendable {
    public let transferId: String
    public let savedFileName: String
    public let savedPath: String
    public let sizeBytes: Int64
}

public enum TransferDirection: String, Codable, Sendable {
    case upload
    case download
}

public enum TransferStatus: String, Codable, Sendable {
    case queued
    case inProgress
    case completed
    case failed
    case cancelled
}

public struct TransferItem: Identifiable, Equatable, Sendable {
    public let id: String
    public let fileName: String
    public let mimeType: String
    public let direction: TransferDirection
    public var totalBytes: Int64
    public var bytesTransferred: Int64
    public var speedBytesPerSec: Double
    public var status: TransferStatus
    public var isFolderArchive: Bool
    public var downloadPath: String?
    public var localURL: URL?
    public var error: String?
    public var createdAt: Date

    public var progress: Double {
        guard totalBytes > 0 else { return status == .completed ? 1.0 : 0.0 }
        return min(1.0, max(0.0, Double(bytesTransferred) / Double(totalBytes)))
    }

    public init(
        id: String,
        fileName: String,
        mimeType: String,
        direction: TransferDirection,
        totalBytes: Int64,
        bytesTransferred: Int64 = 0,
        speedBytesPerSec: Double = 0,
        status: TransferStatus = .queued,
        isFolderArchive: Bool = false,
        downloadPath: String? = nil,
        localURL: URL? = nil,
        error: String? = nil,
        createdAt: Date = Date()
    ) {
        self.id = id
        self.fileName = fileName
        self.mimeType = mimeType
        self.direction = direction
        self.totalBytes = totalBytes
        self.bytesTransferred = bytesTransferred
        self.speedBytesPerSec = speedBytesPerSec
        self.status = status
        self.isFolderArchive = isFolderArchive
        self.downloadPath = downloadPath
        self.localURL = localURL
        self.error = error
        self.createdAt = createdAt
    }
}

// MARK: - Clipboard, Handoff & Remote

public struct ClipboardPayload: Codable, Equatable, Sendable {
    public let kind: String // "text" | "image"
    public let text: String?
    public let imageBase64: String?
    public let mimeType: String?
    public let sourceDevice: String?
    public let timestamp: UInt64?

    public init(kind: String, text: String? = nil, imageBase64: String? = nil, mimeType: String? = nil, sourceDevice: String? = nil, timestamp: UInt64? = nil) {
        self.kind = kind
        self.text = text
        self.imageBase64 = imageBase64
        self.mimeType = mimeType
        self.sourceDevice = sourceDevice
        self.timestamp = timestamp
    }
}

public struct HandoffUrlRequest: Codable, Sendable {
    public let url: String
}

public struct RemoteActionRequest: Codable, Sendable {
    public let action: String
}

// MARK: - PhotoKit Media Server DTOs

public struct AlbumDTO: Codable, Identifiable, Sendable {
    public let id: String
    public let title: String
    public let count: Int
    public let coverAssetId: String?
    public let subtype: String
}

public struct AlbumsResponse: Codable, Sendable {
    public let albums: [AlbumDTO]
}

public struct PhotoAssetDTO: Codable, Identifiable, Sendable {
    public let id: String
    public let filename: String
    public let mediaType: String // "photo" | "video"
    public let width: Int
    public let height: Int
    public let duration: Double
    public let createdAt: String
    public let isFavorite: Bool
    public let hasLivePhoto: Bool
    public let fileSize: Int64
}

public struct AssetsPageResponse: Codable, Sendable {
    public let albumId: String
    public let total: Int
    public let offset: Int
    public let limit: Int
    public let assets: [PhotoAssetDTO]
}

// MARK: - Quick Chat

public struct ChatAttachment: Codable, Equatable, Sendable {
    public let transferId: String
    public let fileName: String
    public let mimeType: String
    public let sizeBytes: Int64
    public var downloadPath: String?
    public var localPath: String?
    public var thumbnailBase64: String?

    public init(
        transferId: String,
        fileName: String,
        mimeType: String,
        sizeBytes: Int64,
        downloadPath: String? = nil,
        localPath: String? = nil,
        thumbnailBase64: String? = nil
    ) {
        self.transferId = transferId
        self.fileName = fileName
        self.mimeType = mimeType
        self.sizeBytes = sizeBytes
        self.downloadPath = downloadPath
        self.localPath = localPath
        self.thumbnailBase64 = thumbnailBase64
    }
}

public struct ChatMessage: Codable, Identifiable, Equatable, Sendable {
    public let id: String
    public let sender: String // "pc" | "mobile"
    public let senderName: String
    public let text: String
    public let timestamp: UInt64
    public var delivered: Bool
    public var attachment: ChatAttachment?

    public init(
        id: String = UUID().uuidString,
        sender: String,
        senderName: String,
        text: String,
        timestamp: UInt64 = UInt64(Date().timeIntervalSince1970 * 1000),
        delivered: Bool = false,
        attachment: ChatAttachment? = nil
    ) {
        self.id = id
        self.sender = sender
        self.senderName = senderName
        self.text = text
        self.timestamp = timestamp
        self.delivered = delivered
        self.attachment = attachment
    }
}

public struct ChatMessagesResponse: Codable, Sendable {
    public let messages: [ChatMessage]
}

// MARK: - WebSocket Envelope

public struct WSMessage: Codable, Sendable {
    public let type: String
    public var timestamp: UInt64?

    // Device hello/status
    public var deviceId: String?
    public var deviceName: String?
    public var deviceModel: String?
    public var iosVersion: String?
    public var platform: String?
    public var batteryLevel: Int?
    public var batteryState: String?
    public var mediaPort: Int?
    public var mediaServerActive: Bool?

    // Clipboard
    public var kind: String?
    public var text: String?
    public var imageBase64: String?
    public var mimeType: String?
    public var source: String?

    // URL
    public var url: String?

    // Transfers
    public var transferId: String?
    public var fileName: String?
    public var sizeBytes: Int64?
    public var isFolderArchive: Bool?
    public var downloadPath: String?
    public var direction: String?
    public var bytesTransferred: Int64?
    public var totalBytes: Int64?
    public var speedBytesPerSec: Double?
    public var status: String?

    // Remote Input
    public var dx: Double?
    public var dy: Double?
    public var button: String?
    public var action: String?
    public var key: String?
    public var modifiers: [String]?
    public var command: String?

    // Quick Chat
    public var message: ChatMessage?
    public var messages: [ChatMessage]?
    public var messageId: String?
    public var deliveredAt: UInt64?

    public init(type: String) {
        self.type = type
    }

    public static func ping() -> WSMessage {
        var m = WSMessage(type: "ping")
        m.timestamp = UInt64(Date().timeIntervalSince1970 * 1000)
        return m
    }

    public static func pong(timestamp: UInt64) -> WSMessage {
        var m = WSMessage(type: "pong")
        m.timestamp = timestamp
        return m
    }

    public static func deviceHello(
        deviceId: String,
        deviceName: String,
        deviceModel: String,
        iosVersion: String,
        platform: String = "ios",
        batteryLevel: Int,
        batteryState: String,
        mediaPort: Int?,
        mediaServerActive: Bool
    ) -> WSMessage {
        var m = WSMessage(type: "deviceHello")
        m.deviceId = deviceId
        m.deviceName = deviceName
        m.deviceModel = deviceModel
        m.iosVersion = iosVersion
        m.platform = platform
        m.batteryLevel = batteryLevel
        m.batteryState = batteryState
        m.mediaPort = mediaPort
        m.mediaServerActive = mediaServerActive
        return m
    }

    public static func deviceStatus(
        batteryLevel: Int,
        batteryState: String,
        mediaPort: Int?,
        mediaServerActive: Bool
    ) -> WSMessage {
        var m = WSMessage(type: "deviceStatus")
        m.batteryLevel = batteryLevel
        m.batteryState = batteryState
        m.mediaPort = mediaPort
        m.mediaServerActive = mediaServerActive
        return m
    }

    public static func clipboardSync(_ payload: ClipboardPayload, source: String) -> WSMessage {
        var m = WSMessage(type: "clipboardSync")
        m.kind = payload.kind
        m.text = payload.text
        m.imageBase64 = payload.imageBase64
        m.mimeType = payload.mimeType
        m.timestamp = UInt64(Date().timeIntervalSince1970 * 1000)
        m.source = source
        return m
    }

    public static func openUrl(_ url: String) -> WSMessage {
        var m = WSMessage(type: "openUrl")
        m.url = url
        return m
    }

    public static func mouseMove(dx: Double, dy: Double) -> WSMessage {
        var m = WSMessage(type: "remoteMouseMove")
        m.dx = dx
        m.dy = dy
        return m
    }

    public static func mouseClick(button: String, action: String) -> WSMessage {
        var m = WSMessage(type: "remoteMouseClick")
        m.button = button
        m.action = action
        return m
    }

    public static func scroll(dx: Double, dy: Double) -> WSMessage {
        var m = WSMessage(type: "remoteScroll")
        m.dx = dx
        m.dy = dy
        return m
    }

    public static func chatMessage(_ message: ChatMessage) -> WSMessage {
        var m = WSMessage(type: "chatMessage")
        m.message = message
        return m
    }

    public static func chatAck(messageId: String) -> WSMessage {
        var m = WSMessage(type: "chatAck")
        m.messageId = messageId
        m.deliveredAt = UInt64(Date().timeIntervalSince1970 * 1000)
        return m
    }

    public static func remoteKey(key: String, modifiers: [String] = [], action: String = "click") -> WSMessage {
        var m = WSMessage(type: "remoteKey")
        m.key = key
        m.modifiers = modifiers
        m.action = action
        return m
    }

    public static func remoteText(_ text: String) -> WSMessage {
        var m = WSMessage(type: "remoteText")
        m.text = text
        return m
    }

    public static func remoteMedia(_ command: String) -> WSMessage {
        var m = WSMessage(type: "remoteMedia")
        m.command = command
        return m
    }

    public static func remotePower(_ command: String) -> WSMessage {
        var m = WSMessage(type: "remotePower")
        m.command = command
        return m
    }
}

public enum ContinuumFormat {
    public static func bytes(_ count: Int64) -> String {
        let formatter = ByteCountFormatter()
        formatter.allowedUnits = [.useBytes, .useKB, .useMB, .useGB]
        formatter.countStyle = .file
        return formatter.string(fromByteCount: max(0, count))
    }

    public static func speed(_ bytesPerSec: Double) -> String {
        guard bytesPerSec > 0 else { return "—" }
        return "\(bytes(Int64(bytesPerSec)))/s"
    }
}
