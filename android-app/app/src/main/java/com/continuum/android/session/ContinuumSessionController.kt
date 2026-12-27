package com.continuum.android.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.util.Base64
import com.continuum.android.data.ContinuumPreferences
import com.continuum.android.data.ContinuumStore
import com.continuum.android.media.LocalMediaHttpServer
import com.continuum.android.media.MediaStoreService
import com.continuum.android.network.ContinuumHttpClient
import com.continuum.android.network.NsdDiscoveryManager
import com.continuum.android.BuildConfig
import com.continuum.android.protocol.AndroidCapabilities
import com.continuum.android.protocol.ChatAttachment
import com.continuum.android.protocol.ChatMessage
import com.continuum.android.protocol.ClipboardPayload
import com.continuum.android.protocol.ContinuumFormat
import com.continuum.android.protocol.ContinuumProtocol
import com.continuum.android.protocol.DiscoveredPC
import com.continuum.android.protocol.MirrorState
import com.continuum.android.protocol.NotificationItem
import com.continuum.android.protocol.PairingQRPayload
import com.continuum.android.protocol.SmsMessage
import com.continuum.android.protocol.SmsMessagesWire
import com.continuum.android.protocol.SmsReceivedWire
import com.continuum.android.protocol.SmsSendResultWire
import com.continuum.android.protocol.TransferDirection
import com.continuum.android.protocol.TransferItem
import com.continuum.android.protocol.TransferStatus
import com.continuum.android.protocol.WsMessage
import com.continuum.android.service.ContinuumAccessibilityService
import com.continuum.android.service.ContinuumForegroundService
import com.continuum.android.service.ContinuumNotificationListenerService
import com.continuum.android.service.LocalNotificationHelper
import com.continuum.android.service.PermissionHelpers
import com.continuum.android.service.ScreenMirrorManager
import com.continuum.android.service.SmsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.util.UUID

enum class ConnectionStatus {
    UNPAIRED,
    CONNECTING,
    CONNECTED,
    DISCONNECTED
}

data class IncomingTransferOffer(
    val transferId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val downloadPath: String,
    val isFolderArchive: Boolean = false
)

data class PendingSharePayload(
    val text: String? = null,
    val url: String? = null,
    val uris: List<Uri> = emptyList()
)

data class StatusBanner(
    val text: String,
    val isError: Boolean = false,
    val id: Long = System.nanoTime()
)

data class MirrorStartParams(
    val maxWidth: Int = 540,
    val fps: Int = 15,
    val quality: Int = 65
)

class ContinuumSessionController(private val appContext: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val store = ContinuumStore(appContext)
    val httpClient = ContinuumHttpClient()
    val discovery = NsdDiscoveryManager(appContext)
    val smsRepository = SmsRepository(appContext)
    private val mediaStoreService = MediaStoreService(appContext)
    private val mediaServer = LocalMediaHttpServer(mediaStoreService) { _preferences.value.pairedPC?.token }

    private val screenMirrorManager = ScreenMirrorManager(
        context = appContext,
        onFrame = { packet -> sendBinary(packet) },
        onStateChanged = { active, w, h, fps, err ->
            val next = MirrorState(
                active = active,
                width = w,
                height = h,
                fps = fps,
                touchControlReady = PermissionHelpers.isAccessibilityEnabled(appContext),
                needsPermission = false,
                error = err
            )
            _mirrorState.value = next
            sendWs(WsMessage.mirrorState(next))
            if (!active) {
                ContinuumForegroundService.stopMediaProjection(appContext)
            }
        }
    )

    private val _preferences = MutableStateFlow(ContinuumPreferences())
    val preferences: StateFlow<ContinuumPreferences> = _preferences.asStateFlow()

    private val _connectionStatus = MutableStateFlow(ConnectionStatus.UNPAIRED)
    val connectionStatus: StateFlow<ConnectionStatus> = _connectionStatus.asStateFlow()

    private val _rttMs = MutableStateFlow<Int?>(null)
    val rttMs: StateFlow<Int?> = _rttMs.asStateFlow()

    private val _mediaServerPort = MutableStateFlow<Int?>(null)
    val mediaServerPort: StateFlow<Int?> = _mediaServerPort.asStateFlow()

    private val _mediaPermissionGranted = MutableStateFlow(PermissionHelpers.hasMediaPermission(appContext))
    val mediaPermissionGranted: StateFlow<Boolean> = _mediaPermissionGranted.asStateFlow()

    private val _capabilities = MutableStateFlow(buildCapabilities())
    val capabilities: StateFlow<AndroidCapabilities> = _capabilities.asStateFlow()

    private val _mirrorState = MutableStateFlow(MirrorState())
    val mirrorState: StateFlow<MirrorState> = _mirrorState.asStateFlow()

    private val _pendingMirrorPermissionRequest = MutableStateFlow<MirrorStartParams?>(null)
    val pendingMirrorPermissionRequest: StateFlow<MirrorStartParams?> = _pendingMirrorPermissionRequest.asStateFlow()

    val discoveredPCs: StateFlow<List<DiscoveredPC>> = discovery.discoveredPCs
    val isSearching: StateFlow<Boolean> = discovery.isSearching

    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val _chatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages.asStateFlow()

    private val _unreadChatCount = MutableStateFlow(0)
    val unreadChatCount: StateFlow<Int> = _unreadChatCount.asStateFlow()

    private val _selectedTab = MutableStateFlow(0)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    private val _incomingOffer = MutableStateFlow<IncomingTransferOffer?>(null)
    val incomingOffer: StateFlow<IncomingTransferOffer?> = _incomingOffer.asStateFlow()

    private val _lastClipboardPreview = MutableStateFlow<String?>(null)
    val lastClipboardPreview: StateFlow<String?> = _lastClipboardPreview.asStateFlow()

    private val _statusBanner = MutableStateFlow<StatusBanner?>(null)
    val statusBanner: StateFlow<StatusBanner?> = _statusBanner.asStateFlow()

    private val _pendingShare = MutableStateFlow<PendingSharePayload?>(null)
    val pendingShare: StateFlow<PendingSharePayload?> = _pendingShare.asStateFlow()

    private val _isPairing = MutableStateFlow(false)
    val isPairing: StateFlow<Boolean> = _isPairing.asStateFlow()

    private val _isSendingChat = MutableStateFlow(false)
    val isSendingChat: StateFlow<Boolean> = _isSendingChat.asStateFlow()

    private val progressThrottler = TransferProgressThrottler(100L)
    private val wsProgressThrottler = TransferProgressThrottler(120L)
    private val transferSemaphore = Semaphore(permits = 3)
    private var lastIncomingClipboardText: String? = null
    private var lastIncomingClipboardAtMs: Long = 0L

    @Volatile
    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var bannerJob: Job? = null
    private var deviceId: String = ""
    private var initialized = false
    private var shouldMaintainSocket = true
    private var reconnectAttempt = 0
    private var isForeground = false

    private val deviceDisplayName: String
        get() = listOfNotNull(Build.MANUFACTURER?.replaceFirstChar(Char::uppercase), Build.MODEL)
            .joinToString(" ")
            .ifBlank { "Android Device" }

    init {
        LocalNotificationHelper.ensureChannels(appContext)
        scope.launch {
            deviceId = store.getOrCreateDeviceId()
            val initial = store.preferencesFlow.first()
            _preferences.value = initial
            _chatMessages.value = initial.chatMessages.sortedBy { it.timestamp }
            initialized = true
            refreshCapabilities()
            if (initial.pairedPC != null) {
                if (initial.persistentServiceEnabled) {
                    ContinuumForegroundService.start(appContext)
                }
                if (PermissionHelpers.hasMediaPermission(appContext)) {
                    startMediaServer()
                }
                connectWebSocket()
            } else {
                _connectionStatus.value = ConnectionStatus.UNPAIRED
            }

            store.preferencesFlow.collect { prefs ->
                _preferences.value = prefs
            }
        }
        scope.launch {
            discovery.discoveredPCs.collect { pcs ->
                val paired = _preferences.value.pairedPC ?: return@collect
                val match = pcs.firstOrNull { !it.pcId.isNullOrBlank() && it.pcId == paired.pcId } ?: return@collect
                if (match.host != paired.host || match.port != paired.port) {
                    val updated = paired.copy(host = match.host, port = match.port, pcName = match.name)
                    store.savePairedPC(updated)
                    _preferences.value = _preferences.value.copy(pairedPC = updated)
                    if (shouldMaintainSocket) {
                        reconnectAttempt = 0
                        connectWebSocket()
                    }
                }
            }
        }
        discovery.start()
    }

    fun buildCapabilities(): AndroidCapabilities {
        return AndroidCapabilities(
            notifications = PermissionHelpers.isNotificationListenerEnabled(appContext),
            sms = PermissionHelpers.hasSmsPermissions(appContext),
            screenMirror = BuildConfig.FULL_EDITION,
            remoteTouch = PermissionHelpers.isAccessibilityEnabled(appContext),
            foregroundService = ContinuumForegroundService.isRunning || _preferences.value.persistentServiceEnabled,
            edition = if (BuildConfig.FULL_EDITION) "full" else "standard"
        )
    }

    fun refreshCapabilities() {
        _mediaPermissionGranted.value = PermissionHelpers.hasMediaPermission(appContext)
        val caps = buildCapabilities()
        _capabilities.value = caps
        _mirrorState.value = _mirrorState.value.copy(touchControlReady = caps.remoteTouch)
        sendDeviceStatus()
    }

    fun onAccessibilityChanged(enabled: Boolean) {
        val next = _mirrorState.value.copy(touchControlReady = enabled)
        _mirrorState.value = next
        sendWs(WsMessage.mirrorState(next))
        refreshCapabilities()
    }

    fun ensureStartedForService() {
        if (!initialized) return
        shouldMaintainSocket = true
        if (_preferences.value.pairedPC != null) {
            if (PermissionHelpers.hasMediaPermission(appContext) && !mediaServer.isRunning) {
                startMediaServer()
            }
            if (_connectionStatus.value != ConnectionStatus.CONNECTED &&
                _connectionStatus.value != ConnectionStatus.CONNECTING
            ) {
                connectWebSocket()
            }
        }
        refreshCapabilities()
    }

    fun onForeground() {
        isForeground = true
        shouldMaintainSocket = true
        refreshCapabilities()
        discovery.start()
        if (_preferences.value.pairedPC != null) {
            if (_preferences.value.persistentServiceEnabled && !ContinuumForegroundService.isRunning) {
                ContinuumForegroundService.start(appContext)
            }
            if (_mediaPermissionGranted.value && !mediaServer.isRunning) {
                startMediaServer()
            }
            if (_connectionStatus.value != ConnectionStatus.CONNECTED &&
                _connectionStatus.value != ConnectionStatus.CONNECTING
            ) {
                connectWebSocket()
            }
        }
        sendDeviceStatus()
    }

    fun onBackground() {
        isForeground = false
        discovery.stop()
        // Keep WebSocket & MediaStore HTTP server alive when the 24/7 Foreground Service is active.
        if (!_preferences.value.persistentServiceEnabled && !_mirrorState.value.active) {
            stopMediaServer()
        }
        sendDeviceStatus()
    }

    fun refreshMediaPermissionAndServer() {
        val granted = PermissionHelpers.hasMediaPermission(appContext)
        _mediaPermissionGranted.value = granted
        if (granted && _preferences.value.pairedPC != null && !mediaServer.isRunning) {
            startMediaServer()
        } else if (!granted && mediaServer.isRunning) {
            stopMediaServer()
        }
        refreshCapabilities()
    }

    private fun startMediaServer() {
        val port = mediaServer.start(0)
        _mediaServerPort.value = port
    }

    private fun stopMediaServer() {
        mediaServer.stop()
        _mediaServerPort.value = null
    }

    fun selectTab(index: Int) {
        _selectedTab.value = index
        if (index == 1) {
            _unreadChatCount.value = 0
        }
    }

    fun showBanner(message: String, isError: Boolean = false) {
        _statusBanner.value = StatusBanner(message, isError)
        bannerJob?.cancel()
        bannerJob = scope.launch {
            delay(3200)
            _statusBanner.value = null
        }
    }

    fun refreshDiscovery() {
        discovery.start()
        showBanner("Scanning local Wi-Fi for Windows PCs…")
    }

    fun pairWith(host: String, port: Int, pin: String) {
        val trimmedHost = host.trim()
        val trimmedPin = pin.trim()
        if (trimmedHost.isEmpty() || trimmedPin.length != 6 || !trimmedPin.all(Char::isDigit)) {
            showBanner("Enter a valid LAN host and 6-digit PIN.", isError = true)
            return
        }
        scope.launch {
            _isPairing.value = true
            try {
                if (deviceId.isBlank()) deviceId = store.getOrCreateDeviceId()
                val paired = httpClient.verifyPairing(
                    host = trimmedHost,
                    port = port,
                    pin = trimmedPin,
                    deviceId = deviceId,
                    deviceName = deviceDisplayName,
                    deviceModel = Build.MODEL ?: "Android",
                    androidVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString()
                )
                store.savePairedPC(paired)
                _preferences.value = _preferences.value.copy(pairedPC = paired)
                if (_preferences.value.persistentServiceEnabled) {
                    ContinuumForegroundService.start(appContext)
                }
                if (PermissionHelpers.hasMediaPermission(appContext)) {
                    startMediaServer()
                }
                shouldMaintainSocket = true
                reconnectAttempt = 0
                connectWebSocket()
                showBanner("Paired with ${paired.pcName}")
            } catch (e: Throwable) {
                showBanner("Pairing failed: ${e.message ?: "unknown error"}", isError = true)
            } finally {
                _isPairing.value = false
            }
        }
    }

    fun pairFromQr(payload: PairingQRPayload) {
        pairWith(payload.host, payload.port, payload.pin)
    }

    fun unpair() {
        scope.launch {
            shouldMaintainSocket = false
            reconnectJob?.cancel()
            heartbeatJob?.cancel()
            stopMirror()
            ContinuumForegroundService.stop(appContext)
            webSocket?.close(1000, "Unpaired")
            webSocket = null
            stopMediaServer()
            store.savePairedPC(null)
            _preferences.value = _preferences.value.copy(pairedPC = null)
            _connectionStatus.value = ConnectionStatus.UNPAIRED
            _rttMs.value = null
            showBanner("Unpaired from Windows PC")
        }
    }

    private fun connectWebSocket() {
        val pc = _preferences.value.pairedPC ?: run {
            _connectionStatus.value = ConnectionStatus.UNPAIRED
            return
        }
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        webSocket?.cancel()
        _connectionStatus.value = ConnectionStatus.CONNECTING

        val req = Request.Builder().url(pc.wsUrl).build()
        webSocket = httpClient.okHttp.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (this@ContinuumSessionController.webSocket !== webSocket) return
                reconnectAttempt = 0
                _connectionStatus.value = ConnectionStatus.CONNECTED
                sendDeviceHello()
                startHeartbeat()
                ContinuumNotificationListenerService.instance?.syncAllActiveNotifications()
                syncSmsThreads()
                scope.launch {
                    runCatching { httpClient.fetchChatMessages(pc) }.onSuccess { msgs ->
                        mergeChatHistory(msgs)
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (this@ContinuumSessionController.webSocket !== webSocket) return
                handleIncomingWsText(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (this@ContinuumSessionController.webSocket !== webSocket) return
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (this@ContinuumSessionController.webSocket !== webSocket) return
                heartbeatJob?.cancel()
                if (_preferences.value.pairedPC != null) {
                    _connectionStatus.value = ConnectionStatus.DISCONNECTED
                    scheduleReconnect()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (this@ContinuumSessionController.webSocket !== webSocket) return
                heartbeatJob?.cancel()
                if (_preferences.value.pairedPC != null) {
                    _connectionStatus.value = ConnectionStatus.DISCONNECTED
                    scheduleReconnect()
                }
            }
        })
    }

    private fun scheduleReconnect() {
        if (!shouldMaintainSocket || _preferences.value.pairedPC == null) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(6)
            val delayMs = (1000L * (1 shl (reconnectAttempt - 1))).coerceAtMost(30_000L) + (0L..500L).random()
            delay(delayMs)
            if (isActive && _preferences.value.pairedPC != null) {
                connectWebSocket()
            }
        }
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                sendWs(WsMessage.ping())
                delay(10_000L)
            }
        }
    }

    private fun sendWs(message: WsMessage): Boolean {
        val ws = webSocket ?: return false
        return ws.send(ContinuumProtocol.json.encodeToString(message))
    }

    private fun sendRawJson(json: String): Boolean {
        val ws = webSocket ?: return false
        return ws.send(json)
    }

    private fun sendBinary(bytes: ByteArray): Boolean {
        val ws = webSocket ?: return false
        return ws.send(ByteString.of(*bytes))
    }

    private fun batteryInfo(): Pair<Int, String> {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else 100
        val state = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
            BatteryManager.BATTERY_STATUS_FULL -> "full"
            else -> "unplugged"
        }
        return pct to state
    }

    private fun sendDeviceHello() {
        val (pct, state) = batteryInfo()
        val id = deviceId.ifBlank { UUID.randomUUID().toString() }
        sendWs(
            WsMessage.deviceHello(
                deviceId = id,
                deviceName = deviceDisplayName,
                deviceModel = Build.MODEL ?: "Android",
                osVersion = "Android ${Build.VERSION.RELEASE}",
                batteryLevel = pct,
                batteryState = state,
                mediaPort = _mediaServerPort.value,
                mediaServerActive = mediaServer.isRunning,
                capabilities = buildCapabilities()
            )
        )
    }

    private fun sendDeviceStatus() {
        val (pct, state) = batteryInfo()
        sendWs(
            WsMessage.deviceStatus(
                batteryLevel = pct,
                batteryState = state,
                mediaPort = _mediaServerPort.value,
                mediaServerActive = mediaServer.isRunning,
                capabilities = buildCapabilities()
            )
        )
    }

    // Notification callbacks
    fun onNotificationsSynced(items: List<NotificationItem>) {
        sendWs(WsMessage.notificationSync(items))
    }

    fun onNotificationPosted(item: NotificationItem) {
        sendWs(WsMessage.notificationPosted(item))
    }

    fun onNotificationRemoved(key: String) {
        sendWs(WsMessage.notificationRemoved(key))
    }

    // SMS callbacks & sync
    fun syncSmsThreads(limit: Int = 50) {
        if (!PermissionHelpers.hasSmsPermissions(appContext)) return
        scope.launch(Dispatchers.IO) {
            val threads = smsRepository.listThreads(limit)
            sendWs(WsMessage.smsThreads(threads))
        }
    }

    private fun syncSmsMessages(threadId: String, limit: Int = 80) {
        if (!PermissionHelpers.hasSmsPermissions(appContext)) return
        scope.launch(Dispatchers.IO) {
            val msgs = smsRepository.listMessages(threadId, limit)
            val wire = SmsMessagesWire(threadId = threadId, messages = msgs)
            sendRawJson(ContinuumProtocol.json.encodeToString(wire))
        }
    }

    fun onIncomingSms(message: SmsMessage) {
        val wire = SmsReceivedWire(message = message)
        sendRawJson(ContinuumProtocol.json.encodeToString(wire))
        syncSmsThreads()
    }

    // Screen Mirroring callbacks & controls
    fun requestStartMirrorFromPhone(params: MirrorStartParams = MirrorStartParams()) {
        _pendingMirrorPermissionRequest.value = params
    }

    fun consumeMirrorPermissionRequest() {
        _pendingMirrorPermissionRequest.value = null
    }

    fun startMirrorWithProjection(
        projection: MediaProjection,
        maxWidth: Int,
        fps: Int,
        quality: Int
    ) {
        screenMirrorManager.start(projection, maxWidth = maxWidth, fps = fps, quality = quality)
    }

    fun onMirrorPermissionDenied(reason: String) {
        val next = MirrorState(
            active = false,
            width = 0,
            height = 0,
            fps = 0,
            touchControlReady = PermissionHelpers.isAccessibilityEnabled(appContext),
            needsPermission = false,
            error = reason
        )
        _mirrorState.value = next
        sendWs(WsMessage.mirrorState(next))
        showBanner(reason, isError = true)
    }

    fun stopMirror() {
        screenMirrorManager.stop()
        val next = _mirrorState.value.copy(active = false, needsPermission = false, error = null)
        _mirrorState.value = next
        sendWs(WsMessage.mirrorState(next))
    }

    private fun handleIncomingWsText(raw: String) {
        val msg = runCatching { ContinuumProtocol.json.decodeFromString<WsMessage>(raw) }.getOrNull() ?: return
        when (msg.type) {
            "pong" -> {
                val ts = msg.timestamp ?: return
                _rttMs.value = (System.currentTimeMillis() - ts).coerceAtLeast(1L).toInt()
            }

            "clipboardSync" -> {
                if (msg.kind == "text" && !msg.text.isNullOrEmpty()) {
                    applyLocalClipboardText(msg.text)
                    _lastClipboardPreview.value = msg.text.take(160)
                    showBanner("Clipboard synced from Windows")
                } else if (msg.kind == "image" && !msg.imageBase64.isNullOrEmpty()) {
                    _lastClipboardPreview.value = "[Image received from Windows]"
                    showBanner("Image clipboard received")
                }
            }

            "openUrl" -> {
                val target = msg.url ?: return
                runCatching {
                    appContext.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.onFailure { showBanner("Could not open URL: $target", isError = true) }
            }

            "transferOffer" -> {
                val txId = msg.transferId ?: return
                val fileName = msg.fileName ?: "download.bin"
                val dlPath = msg.downloadPath ?: "/api/v1/transfers/$txId/download"
                val offer = IncomingTransferOffer(
                    transferId = txId,
                    fileName = fileName,
                    mimeType = msg.mimeType ?: "application/octet-stream",
                    sizeBytes = msg.sizeBytes ?: 0L,
                    downloadPath = dlPath,
                    isFolderArchive = msg.isFolderArchive ?: false
                )
                if (!isForeground) {
                    LocalNotificationHelper.notifyIncomingTransferOffer(
                        appContext,
                        fileName,
                        ContinuumFormat.bytes(offer.sizeBytes)
                    )
                }
                if (_preferences.value.autoAcceptTransfers) acceptIncomingOffer(offer)
                else _incomingOffer.value = offer
            }

            "chatMessage" -> {
                val chat = msg.message ?: return
                mergeSingleChatMessage(chat)
                if (chat.sender == "pc") {
                    sendWs(WsMessage.chatAck(chat.id))
                    if (_selectedTab.value != 1) _unreadChatCount.value += 1
                    val preview = chat.text.ifBlank { chat.attachment?.fileName ?: "Sent an attachment" }
                    showBanner("${chat.senderName}: $preview")
                    if (!isForeground) {
                        LocalNotificationHelper.notifyIncomingChat(appContext, chat.senderName, preview)
                    }
                }
            }

            "chatHistorySync" -> msg.messages?.let { mergeChatHistory(it) }
            "chatAck" -> msg.messageId?.let { markChatDelivered(it) }

            // Notifications (v1.2)
            "notificationRequestSync" -> {
                if (!BuildConfig.FULL_EDITION) {
                    sendWs(
                        WsMessage.notificationReplyResult(
                            msg.key ?: "sync",
                            false,
                            "Notification mirroring requires Continuum-Android-FullSMS.apk (installed via ADB)."
                        )
                    )
                } else {
                    ContinuumNotificationListenerService.instance?.syncAllActiveNotifications()
                }
            }

            "notificationReply" -> {
                val key = msg.key ?: return
                val text = msg.replyText ?: return
                if (!BuildConfig.FULL_EDITION) {
                    sendWs(
                        WsMessage.notificationReplyResult(
                            key,
                            false,
                            "Notification mirroring requires Continuum-Android-FullSMS.apk (installed via ADB)."
                        )
                    )
                } else {
                    val listener = ContinuumNotificationListenerService.instance
                    if (listener == null) {
                        sendWs(WsMessage.notificationReplyResult(key, false, "Notification Access disabled on Android."))
                    } else {
                        val (ok, err) = listener.replyToNotification(key, text)
                        sendWs(WsMessage.notificationReplyResult(key, ok, err))
                    }
                }
            }

            "notificationDismiss" -> {
                val key = msg.key ?: return
                ContinuumNotificationListenerService.instance?.dismissNotificationByKey(key)
            }

            // SMS (v1.2)
            "smsRequestThreads" -> syncSmsThreads(msg.limit ?: 50)
            "smsRequestMessages" -> {
                val tid = msg.threadId ?: return
                syncSmsMessages(tid, msg.limit ?: 80)
            }

            "smsSend" -> {
                val reqId = msg.requestId ?: UUID.randomUUID().toString()
                val address = msg.address ?: return
                val body = msg.body ?: return
                scope.launch(Dispatchers.IO) {
                    // Standard (Play-Protect-friendly) builds ship without SMS permissions; sendSms
                    // fails with a clear SecurityException that is relayed to Windows.
                    val result = smsRepository.sendSms(address, body)
                    val wire = if (result.isSuccess) {
                        SmsSendResultWire(
                            requestId = reqId,
                            address = address,
                            ok = true,
                            message = result.getOrNull()
                        )
                    } else {
                        SmsSendResultWire(
                            requestId = reqId,
                            address = address,
                            ok = false,
                            error = result.exceptionOrNull()?.message ?: "SMS send failed"
                        )
                    }
                    sendRawJson(ContinuumProtocol.json.encodeToString(wire))
                    syncSmsThreads()
                }
            }

            // Screen Mirror & Remote Touch (v1.2)
            "mirrorStart" -> {
                if (!BuildConfig.FULL_EDITION) {
                    onMirrorPermissionDenied("Screen mirroring is only available in Continuum-Android-FullSMS.apk.")
                    return
                }
                val params = MirrorStartParams(
                    maxWidth = msg.maxWidth ?: 540,
                    fps = msg.fps ?: 15,
                    quality = msg.quality ?: 65
                )
                val waiting = _mirrorState.value.copy(
                    needsPermission = true,
                    touchControlReady = PermissionHelpers.isAccessibilityEnabled(appContext),
                    error = null
                )
                _mirrorState.value = waiting
                sendWs(WsMessage.mirrorState(waiting))
                _pendingMirrorPermissionRequest.value = params
                if (!isForeground) {
                    runCatching {
                        val launch = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
                            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        if (launch != null) appContext.startActivity(launch)
                    }
                }
            }

            "mirrorStop" -> stopMirror()

            "mirrorTouch" -> {
                val svc = ContinuumAccessibilityService.instance ?: return
                val x = msg.x ?: return
                val y = msg.y ?: return
                when (msg.action) {
                    "longPress" -> svc.performLongPress(x, y, msg.durationMs ?: 600L)
                    "swipe" -> svc.performSwipe(x, y, msg.endX ?: x, msg.endY ?: y, msg.durationMs ?: 220L)
                    else -> svc.performTap(x, y)
                }
            }

            "mirrorKey" -> {
                val action = msg.action ?: return
                ContinuumAccessibilityService.instance?.performGlobalKey(action)
            }

            "mirrorText" -> {
                val text = msg.text ?: return
                ContinuumAccessibilityService.instance?.performTextInput(text)
            }
        }
    }

    private fun applyLocalClipboardText(text: String) {
        lastIncomingClipboardText = text
        lastIncomingClipboardAtMs = System.currentTimeMillis()
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Continuum", text))
    }

    fun sendClipboardToWindows() {
        val pc = _preferences.value.pairedPC ?: run {
            showBanner("Pair with a Windows PC first.", isError = true)
            return
        }
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(appContext)?.toString()
        if (text.isNullOrBlank()) {
            showBanner("Android clipboard is empty.", isError = true)
            return
        }
        val payload = ClipboardPayload(kind = "text", text = text, sourceDevice = deviceDisplayName, timestamp = System.currentTimeMillis())
        _lastClipboardPreview.value = text.take(160)
        scope.launch {
            if (sendWs(WsMessage.clipboardSync(payload, deviceDisplayName))) {
                showBanner("Clipboard sent to Windows")
            } else {
                runCatching { httpClient.pushClipboard(payload, pc) }
                    .onSuccess { showBanner("Clipboard sent to Windows") }
                    .onFailure { showBanner("Clipboard failed: ${it.message}", isError = true) }
            }
        }
    }

    fun fetchClipboardFromWindows() {
        val pc = _preferences.value.pairedPC ?: run {
            showBanner("Pair with a Windows PC first.", isError = true)
            return
        }
        scope.launch {
            runCatching { httpClient.fetchClipboard(pc) }
                .onSuccess { clip ->
                    if (!clip.text.isNullOrEmpty()) {
                        applyLocalClipboardText(clip.text)
                        _lastClipboardPreview.value = clip.text.take(160)
                        showBanner("Copied Windows clipboard")
                    } else {
                        showBanner("Windows clipboard has no text.")
                    }
                }
                .onFailure { showBanner("Fetch failed: ${it.message}", isError = true) }
        }
    }

    fun openUrlOnWindows(rawUrl: String) {
        val pc = _preferences.value.pairedPC ?: run {
            showBanner("Pair with a Windows PC first.", isError = true)
            return
        }
        val normalized = rawUrl.trim().let {
            if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else "https://$it"
        }
        scope.launch {
            runCatching { httpClient.openUrlOnWindows(normalized, pc) }
                .onSuccess { showBanner("Opened URL on ${pc.pcName}") }
                .onFailure { showBanner("URL handoff failed: ${it.message}", isError = true) }
        }
    }

    fun sendFiles(uris: List<Uri>) {
        val pc = _preferences.value.pairedPC ?: run {
            showBanner("Pair with a Windows PC first.", isError = true)
            return
        }
        if (uris.isEmpty()) return

        data class QueuedUpload(val txId: String, val uri: Uri, val name: String, val size: Long, val mime: String)

        scope.launch {
            val queued = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val (name, size, mime) = httpClient.queryUriMeta(appContext, uri)
                    QueuedUpload(UUID.randomUUID().toString(), uri, name, size.coerceAtLeast(0L), mime)
                }
            }
            queued.forEach { item ->
                progressThrottler.shouldEmit(item.txId, TransferStatus.QUEUED, 0L, item.size)
                upsertTransfer(
                    TransferItem(
                        id = item.txId,
                        fileName = item.name,
                        mimeType = item.mime,
                        direction = TransferDirection.UPLOAD,
                        totalBytes = item.size,
                        status = TransferStatus.QUEUED
                    )
                )
            }

            queued.forEach { item ->
                scope.launch {
                    transferSemaphore.withPermit {
                        var lastDone = 0L
                        var lastTotal = item.size
                        if (progressThrottler.shouldEmit(item.txId, TransferStatus.IN_PROGRESS, 0L, lastTotal)) {
                            updateTransfer(item.txId) { it.copy(status = TransferStatus.IN_PROGRESS) }
                        }
                        if (wsProgressThrottler.shouldEmit(item.txId, TransferStatus.IN_PROGRESS, 0L, lastTotal)) {
                            sendWs(WsMessage.transferProgress(item.txId, "upload", 0L, lastTotal, 0.0, "inProgress"))
                        }

                        runCatching {
                            httpClient.uploadUri(appContext, item.uri, pc, item.txId) { done, total, speed ->
                                lastDone = done
                                lastTotal = total.coerceAtLeast(lastTotal)
                                if (progressThrottler.shouldEmit(item.txId, TransferStatus.IN_PROGRESS, done, lastTotal)) {
                                    updateTransfer(item.txId) {
                                        it.copy(
                                            bytesTransferred = done,
                                            totalBytes = lastTotal,
                                            speedBytesPerSec = speed,
                                            status = TransferStatus.IN_PROGRESS
                                        )
                                    }
                                }
                                if (wsProgressThrottler.shouldEmit(item.txId, TransferStatus.IN_PROGRESS, done, lastTotal)) {
                                    sendWs(WsMessage.transferProgress(item.txId, "upload", done, lastTotal, speed, "inProgress"))
                                }
                            }
                        }.onSuccess { resp ->
                            val finalBytes = resp.sizeBytes.coerceAtLeast(lastTotal)
                            progressThrottler.shouldEmit(item.txId, TransferStatus.COMPLETED, finalBytes, finalBytes)
                            wsProgressThrottler.shouldEmit(item.txId, TransferStatus.COMPLETED, finalBytes, finalBytes)
                            updateTransfer(item.txId) {
                                it.copy(
                                    bytesTransferred = resp.sizeBytes,
                                    totalBytes = finalBytes,
                                    speedBytesPerSec = 0.0,
                                    status = TransferStatus.COMPLETED
                                )
                            }
                            sendWs(WsMessage.transferProgress(item.txId, "upload", resp.sizeBytes, finalBytes, 0.0, "completed"))
                            showBanner("Sent ${resp.savedFileName}")
                            if (!isForeground) {
                                LocalNotificationHelper.notifyTransferCompleted(appContext, resp.savedFileName)
                            }
                        }.onFailure { err ->
                            val reason = err.message ?: "Upload failed"
                            progressThrottler.shouldEmit(item.txId, TransferStatus.FAILED, lastDone, lastTotal)
                            wsProgressThrottler.shouldEmit(item.txId, TransferStatus.FAILED, lastDone, lastTotal)
                            updateTransfer(item.txId) {
                                it.copy(
                                    bytesTransferred = lastDone,
                                    totalBytes = lastTotal,
                                    speedBytesPerSec = 0.0,
                                    status = TransferStatus.FAILED,
                                    error = reason
                                )
                            }
                            sendWs(WsMessage.transferProgress(item.txId, "upload", lastDone, lastTotal, 0.0, "failed", error = reason))
                            httpClient.abortUpload(item.txId, reason, pc)
                            showBanner("Upload failed: $reason", isError = true)
                            if (!isForeground) {
                                LocalNotificationHelper.notifyTransferFailed(appContext, item.name, reason)
                            }
                        }
                    }
                }
            }
        }
    }

    fun acceptIncomingOffer(offer: IncomingTransferOffer) {
        val pc = _preferences.value.pairedPC ?: return
        _incomingOffer.value = null
        scope.launch {
            var lastDone = 0L
            var lastTotal = offer.sizeBytes.coerceAtLeast(0L)
            progressThrottler.shouldEmit(offer.transferId, TransferStatus.IN_PROGRESS, 0L, lastTotal)
            wsProgressThrottler.shouldEmit(offer.transferId, TransferStatus.IN_PROGRESS, 0L, lastTotal)
            upsertTransfer(
                TransferItem(
                    id = offer.transferId,
                    fileName = offer.fileName,
                    mimeType = offer.mimeType,
                    direction = TransferDirection.DOWNLOAD,
                    totalBytes = lastTotal,
                    status = TransferStatus.IN_PROGRESS,
                    isFolderArchive = offer.isFolderArchive,
                    downloadPath = offer.downloadPath
                )
            )
            sendWs(WsMessage.transferProgress(offer.transferId, "download", 0L, lastTotal, 0.0, "inProgress"))
            runCatching {
                httpClient.downloadToDownloads(
                    appContext,
                    offer.downloadPath,
                    offer.fileName,
                    offer.mimeType,
                    pc
                ) { done, total, speed ->
                    lastDone = done
                    lastTotal = total.coerceAtLeast(lastTotal)
                    if (progressThrottler.shouldEmit(offer.transferId, TransferStatus.IN_PROGRESS, done, lastTotal)) {
                        updateTransfer(offer.transferId) {
                            it.copy(
                                bytesTransferred = done,
                                totalBytes = lastTotal,
                                speedBytesPerSec = speed,
                                status = TransferStatus.IN_PROGRESS
                            )
                        }
                    }
                    if (wsProgressThrottler.shouldEmit(offer.transferId, TransferStatus.IN_PROGRESS, done, lastTotal)) {
                        sendWs(WsMessage.transferProgress(offer.transferId, "download", done, lastTotal, speed, "inProgress"))
                    }
                }
            }.onSuccess { savedUri ->
                val finalBytes = lastTotal.coerceAtLeast(lastDone)
                progressThrottler.shouldEmit(offer.transferId, TransferStatus.COMPLETED, finalBytes, finalBytes)
                wsProgressThrottler.shouldEmit(offer.transferId, TransferStatus.COMPLETED, finalBytes, finalBytes)
                updateTransfer(offer.transferId) {
                    it.copy(
                        bytesTransferred = finalBytes,
                        totalBytes = finalBytes,
                        speedBytesPerSec = 0.0,
                        status = TransferStatus.COMPLETED,
                        savedUri = savedUri
                    )
                }
                sendWs(WsMessage.transferProgress(offer.transferId, "download", finalBytes, finalBytes, 0.0, "completed"))
                showBanner("Saved ${offer.fileName} to Downloads/Continuum")
                if (!isForeground) {
                    LocalNotificationHelper.notifyTransferCompleted(appContext, offer.fileName)
                }
            }.onFailure { err ->
                val reason = err.message ?: "Download failed"
                progressThrottler.shouldEmit(offer.transferId, TransferStatus.FAILED, lastDone, lastTotal)
                wsProgressThrottler.shouldEmit(offer.transferId, TransferStatus.FAILED, lastDone, lastTotal)
                updateTransfer(offer.transferId) {
                    it.copy(
                        bytesTransferred = lastDone,
                        totalBytes = lastTotal,
                        speedBytesPerSec = 0.0,
                        status = TransferStatus.FAILED,
                        error = reason
                    )
                }
                sendWs(WsMessage.transferProgress(offer.transferId, "download", lastDone, lastTotal, 0.0, "failed", error = reason))
                showBanner("Download failed: $reason", isError = true)
                if (!isForeground) {
                    LocalNotificationHelper.notifyTransferFailed(appContext, offer.fileName, reason)
                }
            }
        }
    }

    fun declineIncomingOffer() {
        _incomingOffer.value = null
    }

    fun sendChatMessage(text: String, attachmentUri: Uri? = null) {
        val pc = _preferences.value.pairedPC ?: run {
            showBanner("Pair with a Windows PC first.", isError = true)
            return
        }
        val cleanText = text.trim()
        if (cleanText.isEmpty() && attachmentUri == null) return

        scope.launch {
            _isSendingChat.value = true
            try {
                var attachment: ChatAttachment? = null
                if (attachmentUri != null) {
                    val (name, size, mime) = httpClient.queryUriMeta(appContext, attachmentUri)
                    val txId = UUID.randomUUID().toString()
                    val thumb = if (mime.startsWith("image/")) createThumbnailBase64(attachmentUri) else null
                    val uploaded = httpClient.uploadUri(appContext, attachmentUri, pc, txId)
                    attachment = ChatAttachment(
                        transferId = txId,
                        fileName = name,
                        mimeType = mime,
                        sizeBytes = if (uploaded.sizeBytes > 0) uploaded.sizeBytes else size.coerceAtLeast(0L),
                        downloadPath = null,
                        localPath = attachmentUri.toString(),
                        thumbnailBase64 = thumb
                    )
                }
                val msg = ChatMessage(
                    sender = "mobile",
                    senderName = deviceDisplayName,
                    text = cleanText,
                    timestamp = System.currentTimeMillis(),
                    delivered = false,
                    attachment = attachment
                )
                mergeSingleChatMessage(msg)
                if (!sendWs(WsMessage.chatMessage(msg))) {
                    runCatching { httpClient.postChatMessage(msg, pc) }
                        .onSuccess { markChatDelivered(msg.id) }
                        .onFailure { showBanner("Message queued locally: ${it.message}", isError = true) }
                }
            } catch (e: Throwable) {
                showBanner("Send failed: ${e.message}", isError = true)
            } finally {
                _isSendingChat.value = false
            }
        }
    }

    fun downloadChatAttachment(message: ChatMessage) {
        val pc = _preferences.value.pairedPC ?: return
        val att = message.attachment ?: return
        val path = att.downloadPath ?: return
        scope.launch {
            runCatching {
                httpClient.downloadToDownloads(appContext, path, att.fileName, att.mimeType, pc)
            }.onSuccess {
                showBanner("Saved ${att.fileName} to Downloads/Continuum")
            }.onFailure {
                showBanner("Save failed: ${it.message}", isError = true)
            }
        }
    }

    fun clearChatHistory() {
        _chatMessages.value = emptyList()
        scope.launch { store.saveChatMessages(emptyList()) }
        showBanner("Chat history cleared")
    }

    private fun mergeSingleChatMessage(incoming: ChatMessage) {
        val list = _chatMessages.value.toMutableList()
        val idx = list.indexOfFirst { it.id == incoming.id }
        if (idx >= 0) {
            val prev = list[idx]
            list[idx] = incoming.copy(delivered = prev.delivered || incoming.delivered)
        } else {
            list.add(incoming)
        }
        val sorted = list.sortedBy { it.timestamp }.takeLast(200)
        _chatMessages.value = sorted
        scope.launch { store.saveChatMessages(sorted) }
    }

    private fun mergeChatHistory(incoming: List<ChatMessage>) {
        if (incoming.isEmpty()) return
        val map = _chatMessages.value.associateBy { it.id }.toMutableMap()
        incoming.forEach { msg ->
            val prev = map[msg.id]
            map[msg.id] = if (prev == null) msg else msg.copy(delivered = prev.delivered || msg.delivered)
        }
        val sorted = map.values.sortedBy { it.timestamp }.takeLast(200)
        _chatMessages.value = sorted
        scope.launch { store.saveChatMessages(sorted) }
    }

    private fun markChatDelivered(messageId: String) {
        val updated = _chatMessages.value.map {
            if (it.id == messageId) it.copy(delivered = true) else it
        }
        _chatMessages.value = updated
        scope.launch { store.saveChatMessages(updated) }
    }

    private suspend fun createThumbnailBase64(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appContext.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxDim / sample > 640) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = appContext.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@runCatching null
            val scale = (320f / maxOf(decoded.width, decoded.height)).coerceAtMost(1f)
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else decoded
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 72, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    // Remote input actions
    fun sendMouseMove(dx: Double, dy: Double) {
        val sens = _preferences.value.trackpadSensitivity
        sendWs(WsMessage.mouseMove(dx * sens, dy * sens))
    }

    fun sendMouseClick(button: String, action: String = "click") {
        sendWs(WsMessage.mouseClick(button, action))
    }

    fun sendScroll(dx: Double, dy: Double) {
        val sign = if (_preferences.value.naturalScroll) 1.0 else -1.0
        sendWs(WsMessage.scroll(dx * sign, dy * sign))
    }

    fun sendKey(key: String, modifiers: List<String> = emptyList()) {
        sendWs(WsMessage.remoteKey(key, modifiers))
    }

    fun sendRemoteText(text: String) {
        if (text.isEmpty()) return
        sendWs(WsMessage.remoteText(text))
    }

    fun sendMedia(command: String) {
        if (!sendWs(WsMessage.remoteMedia(command))) {
            _preferences.value.pairedPC?.let { pc ->
                scope.launch { runCatching { httpClient.sendRemoteAction(command, pc) } }
            }
        }
    }

    fun sendPower(command: String) {
        if (!sendWs(WsMessage.remotePower(command))) {
            _preferences.value.pairedPC?.let { pc ->
                scope.launch { runCatching { httpClient.sendRemoteAction(command, pc) } }
            }
        }
    }

    // Preferences
    fun setAutoAccept(enabled: Boolean) {
        scope.launch { store.setAutoAccept(enabled) }
    }

    fun setKeepAwake(enabled: Boolean) {
        scope.launch { store.setKeepAwake(enabled) }
    }

    fun setTrackpadSensitivity(value: Double) {
        scope.launch { store.setTrackpadSensitivity(value) }
    }

    fun setNaturalScroll(enabled: Boolean) {
        scope.launch { store.setNaturalScroll(enabled) }
    }

    fun setPersistentService(enabled: Boolean) {
        scope.launch {
            store.setPersistentService(enabled)
            if (enabled && _preferences.value.pairedPC != null) {
                ContinuumForegroundService.start(appContext)
            } else if (!enabled) {
                ContinuumForegroundService.stop(appContext)
            }
            refreshCapabilities()
        }
    }

    // Share Sheet Handling
    fun setPendingShare(payload: PendingSharePayload?) {
        _pendingShare.value = payload
    }

    fun confirmPendingShareSendFiles() {
        val payload = _pendingShare.value ?: return
        _pendingShare.value = null
        if (payload.uris.isNotEmpty()) {
            sendFiles(payload.uris)
            selectTab(2)
        } else if (payload.url != null) {
            openUrlOnWindows(payload.url)
        } else if (!payload.text.isNullOrBlank()) {
            sendChatMessage(payload.text)
            selectTab(1)
        }
    }

    fun confirmPendingShareCopyClipboard() {
        val payload = _pendingShare.value ?: return
        _pendingShare.value = null
        val content = payload.url ?: payload.text ?: return
        val pc = _preferences.value.pairedPC ?: return
        val clip = ClipboardPayload(kind = "text", text = content, sourceDevice = deviceDisplayName, timestamp = System.currentTimeMillis())
        scope.launch {
            if (!sendWs(WsMessage.clipboardSync(clip, deviceDisplayName))) {
                runCatching { httpClient.pushClipboard(clip, pc) }
            }
            showBanner("Shared text sent to Windows clipboard")
        }
    }

    private fun upsertTransfer(item: TransferItem) {
        val list = _transfers.value.toMutableList()
        val idx = list.indexOfFirst { it.id == item.id }
        if (idx >= 0) list[idx] = item else list.add(0, item)
        _transfers.value = list
    }

    private fun updateTransfer(id: String, transform: (TransferItem) -> TransferItem) {
        _transfers.value = _transfers.value.map { if (it.id == id) transform(it) else it }
    }
}
