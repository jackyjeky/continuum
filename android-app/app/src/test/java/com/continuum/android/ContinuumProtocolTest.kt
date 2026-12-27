package com.continuum.android

import com.continuum.android.media.LocalMediaHttpServer
import com.continuum.android.media.MediaLibraryProvider
import com.continuum.android.media.MediaOriginalStream
import com.continuum.android.protocol.AlbumDTO
import com.continuum.android.protocol.AssetsPageResponse
import com.continuum.android.protocol.ChatAttachment
import com.continuum.android.protocol.ChatMessage
import com.continuum.android.protocol.ContinuumProtocol
import com.continuum.android.protocol.PairVerifyRequest
import com.continuum.android.protocol.PairingQRPayload
import com.continuum.android.protocol.PhotoAssetDTO
import com.continuum.android.protocol.WsMessage
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

class ContinuumProtocolTest {

    @Test
    fun pairingQrPayloadParsesValidAndRejectsInvalid() {
        val valid = PairingQRPayload.parse(
            "continuum://pair?host=192.168.1.42&port=47474&pin=048291&name=Work%20PC&id=pc-123"
        )
        assertNotNull(valid)
        assertEquals("192.168.1.42", valid!!.host)
        assertEquals(47474, valid.port)
        assertEquals("048291", valid.pin)
        assertEquals("Work PC", valid.name)
        assertEquals("pc-123", valid.pcId)

        assertNull(PairingQRPayload.parse("https://example.com"))
        assertNull(PairingQRPayload.parse("continuum://pair?host=192.168.1.42&port=47474&pin=123"))
        assertNull(PairingQRPayload.parse("continuum://pair?host=&port=47474&pin=123456"))
    }

    @Test
    fun wsMessageChatRoundTripMatchesRustWireFormat() {
        val msg = ChatMessage(
            id = "m-1",
            sender = "mobile",
            senderName = "Pixel 9",
            text = "Check https://example.com",
            timestamp = 1_735_000_000_000L,
            delivered = false,
            attachment = ChatAttachment(
                transferId = "tx-9",
                fileName = "shot.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 2048L,
                downloadPath = "/api/v1/transfers/tx-9/download",
                thumbnailBase64 = "AAAA"
            )
        )
        val encoded = ContinuumProtocol.json.encodeToString(WsMessage.chatMessage(msg))
        assertTrue(encoded.contains("\"type\":\"chatMessage\""))
        assertTrue(encoded.contains("\"transferId\":\"tx-9\""))

        val decoded = ContinuumProtocol.json.decodeFromString<WsMessage>(encoded)
        assertEquals("chatMessage", decoded.type)
        assertEquals("m-1", decoded.message?.id)
        assertEquals("shot.jpg", decoded.message?.attachment?.fileName)

        val ack = ContinuumProtocol.json.decodeFromString<WsMessage>(
            """{"type":"chatAck","messageId":"m-1","deliveredAt":1735000001000}"""
        )
        assertEquals("chatAck", ack.type)
        assertEquals("m-1", ack.messageId)
        assertEquals(1735000001000L, ack.deliveredAt)

        val sync = ContinuumProtocol.json.decodeFromString<WsMessage>(
            """{"type":"chatHistorySync","messages":[{"id":"m-2","sender":"pc","senderName":"Desktop","text":"hi","timestamp":10,"delivered":true}]}"""
        )
        assertEquals("chatHistorySync", sync.type)
        assertEquals(1, sync.messages?.size)
        assertEquals("pc", sync.messages?.first()?.sender)

        val pairJson = ContinuumProtocol.json.encodeToString(
            PairVerifyRequest(
                pin = "123456",
                deviceId = "d-1",
                deviceName = "Pixel",
                deviceModel = "Pixel 9",
                iosVersion = "Android 15",
                platform = "android"
            )
        )
        assertTrue(pairJson.contains("\"platform\":\"android\""))
        assertTrue(pairJson.contains("\"iosVersion\":\"Android 15\""))
    }

    @Test
    fun localMediaHttpServerEnforcesBearerAuthAndServesEndpoints() {
        val fakeProvider = object : MediaLibraryProvider {
            override fun listAlbums() = listOf(
                AlbumDTO(id = "smart:recents", title = "Recents", count = 1, coverAssetId = "i:42", subtype = "recents")
            )

            override fun fetchAssets(albumId: String, offset: Int, limit: Int) = AssetsPageResponse(
                albumId = albumId,
                total = 1,
                offset = offset,
                limit = limit,
                assets = listOf(
                    PhotoAssetDTO(
                        id = "i:42",
                        filename = "sample.jpg",
                        mediaType = "photo",
                        width = 1920,
                        height = 1080,
                        duration = 0.0,
                        createdAt = "2026-12-27T00:00:00Z",
                        isFavorite = false,
                        hasLivePhoto = false,
                        fileSize = 5L
                    )
                )
            )

            override fun renderThumbnailJpeg(assetId: String, sizePx: Int): ByteArray? =
                if (assetId == "i:42") byteArrayOf(1, 2, 3) else null

            override fun openOriginal(assetId: String): MediaOriginalStream? =
                if (assetId == "i:42") {
                    MediaOriginalStream("sample.jpg", "image/jpeg", 5L, ByteArrayInputStream("hello".toByteArray()))
                } else null
        }

        val server = LocalMediaHttpServer(fakeProvider) { "secret-token" }
        val port = server.start(0)
        assertNotNull(port)
        try {
            // Unauthorized request -> 401
            val unauth = URL("http://127.0.0.1:$port/media/v1/albums").openConnection() as HttpURLConnection
            assertEquals(401, unauth.responseCode)
            unauth.disconnect()

            // Authorized albums -> 200
            val albumsConn = URL("http://127.0.0.1:$port/media/v1/albums").openConnection() as HttpURLConnection
            albumsConn.setRequestProperty("Authorization", "Bearer secret-token")
            assertEquals(200, albumsConn.responseCode)
            val albumsBody = albumsConn.inputStream.bufferedReader().readText()
            assertTrue(albumsBody.contains("smart:recents"))
            albumsConn.disconnect()

            // Authorized URL-encoded assetId thumbnail -> 200
            val thumbConn = URL("http://127.0.0.1:$port/media/v1/assets/i%3A42/thumbnail?size=300").openConnection() as HttpURLConnection
            thumbConn.setRequestProperty("Authorization", "Bearer secret-token")
            assertEquals(200, thumbConn.responseCode)
            assertEquals(3, thumbConn.inputStream.readBytes().size)
            thumbConn.disconnect()

            // Authorized original -> 200 with X-Continuum-Filename
            val origConn = URL("http://127.0.0.1:$port/media/v1/assets/i%3A42/original").openConnection() as HttpURLConnection
            origConn.setRequestProperty("Authorization", "Bearer secret-token")
            assertEquals(200, origConn.responseCode)
            assertEquals("sample.jpg", origConn.getHeaderField("X-Continuum-Filename"))
            assertEquals("hello", origConn.inputStream.bufferedReader().readText())
            origConn.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun mirrorFramePacketRoundTripAndRejectsBadMagic() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte())
        val packet = com.continuum.android.protocol.MirrorFramePacket.encode(540, 1200, 90, jpeg)
        assertEquals(16, packet.size)
        assertEquals('C'.code.toByte(), packet[0])
        assertEquals('M'.code.toByte(), packet[1])
        assertEquals('I'.code.toByte(), packet[2])
        assertEquals('R'.code.toByte(), packet[3])

        val decoded = com.continuum.android.protocol.MirrorFramePacket.decode(packet)
        assertNotNull(decoded)
        assertEquals(540, decoded!!.width)
        assertEquals(1200, decoded.height)
        assertEquals(90, decoded.rotation)
        assertTrue(jpeg.contentEquals(decoded.jpeg))

        assertNull(com.continuum.android.protocol.MirrorFramePacket.decode(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)))
    }

    @Test
    fun v12NotificationsSmsMirrorAndCapabilitiesRoundTrip() {
        val caps = com.continuum.android.protocol.AndroidCapabilities(
            notifications = true,
            sms = true,
            screenMirror = true,
            remoteTouch = true,
            foregroundService = true
        )
        val helloJson = ContinuumProtocol.json.encodeToString(
            WsMessage.deviceHello("d1", "Pixel", "Pixel 9", "Android 15", 88, "charging", 55000, true, caps)
        )
        assertTrue(helloJson.contains("\"screenMirror\":true"))
        assertTrue(helloJson.contains("\"foregroundService\":true"))

        val notif = com.continuum.android.protocol.NotificationItem(
            key = "0|com.whatsapp|1|null|10",
            packageName = "com.whatsapp",
            appName = "WhatsApp",
            title = "Alex",
            text = "Ping!",
            timestamp = 1766830000000L,
            canReply = true,
            replyLabel = "Reply"
        )
        val notifJson = ContinuumProtocol.json.encodeToString(WsMessage.notificationPosted(notif))
        assertTrue(notifJson.contains("\"type\":\"notificationPosted\""))
        assertTrue(notifJson.contains("\"canReply\":true"))

        val reply = ContinuumProtocol.json.decodeFromString<WsMessage>(
            """{"type":"notificationReply","key":"k1","replyText":"On my way"}"""
        )
        assertEquals("notificationReply", reply.type)
        assertEquals("On my way", reply.replyText)

        val smsSend = ContinuumProtocol.json.decodeFromString<WsMessage>(
            """{"type":"smsSend","requestId":"r1","address":"+15551234567","body":"Hey"}"""
        )
        assertEquals("smsSend", smsSend.type)
        assertEquals("r1", smsSend.requestId)
        assertEquals("+15551234567", smsSend.address)

        val touch = ContinuumProtocol.json.decodeFromString<WsMessage>(
            """{"type":"mirrorTouch","action":"swipe","x":0.2,"y":0.8,"endX":0.2,"endY":0.2,"durationMs":200}"""
        )
        assertEquals("mirrorTouch", touch.type)
        assertEquals("swipe", touch.action)
        assertEquals(0.2, touch.endY!!, 0.001)
    }
}
