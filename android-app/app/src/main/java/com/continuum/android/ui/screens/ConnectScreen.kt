package com.continuum.android.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPasteGo
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.continuum.android.BuildConfig
import com.continuum.android.protocol.DiscoveredPC
import com.continuum.android.service.PermissionHelpers
import com.continuum.android.session.ConnectionStatus
import com.continuum.android.session.ContinuumViewModel
import com.continuum.android.ui.theme.ContinuumTheme

@Composable
fun ConnectScreen(viewModel: ContinuumViewModel) {
    val c = ContinuumTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val prefs by viewModel.preferences.collectAsState()
    val status by viewModel.connectionStatus.collectAsState()
    val rttMs by viewModel.rttMs.collectAsState()
    val mediaPort by viewModel.mediaServerPort.collectAsState()
    val mediaGranted by viewModel.mediaPermissionGranted.collectAsState()
    val caps by viewModel.capabilities.collectAsState()
    val mirrorState by viewModel.mirrorState.collectAsState()
    val pcs by viewModel.discoveredPCs.collectAsState()
    val isSearching by viewModel.isSearching.collectAsState()
    val isPairing by viewModel.isPairing.collectAsState()
    val lastClip by viewModel.lastClipboardPreview.collectAsState()

    var showQr by remember { mutableStateOf(false) }
    var pinTarget by remember { mutableStateOf<DiscoveredPC?>(null) }
    var pinText by remember { mutableStateOf("") }
    var urlInput by remember { mutableStateOf("") }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshMediaPermissionAndServer()
    }

    val smsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshCapabilities()
        viewModel.syncSmsThreads()
    }

    var postNotifGranted by remember { mutableStateOf(PermissionHelpers.hasPostNotificationsPermission(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                postNotifGranted = PermissionHelpers.hasPostNotificationsPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val postNotifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        postNotifGranted = granted || PermissionHelpers.hasPostNotificationsPermission(context)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Connect", style = MaterialTheme.typography.displaySmall, color = c.primaryText)
                    Text(
                        "Local Wi-Fi · Zero Cloud",
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.secondaryText
                    )
                }
                IconButton(onClick = { viewModel.refreshDiscovery() }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Rescan", tint = c.accentBlue)
                }
            }
        }

        // AirDrop-style circular target hero card
        item {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = c.surface,
                border = ContinuumTheme.hairlineBorder(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val isConnected = status == ConnectionStatus.CONNECTED
                    ConnectionSonarRing(isConnected = isConnected)

                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = prefs.pairedPC?.pcName ?: "No Windows PC Paired",
                        style = MaterialTheme.typography.titleLarge,
                        color = c.primaryText
                    )
                    Spacer(Modifier.height(4.dp))
                    val subtitle = when (status) {
                        ConnectionStatus.CONNECTED ->
                            "Connected · ${prefs.pairedPC?.host ?: ""}${rttMs?.let { " · ${it} ms" } ?: ""}"
                        ConnectionStatus.CONNECTING -> "Connecting to ${prefs.pairedPC?.host ?: "PC"}…"
                        ConnectionStatus.DISCONNECTED -> "Reconnecting on local Wi-Fi…"
                        ConnectionStatus.UNPAIRED -> "Scan the QR code or select a nearby PC."
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isConnected) c.systemGreen else c.secondaryText
                    )

                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { showQr = true },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = c.accentBlue)
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Scan QR")
                        }
                        if (isPairing) {
                            CircularProgressIndicator(modifier = Modifier.size(26.dp).align(Alignment.CenterVertically), strokeWidth = 2.5.dp)
                        }
                    }
                }
            }
        }

        // Photo Library HTTP Server card
        item {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = c.surface,
                border = ContinuumTheme.hairlineBorder(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (mediaPort != null) c.systemGreen.copy(alpha = 0.14f) else c.systemOrange.copy(alpha = 0.14f),
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.PhotoLibrary,
                                contentDescription = null,
                                tint = if (mediaPort != null) c.systemGreen else c.systemOrange
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("MediaStore Photo Bridge", style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                        Text(
                            text = when {
                                !mediaGranted -> "Grant Photos & Videos access so Windows can browse albums over LAN."
                                mediaPort != null -> "Serving albums on LAN port $mediaPort while app is open."
                                else -> "Ready — pair a PC to start serving albums."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.secondaryText
                        )
                    }
                    if (!mediaGranted) {
                        Button(
                            onClick = {
                                val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                                } else {
                                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                                }
                                mediaPermLauncher.launch(perms)
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Allow")
                        }
                    } else if (mediaPort != null) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = c.systemGreen)
                    }
                }
            }
        }

        // Phone Link Services (v1.2)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "PHONE LINK SERVICES",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.secondaryText,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = c.surface,
                    border = ContinuumTheme.hairlineBorder(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        ServiceStatusRow(
                            icon = Icons.Rounded.PowerSettingsNew,
                            title = "24/7 Background Service",
                            subtitle = if (prefs.persistentServiceEnabled) "Active — keeps photos, transfers & chat live" else "Off — runs only while open",
                            ready = prefs.persistentServiceEnabled,
                            actionLabel = if (prefs.persistentServiceEnabled) "Disable" else "Enable",
                            onAction = { viewModel.setPersistentService(!prefs.persistentServiceEnabled) }
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !postNotifGranted) {
                            HorizontalDivider(color = c.hairline, modifier = Modifier.padding(start = 62.dp))
                            ServiceStatusRow(
                                icon = Icons.Rounded.NotificationsActive,
                                title = "App Notifications",
                                subtitle = "Allow local alerts for incoming Quick Chat messages and file transfers",
                                ready = false,
                                actionLabel = "Allow",
                                onAction = { postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                            )
                        }
                        // Restricted services (notifications, SMS, mirroring, touch) ship in the FullSMS build only.
                        if (BuildConfig.FULL_EDITION) {
                            HorizontalDivider(color = c.hairline, modifier = Modifier.padding(start = 62.dp))
                            ServiceStatusRow(
                                icon = Icons.Rounded.NotificationsActive,
                                title = "Notification Sync & Reply",
                                subtitle = if (caps.notifications) "Streaming alerts & RemoteInput replies" else "Grant Notification Access",
                                ready = caps.notifications,
                                actionLabel = if (caps.notifications) "Manage" else "Enable",
                                onAction = { PermissionHelpers.openNotificationListenerSettings(context) }
                            )
                            HorizontalDivider(color = c.hairline, modifier = Modifier.padding(start = 62.dp))
                            ServiceStatusRow(
                                icon = Icons.Rounded.Sms,
                                title = "SMS Inbox & Sender",
                                subtitle = if (caps.sms) "Ready to read & send texts from Windows" else "Grant SMS & optional Contacts access",
                                ready = caps.sms,
                                actionLabel = if (caps.sms) "Sync" else "Allow",
                                onAction = {
                                    if (caps.sms) {
                                        viewModel.syncSmsThreads()
                                        viewModel.showBanner("SMS threads synced")
                                    } else {
                                        smsPermLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.READ_SMS,
                                                Manifest.permission.SEND_SMS,
                                                Manifest.permission.RECEIVE_SMS,
                                                Manifest.permission.READ_CONTACTS
                                            )
                                        )
                                    }
                                }
                            )
                            HorizontalDivider(color = c.hairline, modifier = Modifier.padding(start = 62.dp))
                            ServiceStatusRow(
                                icon = Icons.AutoMirrored.Rounded.ScreenShare,
                                title = "Screen Mirroring",
                                subtitle = if (mirrorState.active) "Streaming ${mirrorState.width}×${mirrorState.height} live" else "Share screen over LAN via MediaProjection",
                                ready = mirrorState.active,
                                actionLabel = if (mirrorState.active) "Stop" else "Start",
                                onAction = {
                                    if (mirrorState.active) viewModel.stopMirror()
                                    else viewModel.requestStartMirror()
                                }
                            )
                            HorizontalDivider(color = c.hairline, modifier = Modifier.padding(start = 62.dp))
                            ServiceStatusRow(
                                icon = Icons.Rounded.AccessibilityNew,
                                title = "Remote Touch Control",
                                subtitle = if (caps.remoteTouch) "Accessibility gestures & typing ready" else "Enable Continuum Touch Control",
                                ready = caps.remoteTouch,
                                actionLabel = if (caps.remoteTouch) "Manage" else "Enable",
                                onAction = { PermissionHelpers.openAccessibilitySettings(context) }
                            )
                        } else {
                            HorizontalDivider(color = c.hairline, modifier = Modifier.padding(start = 62.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = c.accentBlue.copy(alpha = 0.10f),
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Info,
                                            contentDescription = null,
                                            tint = c.secondaryText,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "Notification Mirroring, SMS & Screen Control",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = c.primaryText
                                    )
                                    Text(
                                        "Omitted from Continuum-Android.apk (Standard) so Google Play Protect allows direct installation. Install Continuum-Android-FullSMS.apk via ADB to enable them.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = c.secondaryText
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Universal Clipboard & URL Handoff
        item {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = c.surface,
                border = ContinuumTheme.hairlineBorder(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Universal Clipboard & URL Handoff", style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { viewModel.sendClipboardToWindows() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = c.accentBlue)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Send")
                        }
                        OutlinedButton(
                            onClick = { viewModel.fetchClipboardFromWindows() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.ContentPasteGo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Get PC")
                        }
                    }
                    if (!lastClip.isNullOrBlank()) {
                        Text(
                            text = "Last: $lastClip",
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.secondaryText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    HorizontalDivider(color = c.hairline)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            placeholder = { Text("https://example.com") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (urlInput.isNotBlank()) {
                                    viewModel.openUrlOnWindows(urlInput)
                                    urlInput = ""
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = c.accentBlue)
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = "Open URL")
                        }
                    }
                }
            }
        }

        // Discovered PCs via NsdManager
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "NEARBY WINDOWS PCS",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.secondaryText
                    )
                    if (isSearching) {
                        Text("Searching…", style = MaterialTheme.typography.labelSmall, color = c.accentBlue)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = c.surface,
                    border = ContinuumTheme.hairlineBorder(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (pcs.isEmpty()) {
                        Row(
                            modifier = Modifier.padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(Icons.Rounded.Wifi, contentDescription = null, tint = c.secondaryText)
                            Text(
                                "No PCs discovered yet. Open Continuum on Windows on the same Wi-Fi network.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = c.secondaryText
                            )
                        }
                    } else {
                        Column {
                            pcs.forEachIndexed { idx, pc ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            pinText = ""
                                            pinTarget = pc
                                        }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = c.accentBlue.copy(alpha = 0.14f),
                                        modifier = Modifier.size(38.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Rounded.DesktopWindows, contentDescription = null, tint = c.accentBlue, modifier = Modifier.size(20.dp))
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(pc.name, style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                                        Text(
                                            "${pc.host}:${pc.port}",
                                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                            color = c.secondaryText
                                        )
                                    }
                                    Text("Pair", style = MaterialTheme.typography.labelMedium, color = c.accentBlue, fontWeight = FontWeight.SemiBold)
                                }
                                if (idx < pcs.lastIndex) {
                                    HorizontalDivider(color = c.hairline, modifier = Modifier.padding(start = 66.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showQr) {
        QrScannerDialog(
            onDismiss = { showQr = false },
            onQrDecoded = { payload ->
                showQr = false
                viewModel.pairFromQr(payload)
            }
        )
    }

    pinTarget?.let { pc ->
        AlertDialog(
            onDismissRequest = { pinTarget = null },
            title = { Text("Pair with ${pc.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Enter the 6-digit PIN shown on your Windows PC (${pc.host}:${pc.port}).",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = pinText,
                        onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pinText = it },
                        placeholder = { Text("000000") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = pinText.length == 6,
                    onClick = {
                        viewModel.pairWith(pc.host, pc.port, pinText)
                        pinTarget = null
                    }
                ) {
                    Text("Pair")
                }
            },
            dismissButton = {
                TextButton(onClick = { pinTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ServiceStatusRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    ready: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    val c = ContinuumTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (ready) c.systemGreen.copy(alpha = 0.14f) else c.accentBlue.copy(alpha = 0.12f),
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (ready) c.systemGreen else c.accentBlue,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = c.primaryText)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = c.secondaryText)
        }
        TextButton(onClick = onAction) {
            Text(actionLabel, color = if (ready) c.secondaryText else c.accentBlue)
        }
    }
}

@Composable
private fun ConnectionSonarRing(isConnected: Boolean) {
    val c = ContinuumTheme.colors
    val infinite = rememberInfiniteTransition(label = "sonar")
    val pulse by infinite.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )

    Box(modifier = Modifier.size(124.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val ringColor = if (isConnected) c.systemGreen else c.accentBlue
            drawCircle(
                color = ringColor.copy(alpha = (1f - pulse) * 0.45f),
                radius = size.minDimension * 0.49f * pulse,
                style = Stroke(width = 3f)
            )
            drawCircle(
                color = ringColor.copy(alpha = 0.16f),
                radius = size.minDimension * 0.38f
            )
        }
        Surface(
            shape = CircleShape,
            color = if (isConnected) c.systemGreen.copy(alpha = 0.18f) else c.accentBlue.copy(alpha = 0.15f),
            modifier = Modifier.size(74.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.DesktopWindows,
                    contentDescription = null,
                    tint = if (isConnected) c.systemGreen else c.accentBlue,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
    }
}

