package com.continuum.android.media

import com.continuum.android.protocol.AlbumsResponse
import com.continuum.android.protocol.ContinuumProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Embedded HTTP/1.1 LAN media server running while Continuum Android is foregrounded.
 * Serves the exact `/media/v1/` endpoints consumed by Windows `ios_photos.rs`.
 */
class LocalMediaHttpServer(
    private val mediaProvider: MediaLibraryProvider,
    private val tokenProvider: () -> String?
) {
    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    var port: Int? = null
        private set

    val isRunning: Boolean
        get() = serverSocket != null && serverSocket?.isClosed == false

    fun start(portOverride: Int = 0): Int? {
        stop()
        return runCatching {
            val socket = ServerSocket(portOverride).apply { reuseAddress = true }
            serverSocket = socket
            port = socket.localPort
            val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = newScope
            acceptJob = newScope.launch {
                while (isActive && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    launch { handleClient(client) }
                }
            }
            socket.localPort
        }.getOrNull()
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = null
        scope?.cancel()
        scope = null
    }

    private fun handleClient(socket: Socket) {
        socket.soTimeout = 15_000
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val out = BufferedOutputStream(s.getOutputStream())
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeError(out, 400, "Malformed request")
                return
            }
            val method = parts[0]
            val target = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            if (method != "GET") {
                writeError(out, 405, "Method Not Allowed")
                return
            }

            val expectedToken = tokenProvider()?.trim()
            val authHeader = headers["authorization"]
            val provided = if (authHeader != null && authHeader.lowercase().startsWith("bearer ")) {
                authHeader.substring(7).trim()
            } else {
                null
            }
            if (expectedToken.isNullOrEmpty() || provided.isNullOrEmpty() || !constantTimeEquals(expectedToken, provided)) {
                writeError(out, 401, "Unauthorized")
                return
            }

            val rawPath = target.substringBefore('?')
            val rawQuery = target.substringAfter('?', "")
            val pathParts = rawPath.split('/').filter { it.isNotEmpty() }.map { URLDecoder.decode(it, "UTF-8") }
            val query = rawQuery.split('&').mapNotNull { kv ->
                val idx = kv.indexOf('=')
                if (idx <= 0) null
                else kv.substring(0, idx) to URLDecoder.decode(kv.substring(idx + 1), "UTF-8")
            }.toMap()

            when {
                pathParts == listOf("media", "v1", "albums") -> {
                    val body = ContinuumProtocol.json.encodeToString(AlbumsResponse(mediaProvider.listAlbums()))
                        .toByteArray(Charsets.UTF_8)
                    writeBytes(out, body, "application/json; charset=utf-8")
                }

                pathParts.size == 5 &&
                    pathParts[0] == "media" &&
                    pathParts[1] == "v1" &&
                    pathParts[2] == "albums" &&
                    pathParts[4] == "assets" -> {
                    val albumId = pathParts[3]
                    val offset = query["offset"]?.toIntOrNull() ?: 0
                    val limit = query["limit"]?.toIntOrNull() ?: 60
                    val page = mediaProvider.fetchAssets(albumId, offset, limit)
                    val body = ContinuumProtocol.json.encodeToString(page).toByteArray(Charsets.UTF_8)
                    writeBytes(out, body, "application/json; charset=utf-8")
                }

                pathParts.size == 5 &&
                    pathParts[0] == "media" &&
                    pathParts[1] == "v1" &&
                    pathParts[2] == "assets" &&
                    pathParts[4] == "thumbnail" -> {
                    val assetId = pathParts[3]
                    val size = query["size"]?.toIntOrNull() ?: 360
                    val jpeg = mediaProvider.renderThumbnailJpeg(assetId, size)
                    if (jpeg == null) {
                        writeError(out, 404, "Thumbnail unavailable")
                    } else {
                        writeBytes(
                            out,
                            jpeg,
                            "image/jpeg",
                            mapOf("Cache-Control" to "private, max-age=300")
                        )
                    }
                }

                pathParts.size == 5 &&
                    pathParts[0] == "media" &&
                    pathParts[1] == "v1" &&
                    pathParts[2] == "assets" &&
                    pathParts[4] == "original" -> {
                    val assetId = pathParts[3]
                    val original = mediaProvider.openOriginal(assetId)
                    if (original == null) {
                        writeError(out, 404, "Asset not found")
                    } else {
                        original.stream.use { input ->
                            val encodedName = URLEncoder.encode(original.filename, "UTF-8").replace("+", "%20")
                            val headerBuilder = StringBuilder()
                                .append("HTTP/1.1 200 OK\r\n")
                                .append("Content-Type: ${original.mimeType}\r\n")
                                .append("X-Continuum-Filename: $encodedName\r\n")
                            if (original.sizeBytes > 0) {
                                headerBuilder.append("Content-Length: ${original.sizeBytes}\r\n")
                            }
                            headerBuilder.append("Connection: close\r\n\r\n")
                            out.write(headerBuilder.toString().toByteArray(Charsets.UTF_8))
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                            out.flush()
                        }
                    }
                }

                else -> writeError(out, 404, "Not Found")
            }
        }
    }

    private fun writeBytes(
        out: BufferedOutputStream,
        data: ByteArray,
        contentType: String,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val sb = StringBuilder()
            .append("HTTP/1.1 200 OK\r\n")
            .append("Content-Type: $contentType\r\n")
            .append("Content-Length: ${data.size}\r\n")
        extraHeaders.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        out.write(data)
        out.flush()
    }

    private fun writeError(out: BufferedOutputStream, status: Int, message: String) {
        val reason = when (status) {
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Internal Server Error"
        }
        val body = "{\"error\":\"$message\"}".toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status $reason\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            .toByteArray(Charsets.UTF_8)
        out.write(header)
        out.write(body)
        out.flush()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}
