# Continuum Local Wire Protocol Specification (v1)

> **Transport:** Plain LAN HTTP/1.1 + WebSocket over Wi-Fi/Ethernet (`_continuum._tcp`).  
> **Encoding:** UTF-8 JSON with `camelCase` field names; raw binary streams for chunked file uploads and media payloads.  
> **Cloud Dependency:** None. Every message stays inside the user's local subnet.

---

## 1. Zero-Config Discovery (mDNS / Bonjour)

| Field | Value |
| :--- | :--- |
| Service Type (Windows `mdns-sd`) | `_continuum._tcp.local.` |
| Service Type (iOS `NWBrowser`) | `_continuum._tcp` |
| Default Listening Port | `47474` (configurable; falls back to OS ephemeral port `0` if occupied) |
| TXT Record Keys | `ver=1`, `id=<pcId>`, `name=<pcName>`, `port=<port>` |

### QR Pairing Payload URI

```text
continuum://pair?host=<ipv4>&port=<port>&pin=<6-digit>&name=<url-encoded>&id=<pcId>
```

Example:
```text
continuum://pair?host=192.168.1.42&port=47474&pin=482910&name=Studio%20PC&id=5b9c0d2a-...
```

---

## 2. Authentication & Pairing

1. **Unauthenticated Discovery Endpoint:**
   - `GET /api/v1/info`
   - Response `200 OK`:
     ```json
     {
       "pcId": "5b9c0d2a-8c34-4a5b-9f12-0d9c8e7a6b54",
       "pcName": "Studio PC",
       "protocolVersion": 1,
       "pairingActive": true,
       "os": "windows"
     }
     ```
2. **6-Digit PIN Handshake:**
   - `POST /api/v1/pair/verify`
   - Request Body:
     ```json
     {
       "pin": "482910",
       "deviceId": "ios-uuid-...",
       "deviceName": "iPhone 16 Pro",
       "deviceModel": "iPhone",
       "iosVersion": "18.2"
     }
     ```
   - Security Rules:
     - Active PIN expires after **300 seconds (5 minutes)**.
     - Constant-time comparison (`subtle::ConstantTimeEq`).
     - Maximum **5 failed attempts per 60-second sliding window** → returns `429 Too Many Requests`.
     - Invalid or expired PIN → returns `401 Unauthorized`.
   - Response `200 OK`:
     ```json
     {
       "token": "<64-hex-char-256-bit-random-token>",
       "pcId": "5b9c0d2a-...",
       "pcName": "Studio PC",
       "protocolVersion": 1
     }
     ```
3. **Session Authorization:**
   - All subsequent Windows REST requests **and** iOS Foreground Media HTTP Server requests **must** send:
     ```http
     Authorization: Bearer <token>
     ```
   - WebSocket upgrade (`GET /api/v1/ws`) accepts either `Authorization: Bearer <token>` header or `?token=<token>` query parameter for `URLSessionWebSocketTask` compatibility.
   - Localhost proxy requests from the Tauri WebView (`/api/v1/proxy/ios/...`) verify the same bearer token (or a session-bound query `?token=<token>`).

---

## 3. Windows Local Server REST API (Axum 0.8)

| Method & Path | Auth | Description |
| :--- | :--- | :--- |
| `GET /api/v1/info` | No | Server health, PC identity, protocol version, pairing state |
| `POST /api/v1/pair/verify` | PIN | Exchanges 6-digit PIN for persistent 256-bit bearer token |
| `GET /api/v1/ws` | Bearer | Authenticated full-duplex JSON WebSocket |
| `POST /api/v1/transfers/upload/init` | Bearer | Initialize resumable chunked upload |
| `PUT /api/v1/transfers/upload/{transferId}/chunk/{index}` | Bearer | Upload raw binary chunk (`4 MiB` recommended) |
| `POST /api/v1/transfers/upload/{transferId}/complete` | Bearer | Finalize upload, verify optional SHA-256, move to Downloads |
| `POST /api/v1/transfers/upload` | Bearer | Single-shot streaming upload (Share Extension & small files) |
| `GET /api/v1/transfers/{transferId}/download` | Bearer | Stream offered PC file or zipped folder (`Range` supported) |
| `POST /api/v1/clipboard` | Bearer | Write text or PNG image to Windows clipboard |
| `GET /api/v1/clipboard` | Bearer | Read current Windows clipboard text or PNG image |
| `POST /api/v1/handoff/url` | Bearer | Validate `http://`/`https://` URL and open in default browser |
| `POST /api/v1/remote/action` | Bearer | REST fallback for `AppIntents` media/power commands |
| `GET /api/v1/proxy/ios/thumbnail/{assetId}` | Bearer | Localhost proxy to connected iPhone thumbnail endpoint |
| `GET /api/v1/proxy/ios/original/{assetId}?component=primary\|pairedVideo` | Bearer | Localhost proxy to connected iPhone full-res / Live Photo `.MOV` |

### 3.1 Chunked Upload Payloads

**`POST /api/v1/transfers/upload/init`**
```json
{
  "transferId": "d3f2a1b0-...",
  "fileName": "IMG_4821.MOV",
  "mimeType": "video/quicktime",
  "sizeBytes": 125829120,
  "totalChunks": 30,
  "sha256": "optional-lowercase-hex"
}
```
Response `200 OK`:
```json
{
  "transferId": "d3f2a1b0-...",
  "chunkSizeBytes": 4194304,
  "receivedChunks": []
}
```

**`PUT /api/v1/transfers/upload/{transferId}/chunk/{index}`**
- Raw body bytes (`application/octet-stream`), `index` is `0`-based (`0 .. totalChunks-1`).
- Response `200 OK`: `{ "transferId": "...", "index": 0, "bytesReceived": 4194304 }`.

**`POST /api/v1/transfers/upload/{transferId}/complete`**
- Optional JSON body `{ "sha256": "optional-lowercase-hex" }`.
- Sanitizes `fileName` against path traversal (`..`, slashes, reserved Windows chars `<>:"/\|?*`, `CON`/`NUL`/`PRN`/`AUX`), resolves collisions as `name (1).ext`, verifies SHA-256 if provided, emits desktop notification.
- Response `200 OK`: `{ "transferId": "...", "savedFileName": "IMG_4821.MOV", "savedPath": "...", "sizeBytes": 125829120 }`.

### 3.2 Single-Shot Streaming Upload (`POST /api/v1/transfers/upload`)

Required/optional headers:
- `X-Transfer-Id`: UUID string (optional; server generates if omitted)
- `X-File-Name`: Percent-encoded UTF-8 filename (e.g., `Vacation%20Photo.heic`)
- `X-File-Size`: Total byte count (optional)
- `X-Mime-Type`: MIME type (optional, defaults to `application/octet-stream`)

### 3.3 Download Offered File (`GET /api/v1/transfers/{transferId}/download`)

- Supports `Range: bytes=<start>-<end>` (`206 Partial Content` + `Content-Range` + `Accept-Ranges: bytes`).
- Sends `Content-Type`, `Content-Length`, and `Content-Disposition: attachment; filename="..."`.

### 3.4 Clipboard & URL Handoff Payloads

```json
// POST /api/v1/clipboard & GET /api/v1/clipboard response
{
  "kind": "text",            // "text" | "image"
  "text": "Hello Windows",   // present when kind == "text"
  "imageBase64": null,       // standard Base64 PNG bytes when kind == "image"
  "mimeType": "text/plain",  // "text/plain" | "image/png"
  "sourceDevice": "iPhone 16 Pro"
}
```

```json
// POST /api/v1/handoff/url
{ "url": "https://developer.apple.com/design/human-interface-guidelines/" }
```
Only `http` and `https` schemes are accepted; all other schemes (`file://`, `javascript://`, `cmd://`, etc.) return `400 Bad Request`.

### 3.5 Remote Action REST Fallback (`POST /api/v1/remote/action`)

```json
{ "action": "playPause" }
```
Valid values: `playPause`, `next`, `previous`, `volumeUp`, `volumeDown`, `mute`, `lock`, `sleep`.
`lock` and `sleep` return `403 Forbidden` unless the Windows user enabled **Allow Remote Lock & Sleep** in Remote settings.

---

## 4. iOS Foreground Media HTTP Server (`NWListener`)

When the iOS app is active in the foreground, it binds an ephemeral TCP listener on LAN and advertises `mediaPort` in `deviceHello` / `deviceStatus`. Every route requires `Authorization: Bearer <token>`.

| Method & Path | Response |
| :--- | :--- |
| `GET /media/v1/albums` | `{ "albums": [{ "id": "...", "title": "Recents", "count": 412, "coverAssetId": "...", "subtype": "recents" }] }` |
| `GET /media/v1/albums/{albumId}/assets?offset=0&limit=60` | `{ "albumId": "...", "total": 412, "offset": 0, "limit": 60, "assets": [PhotoAssetDTO] }` |
| `GET /media/v1/assets/{assetId}/thumbnail?size=360` | `image/jpeg` (`Cache-Control: private, max-age=300`) |
| `GET /media/v1/assets/{assetId}/original?component=primary\|pairedVideo` | Raw stream (`.HEIC`/`.JPG`/`.MOV`/`.MP4`) with `Content-Type`, `Content-Length`, and `X-Continuum-Filename` (percent-encoded UTF-8) |

`PhotoAssetDTO`:
```json
{
  "id": "PHAsset-localIdentifier",
  "filename": "IMG_1024.HEIC",
  "mediaType": "photo",      // "photo" | "video"
  "width": 4032,
  "height": 3024,
  "duration": 0.0,
  "createdAt": "2026-12-27T08:12:44Z",
  "isFavorite": true,
  "hasLivePhoto": true,
  "fileSize": 3241982
}
```

### Proxy Isolation Rule
The Windows server's `/api/v1/proxy/ios/...` handlers connect **only** to the currently authenticated paired iPhone's recorded WebSocket peer IP address and advertised `mediaPort`. Clients cannot supply arbitrary hostnames or ports (prevents SSRF).

---

## 5. WebSocket Message Envelope (`GET /api/v1/ws`)

All messages are UTF-8 JSON objects discriminated by `"type"` (`camelCase`).

| `type` | Direction | Fields |
| :--- | :--- | :--- |
| `ping` | Either | `timestamp: u64` (Unix ms) |
| `pong` | Either | `timestamp: u64` (echoed) |
| `deviceHello` | iOS → PC | `deviceId`, `deviceName`, `deviceModel`, `iosVersion`, `batteryLevel` (`0..100` or `-1`), `batteryState` (`charging`/`full`/`unplugged`/`unknown`), `mediaPort` (`u16` or `null`), `mediaServerActive` (`bool`) |
| `deviceStatus` | iOS → PC | `batteryLevel`, `batteryState`, `mediaPort`, `mediaServerActive` |
| `clipboardSync` | Either | `kind`, `text?`, `imageBase64?`, `mimeType?`, `timestamp`, `source` |
| `openUrl` | Either | `url` |
| `transferOffer` | PC → iOS | `transferId`, `fileName`, `mimeType`, `sizeBytes`, `isFolderArchive`, `downloadPath` |
| `transferProgress` | Either | `transferId`, `direction` (`upload`/`download`), `bytesTransferred`, `totalBytes`, `speedBytesPerSec`, `status` (`queued`/`inProgress`/`completed`/`failed`/`cancelled`) |
| `remoteMouseMove` | iOS → PC | `dx: f64`, `dy: f64` |
| `remoteMouseClick` | iOS → PC | `button` (`left`/`right`/`middle`), `action` (`click`/`doubleClick`/`press`/`release`) |
| `remoteScroll` | iOS → PC | `dx: f64`, `dy: f64` |
| `remoteKey` | iOS → PC | `key: string`, `modifiers: string[]`, `action` (`click`/`press`/`release`) |
| `remoteText` | iOS → PC | `text: string` |
| `remoteMedia` | iOS/Android → PC | `command` (`playPause`/`next`/`previous`/`volumeUp`/`volumeDown`/`mute`) |
| `remotePower` | iOS/Android → PC | `command` (`lock`/`sleep`) |
| `chatMessage` | Either | `message: ChatMessage` |
| `chatHistorySync` | Either (PC → mobile on `deviceHello`) | `messages: ChatMessage[]` (merged by `id`, sorted by `timestamp`) |
| `chatAck` | Either | `messageId: string`, `deliveredAt: u64` |

### Supported `remoteKey.key` Names
`return`, `enter`, `backspace`, `delete`, `tab`, `escape`, `space`, `up`, `down`, `left`, `right`, `home`, `end`, `pageUp`, `pageDown`, `f1`–`f12`, or single printable character.  
Supported `modifiers`: `ctrl`, `shift`, `alt`, `meta` (`win`).

---

## 5.1 Quick Chat & Scratchpad Extension (v1.1, Backward-Compatible)

An optional `platform` field (`"ios"` | `"android"`, defaults to `"ios"` if omitted) is supported on `PairVerifyRequest`, `PairedDevice`, and `deviceHello`.

### REST Endpoints (Bearer Auth)
- `GET /api/v1/chat/messages` → `{ "messages": [ChatMessage] }`
- `POST /api/v1/chat/messages` → accepts a `ChatMessage` JSON body, persists it locally (capped at 200 recent messages in `chat_history.json`), emits desktop notification & Tauri event, and returns `{ "ok": true, "messageId": "...", "deliveredAt": 1766830000000 }`.

### JSON Models
```json
{
  "id": "uuid-v4",
  "sender": "pc",            // "pc" | "mobile"
  "senderName": "Studio PC",
  "text": "Check out https://example.com",
  "timestamp": 1766830000000,
  "delivered": true,
  "attachment": {
    "transferId": "tx-uuid",
    "fileName": "photo.jpg",
    "mimeType": "image/jpeg",
    "sizeBytes": 245120,
    "downloadPath": "/api/v1/transfers/tx-uuid/download",
    "localPath": null,
    "thumbnailBase64": "<optional compact JPEG base64 <= 320px>"
  }
}
```
File attachments reuse the existing chunked/single-shot transfer upload and `/api/v1/transfers/{transferId}/download` endpoints.

---

## 5.2 Android Phone Link Parity Extension (v1.2, Backward-Compatible)

Android companions may advertise optional runtime capabilities on `deviceHello` and `deviceStatus`:

```json
"capabilities": {
  "notifications": true,
  "sms": true,
  "screenMirror": true,
  "remoteTouch": true,
  "foregroundService": true
}
```

### Notification Sync & Inline Reply (`NotificationListenerService` + `RemoteInput`)

| `type` | Direction | Fields |
| :--- | :--- | :--- |
| `notificationSync` | Android → PC | `notifications: NotificationItem[]` |
| `notificationPosted` | Android → PC | `notification: NotificationItem` |
| `notificationRemoved` | Android → PC | `key: string` |
| `notificationReply` | PC → Android | `key: string`, `replyText: string` |
| `notificationReplyResult` | Android → PC | `key: string`, `ok: bool`, `error?: string` |
| `notificationDismiss` | PC → Android | `key: string` |
| `notificationRequestSync` | PC → Android | *(none)* |

`NotificationItem`:
```json
{
  "key": "0|com.whatsapp|1234|null|10291",
  "packageName": "com.whatsapp",
  "appName": "WhatsApp",
  "title": "Alex",
  "text": "Are we still meeting at 6?",
  "subText": "Messages",
  "timestamp": 1766830000000,
  "canReply": true,
  "replyLabel": "Reply",
  "iconBase64": "<optional 48x48 PNG base64>",
  "category": "msg",
  "isOngoing": false
}
```

### SMS Inbox & Sender (`Telephony` + `SmsManager`)

| `type` | Direction | Fields |
| :--- | :--- | :--- |
| `smsRequestThreads` | PC → Android | `limit?: u32` |
| `smsThreads` | Android → PC | `threads: SmsThread[]` |
| `smsRequestMessages` | PC → Android | `threadId: string`, `limit?: u32` |
| `smsMessages` | Android → PC | `threadId: string`, `messages: SmsMessage[]` |
| `smsSend` | PC → Android | `requestId: string`, `address: string`, `body: string` |
| `smsSendResult` | Android → PC | `requestId: string`, `address: string`, `ok: bool`, `error?: string`, `message?: SmsMessage` |
| `smsReceived` | Android → PC | `message: SmsMessage` |

`SmsThread`:
```json
{
  "threadId": "42",
  "address": "+15551234567",
  "contactName": "Mom",
  "snippet": "On my way!",
  "timestamp": 1766830000000,
  "unreadCount": 1,
  "messageCount": 18
}
```

`SmsMessage`:
```json
{
  "id": "1091",
  "threadId": "42",
  "address": "+15551234567",
  "contactName": "Mom",
  "body": "On my way!",
  "timestamp": 1766830000000,
  "direction": "incoming",   // "incoming" | "outgoing"
  "status": "received",      // "received" | "sending" | "sent" | "failed"
  "read": false
}
```

### Screen Mirroring & Remote Touch Control (`MediaProjection` + `AccessibilityService`)

Control messages over JSON WebSocket (`/api/v1/ws`):

| `type` | Direction | Fields |
| :--- | :--- | :--- |
| `mirrorStart` | PC → Android | `maxWidth?: u32`, `fps?: u32`, `quality?: u32` |
| `mirrorStop` | PC → Android | *(none)* |
| `mirrorState` | Android → PC | `active: bool`, `width: u32`, `height: u32`, `fps: u32`, `touchControlReady: bool`, `needsPermission: bool`, `error?: string` |
| `mirrorTouch` | PC → Android | `action` (`tap`/`longPress`/`swipe`), `x: f64`, `y: f64` (`0.0..1.0` normalized), `endX?: f64`, `endY?: f64`, `durationMs?: u64` |
| `mirrorKey` | PC → Android | `action` (`back`/`home`/`recents`/`notifications`/`quickSettings`/`lockScreen`/`enter`/`backspace`) |
| `mirrorText` | PC → Android | `text: string` |

Binary video frame format over `/api/v1/ws` (Android → PC):
```text
Offset  Size  Field
0       4     ASCII magic "CMIR" (0x43, 0x4D, 0x49, 0x52)
4       2     Frame width  (u16 big-endian)
6       2     Frame height (u16 big-endian)
8       2     Rotation deg (u16 big-endian: 0, 90, 180, 270)
10      N     Raw JPEG payload bytes
```

Localhost Windows proxy routes (authenticated via `localProxyToken` or paired Bearer token):
- `GET /api/v1/mirror/stream` — `multipart/x-mixed-replace; boundary=continuumframe` live MJPEG stream for the Tauri WebView.
- `GET /api/v1/mirror/snapshot` — Latest single frame as `image/jpeg` (`200 OK`), or `204 No Content` when inactive.

---

## 6. Security Properties Summary

1. **Zero Cloud Relay:** Traffic never leaves the local subnet; no third-party servers or accounts.
2. **Short-Lived Pairing PIN:** 6-digit random CSPRNG PIN, 5-min TTL, constant-time compare, 5-attempt/60s throttle.
3. **256-Bit Per-Device Bearer Token:** Stored locally on Windows (`paired_devices.json`) and iOS (`SharedStore` App Group / `UserDefaults`). Unpairing immediately revokes the token and drops active WebSocket sessions.
4. **Path Traversal & Scheme Hardening:** Uploaded filenames stripped of directory components and reserved OS names; URL handoff restricted strictly to `http://` and `https://`.
5. **Explicit Safety Gates:** Remote `lock`/`sleep` disabled by default unless toggled on in Windows settings.
6. **LAN Threat Model Note:** Because sideloaded iOS apps cannot install custom trusted root CAs without manual MDM/profile trust, v1 uses plain LAN HTTP/WS authenticated with bearer tokens. **Only use Continuum on trusted private home/studio Wi-Fi networks.** Future versions can layer Noise/TLS-PSK inside the WebSocket and HTTP streams.
