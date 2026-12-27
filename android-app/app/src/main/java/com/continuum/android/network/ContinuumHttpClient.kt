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
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

class ContinuumHttpClient(
    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
) {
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
    ): UploadCompleteResponse {
        val (fileName, fileSize, mimeType) = queryUriMeta(context, uri)
        return uploadStream(
            baseUrl = pc.baseUrl,
            token = pc.token,
            fileName = fileName,
            declaredSize = fileSize,
            mimeType = mimeType,
            transferId = transferId,
            openStream = {
                context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Cannot read selected file.")
            },
            onProgress = onProgress
        )
    }

    /**
     * Streams an upload using single-shot (`<= 4 MiB`, including `0 B`) or 4 MiB chunked protocol
     * (`> 4 MiB`) with incremental SHA-256 and zero full-file RAM buffering.
     */
    suspend fun uploadStream(
        baseUrl: String,
        token: String,
        fileName: String,
        declaredSize: Long,
        mimeType: String,
        transferId: String = UUID.randomUUID().toString(),
        openStream: () -> InputStream,
        onProgress: (Long, Long, Double) -> Unit = { _, _, _ -> }
    ): UploadCompleteResponse = withContext(Dispatchers.IO) {
        val resolvedSize = if (declaredSize > 0L) declaredSize else computeSize(openStream)
        val plan = TransferChunking.planUpload(resolvedSize)
        if (!plan.useChunked) {
            uploadSingleShotStream(
                baseUrl = baseUrl,
                token = token,
                fileName = fileName,
                fileSize = resolvedSize,
                mimeType = mimeType,
                transferId = transferId,
                openStream = openStream,
                onProgress = onProgress
            )
        } else {
            uploadChunkedStream(
                baseUrl = baseUrl,
                token = token,
                fileName = fileName,
                actualSize = resolvedSize,
                mimeType = mimeType,
                transferId = transferId,
                chunkSize = plan.chunkSizeBytes,
                totalChunks = plan.totalChunks,
                openStream = openStream,
                onProgress = onProgress
            )
        }
    }

    private fun uploadSingleShotStream(
        baseUrl: String,
        token: String,
        fileName: String,
        fileSize: Long,
        mimeType: String,
        transferId: String,
        openStream: () -> InputStream,
        onProgress: (Long, Long, Double) -> Unit
    ): UploadCompleteResponse {
        val encodedName = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        val started = System.nanoTime()
        var uploaded = 0L

        val requestBody = object : RequestBody() {
            override fun contentType(): MediaType = binMedia
            override fun contentLength(): Long = fileSize.coerceAtLeast(0L)
            override fun isOneShot(): Boolean = true

            override fun writeTo(sink: BufferedSink) {
                val buf = ByteArray(64 * 1024)
                openStream().use { stream ->
                    while (true) {
                        val read = stream.read(buf)
                        if (read <= 0) break
                        sink.write(buf, 0, read)
                        uploaded += read
                        val secs = ((System.nanoTime() - started) / 1_000_000_000.0).coerceAtLeast(0.001)
                        onProgress(uploaded, fileSize.coerceAtLeast(uploaded), uploaded / secs)
                    }
                }
            }
        }

        val req = Request.Builder()
            .url("$baseUrl/api/v1/transfers/upload")
            .header("Authorization", "Bearer $token")
            .header("X-Transfer-Id", transferId)
            .header("X-File-Name", encodedName)
            .header("X-File-Size", fileSize.coerceAtLeast(0L).toString())
            .header("X-Mime-Type", mimeType)
            .post(requestBody)
            .build()

        okHttp.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, raw))
            val secs = ((System.nanoTime() - started) / 1_000_000_000.0).coerceAtLeast(0.001)
            val actual = uploaded.coerceAtLeast(fileSize.coerceAtLeast(0L))
            onProgress(actual, actual, actual / secs)
            return ContinuumProtocol.json.decodeFromString(raw)
        }
    }

    private fun uploadChunkedStream(
        baseUrl: String,
        token: String,
        fileName: String,
        actualSize: Long,
        mimeType: String,
        transferId: String,
        chunkSize: Int,
        totalChunks: Int,
        openStream: () -> InputStream,
        onProgress: (Long, Long, Double) -> Unit
    ): UploadCompleteResponse {
        // Defer SHA-256 to incremental calculation while streaming chunks (avoids double-reading huge files).
        val initBody = ContinuumProtocol.json.encodeToString(
            UploadInitRequest(
                transferId = transferId,
                fileName = fileName,
                mimeType = mimeType,
                sizeBytes = actualSize,
                totalChunks = totalChunks,
                sha256 = null
            )
        )
        val initReq = Request.Builder()
            .url("$baseUrl/api/v1/transfers/upload/init")
            .header("Authorization", "Bearer $token")
            .post(initBody.toRequestBody(jsonMedia))
            .build()
        okHttp.newCall(initReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
            }
        }

        val digest = MessageDigest.getInstance("SHA-256")
        val started = System.nanoTime()
        var uploaded = 0L

        openStream().use { stream ->
            var chunkIndex = 0
            while (chunkIndex < totalChunks) {
                val remaining = (actualSize - uploaded).coerceAtLeast(0L)
                if (remaining <= 0L) break
                val expectedLen = minOf(chunkSize.toLong(), remaining)
                var chunkUploaded = 0L

                val chunkBody = object : RequestBody() {
                    override fun contentType(): MediaType = binMedia
                    override fun contentLength(): Long = expectedLen
                    override fun isOneShot(): Boolean = true

                    override fun writeTo(sink: BufferedSink) {
                        val buf = ByteArray(64 * 1024)
                        while (chunkUploaded < expectedLen) {
                            val toRead = minOf(buf.size.toLong(), expectedLen - chunkUploaded).toInt()
                            val n = stream.read(buf, 0, toRead)
                            if (n <= 0) {
                                throw java.io.IOException("Unexpected end of stream at byte ${uploaded + chunkUploaded} of $actualSize")
                            }
                            sink.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            chunkUploaded += n
                            val totalNow = uploaded + chunkUploaded
                            val secs = ((System.nanoTime() - started) / 1_000_000_000.0).coerceAtLeast(0.001)
                            onProgress(totalNow, actualSize, totalNow / secs)
                        }
                    }
                }

                val req = Request.Builder()
                    .url("$baseUrl/api/v1/transfers/upload/$transferId/chunk/$chunkIndex")
                    .header("Authorization", "Bearer $token")
                    .put(chunkBody)
                    .build()
                okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(extractError(resp.code, resp.body?.string().orEmpty()))
                    }
                }
                uploaded += chunkUploaded
                chunkIndex++
            }
        }

        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        val doneBody = ContinuumProtocol.json.encodeToString(UploadCompleteRequest(sha256 = sha256))
        val doneReq = Request.Builder()
            .url("$baseUrl/api/v1/transfers/upload/$transferId/complete")
            .header("Authorization", "Bearer $token")
            .post(doneBody.toRequestBody(jsonMedia))
            .build()
        okHttp.newCall(doneReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException(extractError(resp.code, raw))
            return ContinuumProtocol.json.decodeFromString(raw)
        }
    }

    suspend fun abortUpload(transferId: String, reason: String?, pc: PairedPC) = withContext(Dispatchers.IO) {
        runCatching {
            val body = kotlinx.serialization.json.buildJsonObject {
                put("error", kotlinx.serialization.json.JsonPrimitive(reason?.take(240).orEmpty()))
            }.toString()
            val req = Request.Builder()
                .url("${pc.baseUrl}/api/v1/transfers/upload/$transferId/abort")
                .header("Authorization", "Bearer ${pc.token}")
                .post(body.toRequestBody(jsonMedia))
                .build()
            okHttp.newCall(req).execute().use { /* best-effort */ }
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
                try {
                    val outStream = context.contentResolver.openOutputStream(itemUri)
                        ?: throw IllegalStateException("Unable to open download output stream.")
                    outStream.use { out ->
                        copyWithProgress(bodyStream, out, total, started, onProgress)
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    context.contentResolver.update(itemUri, values, null, null)
                    itemUri.toString()
                } catch (t: Throwable) {
                    runCatching { context.contentResolver.delete(itemUri, null, null) }
                    throw t
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Continuum")
                dir.mkdirs()
                val outFile = File(dir, fileName)
                try {
                    FileOutputStream(outFile).use { out ->
                        copyWithProgress(bodyStream, out, total, started, onProgress)
                    }
                    Uri.fromFile(outFile).toString()
                } catch (t: Throwable) {
                    runCatching { outFile.delete() }
                    throw t
                }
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

    private fun computeSize(openStream: () -> InputStream): Long {
        var total = 0L
        val buf = ByteArray(64 * 1024)
        openStream().use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                total += n
            }
        }
        return total
    }

    private fun extractError(code: Int, raw: String): String {
        val match = Regex("\"error\"\\s*:\\s*\"([^\"]+)\"").find(raw)
        return match?.groupValues?.getOrNull(1) ?: "HTTP $code"
    }
}
