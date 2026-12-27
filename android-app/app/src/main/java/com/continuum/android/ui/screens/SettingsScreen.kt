package com.continuum.android.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.continuum.android.BuildConfig
import com.continuum.android.protocol.ContinuumProtocol
import com.continuum.android.service.PermissionHelpers
import com.continuum.android.session.ContinuumViewModel
import com.continuum.android.ui.theme.ContinuumTheme

@Composable
fun SettingsScreen(viewModel: ContinuumViewModel) {
    val c = ContinuumTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val prefs by viewModel.preferences.collectAsState()
    var ignoringBattery by remember { mutableStateOf(PermissionHelpers.isIgnoringBatteryOptimizations(context)) }
    var postNotifGranted by remember { mutableStateOf(PermissionHelpers.hasPostNotificationsPermission(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ignoringBattery = PermissionHelpers.isIgnoringBatteryOptimizations(context)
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

    var manualHost by remember { mutableStateOf(prefs.pairedPC?.host ?: "") }
    var manualPort by remember { mutableStateOf((prefs.pairedPC?.port ?: ContinuumProtocol.DEFAULT_PORT).toString()) }
    var manualPin by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.displaySmall, color = c.primaryText)
        }

        // Paired PC card
        item {
            SectionGroup("PAIRED PC") {
                if (prefs.pairedPC != null) {
                    val pc = prefs.pairedPC!!
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(pc.pcName, style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                        Text("${pc.host}:${pc.port}", style = MaterialTheme.typography.bodyMedium, color = c.secondaryText)
                        OutlinedButton(
                            onClick = { viewModel.unpair() },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = c.systemRed)
                        ) {
                            Text("Unpair PC")
                        }
                    }
                } else {
                    Text(
                        "No Windows PC currently paired.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.secondaryText,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        }

        // Manual LAN Pairing
        item {
            SectionGroup("MANUAL LAN PAIRING") {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = manualHost,
                            onValueChange = { manualHost = it },
                            label = { Text("PC IP / Host") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(2f)
                        )
                        OutlinedTextField(
                            value = manualPort,
                            onValueChange = { if (it.all(Char::isDigit)) manualPort = it },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = manualPin,
                        onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) manualPin = it },
                        label = { Text("6-Digit PIN") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = manualHost.isNotBlank() && manualPin.length == 6,
                        onClick = {
                            viewModel.pairWith(
                                manualHost,
                                manualPort.toIntOrNull() ?: ContinuumProtocol.DEFAULT_PORT,
                                manualPin
                            )
                            manualPin = ""
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = c.accentBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Pair Manually")
                    }
                }
            }
        }

        // Behavior Toggles
        item {
            SectionGroup("BEHAVIOR") {
                Column {
                    ToggleRow(
                        title = "24/7 Background Service",
                        subtitle = if (BuildConfig.FULL_EDITION) {
                            "Keep notifications, SMS, photos & transfers active when app is closed"
                        } else {
                            "Keep photos, file transfers & Quick Chat active when app is closed"
                        },
                        checked = prefs.persistentServiceEnabled,
                        onCheckedChange = { viewModel.setPersistentService(it) }
                    )
                    HorizontalDivider(color = c.hairline, modifier = Modifier.padding(horizontal = 16.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("App Notifications", style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                            Text(
                                if (postNotifGranted) "Enabled — alerts for chat & transfers"
                                else "Allow local alerts for incoming Quick Chat messages and file transfers",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (postNotifGranted) c.systemGreen else c.secondaryText
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                if (!postNotifGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    PermissionHelpers.openAppNotificationSettings(context)
                                }
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(if (postNotifGranted) "Settings" else "Allow")
                        }
                    }
                    if (BuildConfig.FULL_EDITION) {
                        HorizontalDivider(color = c.hairline, modifier = Modifier.padding(horizontal = 16.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Battery Optimization", style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                                Text(
                                    if (ignoringBattery) "Unrestricted — ideal for 24/7 sync"
                                    else "Allow unrestricted background usage to prevent Doze disconnects",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (ignoringBattery) c.systemGreen else c.secondaryText
                                )
                            }
                            if (!ignoringBattery) {
                                OutlinedButton(
                                    onClick = { PermissionHelpers.requestIgnoreBatteryOptimizations(context) },
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Text("Unrestrict")
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = c.hairline, modifier = Modifier.padding(horizontal = 16.dp))
                    ToggleRow(
                        title = "Auto-Accept Incoming Files",
                        subtitle = "Save files from Windows straight to Downloads/Continuum",
                        checked = prefs.autoAcceptTransfers,
                        onCheckedChange = { viewModel.setAutoAccept(it) }
                    )
                    HorizontalDivider(color = c.hairline, modifier = Modifier.padding(horizontal = 16.dp))
                    ToggleRow(
                        title = "Keep Screen Awake",
                        subtitle = "Prevents sleep while serving MediaStore photos over Wi-Fi",
                        checked = prefs.keepAwakeForeground,
                        onCheckedChange = { viewModel.setKeepAwake(it) }
                    )
                    HorizontalDivider(color = c.hairline, modifier = Modifier.padding(horizontal = 16.dp))
                    ToggleRow(
                        title = "Natural Scrolling",
                        subtitle = "Match phone touch direction on two-finger trackpad scroll",
                        checked = prefs.naturalScroll,
                        onCheckedChange = { viewModel.setNaturalScroll(it) }
                    )
                    HorizontalDivider(color = c.hairline, modifier = Modifier.padding(horizontal = 16.dp))
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Trackpad Sensitivity (${"%.1f".format(prefs.trackpadSensitivity)}×)",
                            style = MaterialTheme.typography.titleMedium,
                            color = c.primaryText
                        )
                        Slider(
                            value = prefs.trackpadSensitivity.toFloat(),
                            onValueChange = { viewModel.setTrackpadSensitivity(it.toDouble()) },
                            valueRange = 0.6f..3.0f
                        )
                    }
                }
            }
        }

        // About
        item {
            SectionGroup("ABOUT") {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Continuum for Android", style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                    Text(
                        "Version ${BuildConfig.VERSION_NAME} · Protocol v${ContinuumProtocol.VERSION} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.secondaryText
                    )
                    Text(
                        "100% local Wi-Fi companion. Zero cloud relay or telemetry.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.secondaryText
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionGroup(title: String, content: @Composable () -> Unit) {
    val c = ContinuumTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title,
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
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val c = ContinuumTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = c.primaryText)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = c.secondaryText)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
