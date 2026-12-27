package com.continuum.android.network

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.continuum.android.protocol.ChatMessage
import com.continuum.android.protocol.ChatMessagesResponse
import com.continuum.android.protocol.ClipboardPayload
import com.continuum.android.protocol.ContinuumProtocol
import com.continuum.android.protocol.HandoffUrlRequest
import com.continuum.android.protocol.PairVerifyRequest
import com.continuum.android.protocol.PairVerifyResponse
import com.continuum.android.protocol.PairedPC
import com.continuum.android.protocol.RemoteActionRequest
import com.continuum.android.protocol.UploadCompleteRequest
import com.continuum.android.protocol.UploadCompleteResponse
import com.continuum.android.protocol.UploadInitRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

class ContinuumHttpClient {
    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val binMedia = "application/octet-stream".toMediaType()

    suspend fun verifyPairing(
        host: String,
        port: Int,
        pin: String,
        deviceId: String,
        deviceName: String,
        deviceModel: String,
        androidVersion: String
    ): PairedPC = withContext(Dispatchers.IO) {
        val bodyStr = ContinuumProtocol.json.encodeToString(
            PairVerifyRequest(
                pin = pin,
                deviceId = deviceId,
                deviceName = deviceName,
                deviceModel = deviceModel,
                iosVersion = "Android $androidVersion",
                platform = "android"
            )
        )
        val req = Request.Builder()
            .url("http://$host:$port/api/v1/pair/verify")
            .post(bodyStr.toRequestBody(jsonMedia))
            .build()

        okHttp.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException(extractError(resp.code, raw))
            }
            val parsed = ContinuumProtocol.json.decodeFromString<PairVerifyResponse>(raw)
            PairedPC(
                pcId = parsed.pcId,
                pcName = parsed.pcName,
                host = host,
                port = port,
                token = parsed.token
            )
        }
    }

    suspend fun uploadUri(
        context: Context,
        uri: Uri,
        pc: PairedPC,
        transferId: String = UUID.randomUUID().toString(),
        onProgress: (Long, Long, Double) -> Unit = { _, _, _ -> }
    ): UploadCompleteResponse = withContext(Dispatchers.IO) {
        val (fileName, fileSize, mimeType) = queryUriMeta(context, uri)
        if (fileSize in 0..ContinuumProtocol.CHUNK_SIZE_BYTES.toLong()) {
            uploadSingleShot(context, uri, fileName, fileSize, mimeType, transferId, pc, onProgress)
        } else {
            uploadChunked(context, uri, fileName, fileSize, mimeType, transferId, pc, onProgress)
        }
    }

    private fun uploadSingleShot(
        context: Context,
        uri: Uri,
        fileName: String,
        fileSize: Long,
        mimeType: String,
        transferId: String,
        pc: PairedPC,
        onProgress: (Long, Long, Double) -> Unit
    ): UploadCompleteResponse {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Cannot read selected file.")
        val encodedName = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        val req = Request.Builder()
            .url("${pc.baseUrl}/api/v1/transfers/upload")
            .header("Authorization", "Bearer ${pc.token}")
            .header("X-Transfer-Id", transferId)
            .header("X-File-Name", encodedName)
            .header("X-File-Size", bytes.size.toString())
            .header("X-Mime-Type", mimeType)
            .post(bytes.toRequestBody(binMedia))
            .build()

        val started = System.nanoTime()
        okHttp.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, raw))
            val secs = ((System.nanoTime() - started) / 1_000_000_000.0).coerceAtLeast(0.001)
            val actual = bytes.size.toLong()
            onProgress(actual, actual, actual / secs)
            return ContinuumProtocol.json.decodeFromString(raw)
        }
    }

    private fun uploadChunked(
        context: Context,
        uri: Uri,
        fileName: String,
        declaredSize: Long,
        mimeType: String,
        transferId: String,
        pc: PairedPC,
        onProgress: (Long, Long, Double) -> Unit
    ): UploadCompleteResponse {
        val chunkSize = ContinuumProtocol.CHUNK_SIZE_BYTES
        val actualSize = if (declaredSize > 0) declaredSize else computeSize(context, uri)
        val sha256 = computeSha256(context, uri)
        val totalChunks = ((actualSize + chunkSize - 1) / chunkSize).toInt().coerceAtLeast(1)

        val initBody = ContinuumProtocol.json.encodeToString(
            UploadInitRequest(
                transferId = transferId,
                fileName = fileName,
                mimeType = mimeType,
                sizeBytes = actualSize,
                totalChunks = totalChunks,
                sha256 = sha256
            )
        )
        val initReq = Request.Builder()
            .url("${pc.baseUrl}/api/v1/transfers/upload/init")
            .header("Authorization", "Bearer ${pc.token}")
            .post(initBody.toRequestBody(jsonMedia))
            .build()
        okHttp.newCall(initReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
            }
        }

        val started = System.nanoTime()
        var uploaded = 0L
        val buffer = ByteArray(chunkSize)

        context.contentResolver.openInputStream(uri)?.use { stream ->
            var chunkIndex = 0
            while (chunkIndex < totalChunks) {
                var filled = 0
                while (filled < chunkSize) {
                    val read = stream.read(buffer, filled, chunkSize - filled)
                    if (read <= 0) break
                    filled += read
                }
                if (filled <= 0) break
                val req = Request.Builder()
                    .url("${pc.baseUrl}/api/v1/transfers/upload/$transferId/chunk/$chunkIndex")
                    .header("Authorization", "Bearer ${pc.token}")
                    .put(buffer.toRequestBody(binMedia, 0, filled))
                    .build()
                okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
                    }
                }
                uploaded += filled
                val secs = ((System.nanoTime() - started) / 1_000_000_000.0).coerceAtLeast(0.001)
                onProgress(uploaded, actualSize, uploaded / secs)
                chunkIndex++
            }
        } ?: throw IllegalStateException("Cannot open file stream.")

        val doneBody = ContinuumProtocol.json.encodeToString(UploadCompleteRequest(sha256 = sha256))
        val doneReq = Request.Builder()
            .url("${pc.baseUrl}/api/v1/transfers/upload/$transferId/complete")
            .header("Authorization", "Bearer ${pc.token}")
            .post(doneBody.toRequestBody(jsonMedia))
            .build()
        okHttp.newCall(doneReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, raw))
            return ContinuumProtocol.json.decodeFromString(raw)
        }
    }

    suspend fun downloadToDownloads(
        context: Context,
        downloadPath: String,
        fileName: String,
        mimeType: String,
        pc: PairedPC,
        onProgress: (Long, Long, Double) -> Unit = { _, _, _ -> }
    ): String = withContext(Dispatchers.IO) {
        val cleanPath = if (downloadPath.startsWith("/")) downloadPath else "/$downloadPath"
        val req = Request.Builder()
            .url("${pc.baseUrl}$cleanPath")
            .header("Authorization", "Bearer ${pc.token}")
            .build()

        val started = System.nanoTime()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
            }
            val total = resp.body?.contentLength()?.takeIf { it > 0 } ?: 0L
            val bodyStream = resp.body?.byteStream() ?: throw IllegalStateException("Empty download body")

            val savedUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Continuum")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val itemUri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Unable to create download entry.")
                context.contentResolver.openOutputStream(itemUri)?.use { out ->
                    copyWithProgress(bodyStream, out, total, started, onProgress)
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                context.contentResolver.update(itemUri, values, null, null)
                itemUri.toString()
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Continuum")
                dir.mkdirs()
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { out ->
                    copyWithProgress(bodyStream, out, total, started, onProgress)
                }
                Uri.fromFile(outFile).toString()
            }
            savedUri
        }
    }

    private fun copyWithProgress(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        total: Long,
        startedNs: Long,
        onProgress: (Long, Long, Double) -> Unit
    ) {
        val buf = ByteArray(64 * 1024)
        var done = 0L
        var lastEmit = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
            done += n
            val now = System.nanoTime()
            if (now - lastEmit > 120_000_000L) {
                val secs = ((now - startedNs) / 1_000_000_000.0).coerceAtLeast(0.001)
                onProgress(done, total.coerceAtLeast(done), done / secs)
                lastEmit = now
            }
        }
        val secs = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.001)
        onProgress(done, total.coerceAtLeast(done), done / secs)
    }

    suspend fun pushClipboard(payload: ClipboardPayload, pc: PairedPC) = withContext(Dispatchers.IO) {
        val body = ContinuumProtocol.json.encodeToString(payload)
        val req = Request.Builder()
            .url("${pc.baseUrl}/api/v1/clipboard")
            .header("Authorization", "Bearer ${pc.token}")
            .post(body.toRequestBody(jsonMedia))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
        }
    }

    suspend fun fetchClipboard(pc: PairedPC): ClipboardPayload = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${pc.baseUrl}/api/v1/clipboard")
            .header("Authorization", "Bearer ${pc.token}")
            .build()
        okHttp.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, raw))
            ContinuumProtocol.json.decodeFromString(raw)
        }
    }

    suspend fun openUrlOnWindows(url: String, pc: PairedPC) = withContext(Dispatchers.IO) {
        val body = ContinuumProtocol.json.encodeToString(HandoffUrlRequest(url = url))
        val req = Request.Builder()
            .url("${pc.baseUrl}/api/v1/handoff/url")
            .header("Authorization", "Bearer ${pc.token}")
            .post(body.toRequestBody(jsonMedia))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
        }
    }

    suspend fun sendRemoteAction(action: String, pc: PairedPC) = withContext(Dispatchers.IO) {
        val body = ContinuumProtocol.json.encodeToString(RemoteActionRequest(action = action))
        val req = Request.Builder()
            .url("${pc.baseUrl}/api/v1/remote/action")
            .header("Authorization", "Bearer ${pc.token}")
            .post(body.toRequestBody(jsonMedia))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
        }
    }

    suspend fun postChatMessage(message: ChatMessage, pc: PairedPC) = withContext(Dispatchers.IO) {
        val body = ContinuumProtocol.json.encodeToString(message)
        val req = Request.Builder()
            .url("${pc.baseUrl}/api/v1/chat/messages")
            .header("Authorization", "Bearer ${pc.token}")
            .post(body.toRequestBody(jsonMedia))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
        }
    }

    suspend fun fetchChatMessages(pc: PairedPC): List<ChatMessage> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${pc.baseUrl}/api/v1/chat/messages")
            .header("Authorization", "Bearer ${pc.token}")
            .build()
        okHttp.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, raw))
            ContinuumProtocol.json.decodeFromString<ChatMessagesResponse>(raw).messages
        }
    }

    fun queryUriMeta(context: Context, uri: Uri): Triple<String, Long, String> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = -1L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nIdx >= 0) c.getString(nIdx)?.let { if (it.isNotBlank()) name = it }
                if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
            }
        }
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        return Triple(name, size, mime)
    }

    private fun computeSize(context: Context, uri: Uri): Long {
        var total = 0L
        val buf = ByteArray(64 * 1024)
        context.contentResolver.openInputStream(uri)?.use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                total += n
            }
        }
        return total
    }

    private fun computeSha256(context: Context, uri: Uri): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        context.contentResolver.openInputStream(uri)?.use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractError(code: Int, raw: String): String {
        val match = Regex("\"error\"\\s*:\\s*\"([^\"]+)\"").find(raw)
        return match?.groupValues?.getOrNull(1) ?: "HTTP $code"
    }
}
