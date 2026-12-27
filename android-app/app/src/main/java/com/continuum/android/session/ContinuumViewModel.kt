package com.continuum.android.session

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import com.continuum.android.ContinuumApplication
import com.continuum.android.data.ContinuumPreferences
import com.continuum.android.network.ContinuumHttpClient
import com.continuum.android.protocol.AndroidCapabilities
import com.continuum.android.protocol.ChatMessage
import com.continuum.android.protocol.DiscoveredPC
import com.continuum.android.protocol.MirrorState
import com.continuum.android.protocol.PairingQRPayload
import com.continuum.android.protocol.TransferItem
import kotlinx.coroutines.flow.StateFlow

class ContinuumViewModel(application: Application) : AndroidViewModel(application) {
    private val controller: ContinuumSessionController = ContinuumApplication.getController(application)

    val httpClient: ContinuumHttpClient get() = controller.httpClient

    val preferences: StateFlow<ContinuumPreferences> get() = controller.preferences
    val connectionStatus: StateFlow<ConnectionStatus> get() = controller.connectionStatus
    val rttMs: StateFlow<Int?> get() = controller.rttMs
    val mediaServerPort: StateFlow<Int?> get() = controller.mediaServerPort
    val mediaPermissionGranted: StateFlow<Boolean> get() = controller.mediaPermissionGranted
    val capabilities: StateFlow<AndroidCapabilities> get() = controller.capabilities
    val mirrorState: StateFlow<MirrorState> get() = controller.mirrorState
    val pendingMirrorPermissionRequest: StateFlow<MirrorStartParams?> get() = controller.pendingMirrorPermissionRequest
    val discoveredPCs: StateFlow<List<DiscoveredPC>> get() = controller.discoveredPCs
    val isSearching: StateFlow<Boolean> get() = controller.isSearching
    val transfers: StateFlow<List<TransferItem>> get() = controller.transfers
    val chatMessages: StateFlow<List<ChatMessage>> get() = controller.chatMessages
    val unreadChatCount: StateFlow<Int> get() = controller.unreadChatCount
    val selectedTab: StateFlow<Int> get() = controller.selectedTab
    val incomingOffer: StateFlow<IncomingTransferOffer?> get() = controller.incomingOffer
    val lastClipboardPreview: StateFlow<String?> get() = controller.lastClipboardPreview
    val statusBanner: StateFlow<StatusBanner?> get() = controller.statusBanner
    val pendingShare: StateFlow<PendingSharePayload?> get() = controller.pendingShare
    val isPairing: StateFlow<Boolean> get() = controller.isPairing
    val isSendingChat: StateFlow<Boolean> get() = controller.isSendingChat

    fun onForeground() = controller.onForeground()
    fun onBackground() = controller.onBackground()
    fun refreshCapabilities() = controller.refreshCapabilities()
    fun refreshMediaPermissionAndServer() = controller.refreshMediaPermissionAndServer()
    fun selectTab(index: Int) = controller.selectTab(index)
    fun showBanner(message: String, isError: Boolean = false) = controller.showBanner(message, isError)
    fun refreshDiscovery() = controller.refreshDiscovery()
    fun pairWith(host: String, port: Int, pin: String) = controller.pairWith(host, port, pin)
    fun pairFromQr(payload: PairingQRPayload) = controller.pairFromQr(payload)
    fun unpair() = controller.unpair()
    fun sendClipboardToWindows() = controller.sendClipboardToWindows()
    fun fetchClipboardFromWindows() = controller.fetchClipboardFromWindows()
    fun openUrlOnWindows(rawUrl: String) = controller.openUrlOnWindows(rawUrl)
    fun sendFiles(uris: List<Uri>) = controller.sendFiles(uris)
    fun acceptIncomingOffer(offer: IncomingTransferOffer) = controller.acceptIncomingOffer(offer)
    fun declineIncomingOffer() = controller.declineIncomingOffer()
    fun sendChatMessage(text: String, attachmentUri: Uri? = null) = controller.sendChatMessage(text, attachmentUri)
    fun downloadChatAttachment(message: ChatMessage) = controller.downloadChatAttachment(message)
    fun clearChatHistory() = controller.clearChatHistory()
    fun sendMouseMove(dx: Double, dy: Double) = controller.sendMouseMove(dx, dy)
    fun sendMouseClick(button: String, action: String = "click") = controller.sendMouseClick(button, action)
    fun sendScroll(dx: Double, dy: Double) = controller.sendScroll(dx, dy)
    fun sendKey(key: String, modifiers: List<String> = emptyList()) = controller.sendKey(key, modifiers)
    fun sendRemoteText(text: String) = controller.sendRemoteText(text)
    fun sendMedia(command: String) = controller.sendMedia(command)
    fun sendPower(command: String) = controller.sendPower(command)
    fun setAutoAccept(enabled: Boolean) = controller.setAutoAccept(enabled)
    fun setKeepAwake(enabled: Boolean) = controller.setKeepAwake(enabled)
    fun setTrackpadSensitivity(value: Double) = controller.setTrackpadSensitivity(value)
    fun setNaturalScroll(enabled: Boolean) = controller.setNaturalScroll(enabled)
    fun setPersistentService(enabled: Boolean) = controller.setPersistentService(enabled)
    fun setPendingShare(payload: PendingSharePayload?) = controller.setPendingShare(payload)
    fun confirmPendingShareSendFiles() = controller.confirmPendingShareSendFiles()
    fun confirmPendingShareCopyClipboard() = controller.confirmPendingShareCopyClipboard()
    fun requestStartMirror() = controller.requestStartMirrorFromPhone()
    fun consumeMirrorPermissionRequest() = controller.consumeMirrorPermissionRequest()
    fun stopMirror() = controller.stopMirror()
    fun syncSmsThreads() = controller.syncSmsThreads()
}
