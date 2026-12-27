package com.continuum.android

import com.continuum.android.network.ContinuumHttpClient
import com.continuum.android.network.TransferChunking
import com.continuum.android.protocol.AndroidCapabilities
import com.continuum.android.protocol.ContinuumProtocol
import com.continuum.android.protocol.TransferStatus
import com.continuum.android.session.TransferProgressThrottler
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class TransferLogicTest {

    @Test
    fun chunkPlanCoversBoundarySizes() {
        val mib4 = 4 * 1024 * 1024L

        assertEquals(false, TransferChunking.planUpload(0L).useChunked)
        assertEquals(1, TransferChunking.planUpload(0L).totalChunks)

        assertEquals(false, TransferChunking.planUpload(1L).useChunked)
        assertEquals(1, TransferChunking.planUpload(1L).totalChunks)

        assertEquals(false, TransferChunking.planUpload(mib4 - 1L).useChunked)
        assertEquals(1, TransferChunking.planUpload(mib4 - 1L).totalChunks)

        assertEquals(false, TransferChunking.planUpload(mib4).useChunked)
        assertEquals(1, TransferChunking.planUpload(mib4).totalChunks)

        assertEquals(true, TransferChunking.planUpload(mib4 + 1L).useChunked)
        assertEquals(2, TransferChunking.planUpload(mib4 + 1L).totalChunks)

        assertEquals(true, TransferChunking.planUpload(8 * 1024 * 1024L).useChunked)
        assertEquals(2, TransferChunking.planUpload(8 * 1024 * 1024L).totalChunks)

        assertEquals(true, TransferChunking.planUpload(10 * 1024 * 1024L).useChunked)
        assertEquals(3, TransferChunking.planUpload(10 * 1024 * 1024L).totalChunks)

        assertEquals(true, TransferChunking.planUpload(-1L).useChunked)
        assertEquals(0, TransferChunking.planUpload(-1L).totalChunks)
    }

    @Test
    fun uploadStreamPropagatesHttp413And500AndAbruptClose() = runTest {
        val client = ContinuumHttpClient()
        val payload = ByteArray(1024) { (it % 251).toByte() }

        withHttpStub({ _, _ ->
            StubResponse(413, """{"error":"Payload Too Large"}""")
        }) { baseUrl ->
            try {
                client.uploadStream(
                    baseUrl = baseUrl,
                    token = "tok",
                    fileName = "big.bin",
                    declaredSize = payload.size.toLong(),
                    mimeType = "application/octet-stream",
                    transferId = "tx-413",
                    openStream = { ByteArrayInputStream(payload) }
                )
                fail("Expected exception on HTTP 413")
            } catch (e: IllegalStateException) {
                assertTrue("Expected 413/Payload message, got: ${e.message}", e.message.orEmpty().contains("Payload Too Large") || e.message.orEmpty().contains("413"))
            }
        }

        withHttpStub({ _, _ ->
            StubResponse(500, """{"error":"Disk full"}""")
        }) { baseUrl ->
            try {
                client.uploadStream(
                    baseUrl = baseUrl,
                    token = "tok",
                    fileName = "err.bin",
                    declaredSize = payload.size.toLong(),
                    mimeType = "application/octet-stream",
                    transferId = "tx-500",
                    openStream = { ByteArrayInputStream(payload) }
                )
                fail("Expected exception on HTTP 500")
            } catch (e: IllegalStateException) {
                assertTrue("Expected Disk full message, got: ${e.message}", e.message.orEmpty().contains("Disk full"))
            }
        }

        withHttpStub({ _, _ ->
            StubResponse(closeAbruptly = true)
        }) { baseUrl ->
            try {
                client.uploadStream(
                    baseUrl = baseUrl,
                    token = "tok",
                    fileName = "drop.bin",
                    declaredSize = payload.size.toLong(),
                    mimeType = "application/octet-stream",
                    transferId = "tx-drop",
                    openStream = { ByteArrayInputStream(payload) }
                )
                fail("Expected IOException on abrupt close")
            } catch (_: IOException) {
                // expected
            }
        }
    }

    @Test
    fun uploadStreamStreamsZeroByteSingleShot() = runTest {
        val client = ContinuumHttpClient()
        val seenPaths = Collections.synchronizedList(mutableListOf<String>())
        var seenContentLength = -1L
        var seenBodySize = -1

        withHttpStub({ req, body ->
            seenPaths.add("${req.method} ${req.path}")
            seenContentLength = req.headers["content-length"]?.toLongOrNull() ?: -1L
            seenBodySize = body.size
            StubResponse(
                200,
                """{"transferId":"tx-zero","savedFileName":"empty.txt","savedPath":"C:/Downloads/empty.txt","sizeBytes":0}"""
            )
        }) { baseUrl ->
            val resp = client.uploadStream(
                baseUrl = baseUrl,
                token = "tok",
                fileName = "empty.txt",
                declaredSize = 0L,
                mimeType = "text/plain",
                transferId = "tx-zero",
                openStream = { ByteArrayInputStream(ByteArray(0)) }
            )
            assertEquals("tx-zero", resp.transferId)
            assertEquals(0L, resp.sizeBytes)
        }

        assertEquals(listOf("POST /api/v1/transfers/upload"), seenPaths)
        assertEquals(0L, seenContentLength)
        assertEquals(0, seenBodySize)
    }

    @Test
    fun uploadStreamChunksOver4MiBWithMatchingSha256() = runTest {
        val mib4 = 4 * 1024 * 1024
        val tail = 128 * 1024
        val total = mib4 + tail
        val payload = ByteArray(total) { ((it * 31) xor (it ushr 7)).toByte() }
        val expectedSha = MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }

        val client = ContinuumHttpClient()
        val seenRequests = Collections.synchronizedList(mutableListOf<String>())
        val chunks = Collections.synchronizedMap(mutableMapOf<Int, ByteArray>())
        var completedSha = ""

        withHttpStub({ req, body ->
            seenRequests.add("${req.method} ${req.path}")
            when {
                req.path == "/api/v1/transfers/upload/init" ->
                    StubResponse(200, """{"transferId":"tx-big","chunkSizeBytes":$mib4,"receivedChunks":[]}""")
                req.path.startsWith("/api/v1/transfers/upload/tx-big/chunk/") -> {
                    val idx = req.path.substringAfterLast('/').toInt()
                    chunks[idx] = body
                    StubResponse(200, """{"index":$idx,"bytesWritten":${body.size}}""")
                }
                req.path == "/api/v1/transfers/upload/tx-big/complete" -> {
                    val raw = body.decodeToString()
                    completedSha = Regex("\"sha256\"\\s*:\\s*\"([a-f0-9]+)\"").find(raw)?.groupValues?.get(1).orEmpty()
                    StubResponse(
                        200,
                        """{"transferId":"tx-big","savedFileName":"movie.mp4","savedPath":"C:/Downloads/movie.mp4","sizeBytes":$total}"""
                    )
                }
                else -> StubResponse(404, """{"error":"Not found"}""")
            }
        }) { baseUrl ->
            val resp = client.uploadStream(
                baseUrl = baseUrl,
                token = "tok",
                fileName = "movie.mp4",
                declaredSize = total.toLong(),
                mimeType = "video/mp4",
                transferId = "tx-big",
                openStream = { ByteArrayInputStream(payload) }
            )
            assertEquals("tx-big", resp.transferId)
            assertEquals(total.toLong(), resp.sizeBytes)
        }

        assertEquals(
            listOf(
                "POST /api/v1/transfers/upload/init",
                "PUT /api/v1/transfers/upload/tx-big/chunk/0",
                "PUT /api/v1/transfers/upload/tx-big/chunk/1",
                "POST /api/v1/transfers/upload/tx-big/complete"
            ),
            seenRequests
        )
        assertEquals(mib4, chunks[0]?.size)
        assertEquals(tail, chunks[1]?.size)
        assertArrayEquals(payload.copyOfRange(0, mib4), chunks[0])
        assertArrayEquals(payload.copyOfRange(mib4, total), chunks[1])
        assertEquals(expectedSha, completedSha)
    }

    @Test
    fun progressThrottlerRespectsClockAndFlushesTerminalStates() {
        var now = 1000L
        val throttler = TransferProgressThrottler(minIntervalMs = 100L, clockMs = { now })

        // Initial 0% emitted
        assertTrue(throttler.shouldEmit("tx-1", TransferStatus.IN_PROGRESS, 0L, 1000L))

        // Inside window suppressed
        now = 1050L
        assertFalse(throttler.shouldEmit("tx-1", TransferStatus.IN_PROGRESS, 200L, 1000L))
        now = 1099L
        assertFalse(throttler.shouldEmit("tx-1", TransferStatus.IN_PROGRESS, 400L, 1000L))

        // At threshold emitted
        now = 1100L
        assertTrue(throttler.shouldEmit("tx-1", TransferStatus.IN_PROGRESS, 500L, 1000L))

        // 100% emitted immediately
        now = 1110L
        assertTrue(throttler.shouldEmit("tx-1", TransferStatus.IN_PROGRESS, 1000L, 1000L))

        // Terminal states always emitted immediately
        now = 1112L
        assertTrue(throttler.shouldEmit("tx-1", TransferStatus.COMPLETED, 1000L, 1000L))

        assertTrue(throttler.shouldEmit("tx-2", TransferStatus.IN_PROGRESS, 0L, 1000L))
        now = 1113L
        assertTrue(throttler.shouldEmit("tx-2", TransferStatus.FAILED, 128L, 1000L))

        assertTrue(throttler.shouldEmit("tx-3", TransferStatus.IN_PROGRESS, 0L, 1000L))
        now = 1114L
        assertTrue(throttler.shouldEmit("tx-3", TransferStatus.CANCELLED, 0L, 1000L))
    }

    @Test
    fun androidCapabilitiesRoundTripsEditionField() {
        val standard = AndroidCapabilities(
            notifications = false,
            sms = false,
            screenMirror = false,
            remoteTouch = false,
            foregroundService = true,
            edition = "standard"
        )
        val encodedStd = ContinuumProtocol.json.encodeToString(standard)
        val decodedStd = ContinuumProtocol.json.decodeFromString<AndroidCapabilities>(encodedStd)
        assertEquals("standard", decodedStd.edition)
        assertTrue(decodedStd.foregroundService)
        assertFalse(decodedStd.sms)

        val full = standard.copy(notifications = true, sms = true, screenMirror = true, remoteTouch = true, edition = "full")
        val encodedFull = ContinuumProtocol.json.encodeToString(full)
        val decodedFull = ContinuumProtocol.json.decodeFromString<AndroidCapabilities>(encodedFull)
        assertEquals("full", decodedFull.edition)
        assertTrue(decodedFull.notifications)
        assertTrue(decodedFull.sms)
    }

    private data class StubRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>
    )

    private data class StubResponse(
        val status: Int = 200,
        val body: String = "{}",
        val closeAbruptly: Boolean = false
    )

    private fun withHttpStub(
        handler: (StubRequest, ByteArray) -> StubResponse,
        block: suspend (String) -> Unit
    ) {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val acceptThread = thread(isDaemon = true, name = "http-stub") {
            while (running.get()) {
                val socket: Socket = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                thread(isDaemon = true) {
                    socket.use { s ->
                        s.soTimeout = 5000
                        runCatching {
                            val input = BufferedInputStream(s.getInputStream())
                            val headerBytes = ByteArrayOutputStream()
                            var state = 0
                            while (true) {
                                val b = input.read()
                                if (b == -1) return@use
                                headerBytes.write(b)
                                state = when {
                                    state == 0 && b == '\r'.code -> 1
                                    state == 1 && b == '\n'.code -> 2
                                    state == 2 && b == '\r'.code -> 3
                                    state == 3 && b == '\n'.code -> 4
                                    b == '\r'.code -> 1
                                    else -> 0
                                }
                                if (state == 4) break
                            }
                            val lines = headerBytes.toString("ISO-8859-1").split("\r\n").filter { it.isNotEmpty() }
                            if (lines.isEmpty()) return@use
                            val firstParts = lines[0].split(" ")
                            val method = firstParts[0]
                            val path = firstParts[1]
                            val headers = mutableMapOf<String, String>()
                            for (i in 1 until lines.size) {
                                val idx = lines[i].indexOf(':')
                                if (idx > 0) {
                                    headers[lines[i].substring(0, idx).trim().lowercase()] =
                                        lines[i].substring(idx + 1).trim()
                                }
                            }
                            val body = readRequestBody(input, headers)
                            val resp = handler(StubRequest(method, path, headers), body)
                            if (resp.closeAbruptly) {
                                return@use
                            }
                            val respBytes = resp.body.toByteArray(Charsets.UTF_8)
                            val reason = when (resp.status) {
                                200 -> "OK"
                                404 -> "Not Found"
                                413 -> "Payload Too Large"
                                500 -> "Internal Server Error"
                                else -> "Status"
                            }
                            val out = s.getOutputStream()
                            val head = "HTTP/1.1 ${resp.status} $reason\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${respBytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            out.write(head.toByteArray(Charsets.ISO_8859_1))
                            out.write(respBytes)
                            out.flush()
                        }
                    }
                }
            }
        }
        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            kotlinx.coroutines.runBlocking { block(baseUrl) }
        } finally {
            running.set(false)
            runCatching { server.close() }
            acceptThread.join(1000)
        }
    }

    private fun readRequestBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val len = headers["content-length"]?.toIntOrNull()
        if (len != null) {
            val out = ByteArray(len)
            var offset = 0
            while (offset < len) {
                val n = input.read(out, offset, len - offset)
                if (n <= 0) break
                offset += n
            }
            return if (offset == len) out else out.copyOf(offset)
        }
        val te = headers["transfer-encoding"]?.lowercase().orEmpty()
        if (te.contains("chunked")) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = StringBuilder()
                while (true) {
                    val b = input.read()
                    if (b == -1 || b == '\n'.code) break
                    if (b != '\r'.code) sizeLine.append(b.toChar())
                }
                val chunkSize = sizeLine.toString().substringBefore(';').trim().toIntOrNull(16) ?: break
                if (chunkSize == 0) break
                val buf = ByteArray(chunkSize)
                var off = 0
                while (off < chunkSize) {
                    val n = input.read(buf, off, chunkSize - off)
                    if (n <= 0) break
                    off += n
                }
                out.write(buf, 0, off)
                // Consume trailing CRLF
                input.read()
                input.read()
            }
            return out.toByteArray()
        }
        return ByteArray(0)
    }
}
