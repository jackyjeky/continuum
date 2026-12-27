package com.continuum.android.protocol

import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

object ContinuumProtocol {
    const val VERSION = 1
    const val SERVICE_TYPE = "_continuum._tcp."
    const val DEFAULT_PORT = 47474
    const val CHUNK_SIZE_BYTES = 4 * 1024 * 1024 // 4 MiB

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}

@Serializable
data class ServerInfoResponse(
    val pcId: String,
    val pcName: String,
    val protocolVersion: Int = 1,
    val pairingActive: Boolean = true,
    val os: String = "windows"
)

@Serializable
data class PairVerifyRequest(
    val pin: String,
    val deviceId: String,
    val deviceName: String,
    val deviceModel: String,
    val iosVersion: String,
    val platform: String = "android"
)

@Serializable
data class PairVerifyResponse(
    val token: String,
    val pcId: String,
    val pcName: String,
    val protocolVersion: Int = 1
)

@Serializable
data class PairedPC(
    val pcId: String,
    val pcName: String,
    val host: String,
    val port: Int,
    val token: String,
    val pairedAtMs: Long = System.currentTimeMillis()
) {
    val baseUrl: String get() = "http://$host:$port"
    val wsUrl: String get() = "ws://$host:$port/api/v1/ws?token=${Uri.encode(token)}"
}

data class DiscoveredPC(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val pcId: String? = null,
    val protocolVersion: Int = 1
)

data class PairingQRPayload(
    val host: String,
    val port: Int,
    val pin: String,
    val name: String,
    val pcId: String?
) {
    companion object {
        /** Parses `continuum://pair?host=...&port=...&pin=...&name=...&id=...` without Android framework dependency for unit testing. */
        fun parse(raw: String): PairingQRPayload? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("continuum://pair?", ignoreCase = true)) return null
            val query = trimmed.substringAfter("?", "")
            if (query.isEmpty()) return null
            val params = query.split("&").mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val k = pair.substring(0, idx)
                val v = java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                k to v
            }.toMap()
            val host = params["host"]?.takeIf { it.isNotBlank() } ?: return null
            val port = params["port"]?.toIntOrNull() ?: return null
            val pin = params["pin"]?.takeIf { it.length == 6 && it.all(Char::isDigit) } ?: return null
            val name = params["name"]?.takeIf { it.isNotBlank() } ?: "Windows PC"
            return PairingQRPayload(host = host, port = port, pin = pin, name = name, pcId = params["id"])
        }
    }
}

@Serializable
data class UploadInitRequest(
    val transferId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val totalChunks: Int,
    val sha256: String? = null
)

@Serializable
data class UploadCompleteRequest(
    val sha256: String? = null
)

@Serializable
data class UploadCompleteResponse(
    val transferId: String,
    val savedFileName: String,
    val savedPath: String,
    val sizeBytes: Long
)

enum class TransferDirection { UPLOAD, DOWNLOAD }
enum class TransferStatus { QUEUED, IN_PROGRESS, COMPLETED, FAILED, CANCELLED }

data class TransferItem(
    val id: String,
    val fileName: String,
    val mimeType: String,
    val direction: TransferDirection,
    val totalBytes: Long,
    val bytesTransferred: Long = 0L,
    val speedBytesPerSec: Double = 0.0,
    val status: TransferStatus = TransferStatus.QUEUED,
    val isFolderArchive: Boolean = false,
    val downloadPath: String? = null,
    val savedUri: String? = null,
    val error: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    val progress: Float
        get() = when {
            status == TransferStatus.COMPLETED -> 1f
            totalBytes <= 0L -> 0f
            else -> (bytesTransferred.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        }
}

@Serializable
data class ClipboardPayload(
    val kind: String, // "text" | "image"
    val text: String? = null,
    val imageBase64: String? = null,
    val mimeType: String? = null,
    val sourceDevice: String? = null,
    val timestamp: Long? = null
)

@Serializable
data class HandoffUrlRequest(val url: String)

@Serializable
data class RemoteActionRequest(val action: String)

@Serializable
data class AlbumDTO(
    val id: String,
    val title: String,
    val count: Int,
    val coverAssetId: String? = null,
    val subtype: String
)

@Serializable
data class AlbumsResponse(val albums: List<AlbumDTO>)

@Serializable
data class PhotoAssetDTO(
    val id: String,
    val filename: String,
    val mediaType: String, // "photo" | "video"
    val width: Int,
    val height: Int,
    val duration: Double,
    val createdAt: String,
    val isFavorite: Boolean,
    val hasLivePhoto: Boolean,
    val fileSize: Long
)

@Serializable
data class AssetsPageResponse(
    val albumId: String,
    val total: Int,
    val offset: Int,
    val limit: Int,
    val assets: List<PhotoAssetDTO>
)

@Serializable
data class ChatAttachment(
    val transferId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val downloadPath: String? = null,
    val localPath: String? = null,
    val thumbnailBase64: String? = null
)

@Serializable
data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val sender: String, // "pc" | "mobile"
    val senderName: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val delivered: Boolean = false,
    val attachment: ChatAttachment? = null
)

@Serializable
data class ChatMessagesResponse(val messages: List<ChatMessage>)

@Serializable
data class WsMessage(
    val type: String,
    val timestamp: Long? = null,

    // Device hello / status
    val deviceId: String? = null,
    val deviceName: String? = null,
    val deviceModel: String? = null,
    val iosVersion: String? = null,
    val platform: String? = null,
    val batteryLevel: Int? = null,
    val batteryState: String? = null,
    val mediaPort: Int? = null,
    val mediaServerActive: Boolean? = null,

    // Clipboard
    val kind: String? = null,
    val text: String? = null,
    val imageBase64: String? = null,
    val mimeType: String? = null,
    val source: String? = null,

    // URL
    val url: String? = null,

    // Transfers
    val transferId: String? = null,
    val fileName: String? = null,
    val sizeBytes: Long? = null,
    val isFolderArchive: Boolean? = null,
    val downloadPath: String? = null,
    val direction: String? = null,
    val bytesTransferred: Long? = null,
    val totalBytes: Long? = null,
    val speedBytesPerSec: Double? = null,
    val status: String? = null,

    // Remote input
    val dx: Double? = null,
    val dy: Double? = null,
    val button: String? = null,
    val action: String? = null,
    val key: String? = null,
    val modifiers: List<String>? = null,
    val command: String? = null,

    // Quick Chat
    val message: ChatMessage? = null,
    val messages: List<ChatMessage>? = null,
    val messageId: String? = null,
    val deliveredAt: Long? = null
) {
    companion object {
        fun ping() = WsMessage(type = "ping", timestamp = System.currentTimeMillis())
        fun pong(ts: Long) = WsMessage(type = "pong", timestamp = ts)

        fun deviceHello(
            deviceId: String,
            deviceName: String,
            deviceModel: String,
            osVersion: String,
            batteryLevel: Int,
            batteryState: String,
            mediaPort: Int?,
            mediaServerActive: Boolean
        ) = WsMessage(
            type = "deviceHello",
            deviceId = deviceId,
            deviceName = deviceName,
            deviceModel = deviceModel,
            iosVersion = osVersion,
            platform = "android",
            batteryLevel = batteryLevel,
            batteryState = batteryState,
            mediaPort = mediaPort,
            mediaServerActive = mediaServerActive
        )

        fun deviceStatus(
            batteryLevel: Int,
            batteryState: String,
            mediaPort: Int?,
            mediaServerActive: Boolean
        ) = WsMessage(
            type = "deviceStatus",
            batteryLevel = batteryLevel,
            batteryState = batteryState,
            mediaPort = mediaPort,
            mediaServerActive = mediaServerActive
        )

        fun clipboardSync(payload: ClipboardPayload, source: String) = WsMessage(
            type = "clipboardSync",
            kind = payload.kind,
            text = payload.text,
            imageBase64 = payload.imageBase64,
            mimeType = payload.mimeType,
            timestamp = System.currentTimeMillis(),
            source = source
        )

        fun openUrl(url: String) = WsMessage(type = "openUrl", url = url)
        fun mouseMove(dx: Double, dy: Double) = WsMessage(type = "remoteMouseMove", dx = dx, dy = dy)
        fun mouseClick(button: String, action: String) =
            WsMessage(type = "remoteMouseClick", button = button, action = action)
        fun scroll(dx: Double, dy: Double) = WsMessage(type = "remoteScroll", dx = dx, dy = dy)
        fun remoteKey(key: String, modifiers: List<String> = emptyList(), action: String = "click") =
            WsMessage(type = "remoteKey", key = key, modifiers = modifiers, action = action)
        fun remoteText(text: String) = WsMessage(type = "remoteText", text = text)
        fun remoteMedia(command: String) = WsMessage(type = "remoteMedia", command = command)
        fun remotePower(command: String) = WsMessage(type = "remotePower", command = command)
        fun chatMessage(message: ChatMessage) = WsMessage(type = "chatMessage", message = message)
        fun chatAck(messageId: String) = WsMessage(
            type = "chatAck",
            messageId = messageId,
            deliveredAt = System.currentTimeMillis()
        )
    }
}

object ContinuumFormat {
    fun bytes(count: Long): String {
        val safe = count.coerceAtLeast(0L).toDouble()
        if (safe < 1024) return "${safe.toLong()} B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var idx = 0
        var v = safe
        while (v >= 1024 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return if (v >= 100) "%.0f %s".format(v, units[idx])
        else if (v >= 10) "%.1f %s".format(v, units[idx])
        else "%.2f %s".format(v, units[idx])
    }

    fun speed(bytesPerSec: Double): String {
        if (bytesPerSec <= 0.0) return "—"
        return "${bytes(bytesPerSec.toLong())}/s"
    }
}
