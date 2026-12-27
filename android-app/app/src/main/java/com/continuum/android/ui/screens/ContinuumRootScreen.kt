package com.continuum.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.continuum.android.protocol.ContinuumFormat
import com.continuum.android.session.ContinuumViewModel
import com.continuum.android.ui.theme.ContinuumTheme

@Composable
fun ContinuumRootScreen(viewModel: ContinuumViewModel) {
    val c = ContinuumTheme.colors
    val selectedTab by viewModel.selectedTab.collectAsState()
    val unread by viewModel.unreadChatCount.collectAsState()
    val banner by viewModel.statusBanner.collectAsState()
    val offer by viewModel.incomingOffer.collectAsState()
    val pendingShare by viewModel.pendingShare.collectAsState()

    Scaffold(
        containerColor = c.background,
        bottomBar = {
            NavigationBar(
                containerColor = c.chromeBar,
                tonalElevation = 0.dp
            ) {
                val itemColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = c.accentBlue,
                    selectedTextColor = c.accentBlue,
                    unselectedIconColor = c.secondaryText,
                    unselectedTextColor = c.secondaryText,
                    indicatorColor = c.accentBlue.copy(alpha = 0.14f)
                )

                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { viewModel.selectTab(0) },
                    icon = { Icon(Icons.Rounded.Link, contentDescription = "Connect") },
                    label = { Text("Connect") },
                    colors = itemColors
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { viewModel.selectTab(1) },
                    icon = {
                        BadgedBox(badge = {
                            if (unread > 0) Badge { Text(unread.toString()) }
                        }) {
                            Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = "Messages")
                        }
                    },
                    label = { Text("Messages") },
                    colors = itemColors
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { viewModel.selectTab(2) },
                    icon = { Icon(Icons.Rounded.SwapVert, contentDescription = "Transfers") },
                    label = { Text("Transfers") },
                    colors = itemColors
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { viewModel.selectTab(3) },
                    icon = { Icon(Icons.Rounded.TouchApp, contentDescription = "Remote") },
                    label = { Text("Remote") },
                    colors = itemColors
                )
                NavigationBarItem(
                    selected = selectedTab == 4,
                    onClick = { viewModel.selectTab(4) },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") },
                    colors = itemColors
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> ConnectScreen(viewModel)
                1 -> ChatScreen(viewModel)
                2 -> TransfersScreen(viewModel)
                3 -> RemoteScreen(viewModel)
                else -> SettingsScreen(viewModel)
            }

            AnimatedVisibility(
                visible = banner != null,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                banner?.let { b ->
                    Surface(
                        color = if (b.isError) c.systemRed else c.primaryText,
                        shape = RoundedCornerShape(18.dp),
                        shadowElevation = 6.dp
                    ) {
                        Text(
                            text = b.text,
                            color = if (b.isError) Color.White else c.background,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
    }

    // Incoming file offer from Windows
    offer?.let { inc ->
        AlertDialog(
            onDismissRequest = { viewModel.declineIncomingOffer() },
            title = { Text("Incoming File from Windows") },
            text = {
                Text("${inc.fileName} (${ContinuumFormat.bytes(inc.sizeBytes)}) will be saved to Downloads/Continuum.")
            },
            confirmButton = {
                Button(onClick = { viewModel.acceptIncomingOffer(inc) }) {
                    Text("Save File")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.declineIncomingOffer() }) {
                    Text("Decline")
                }
            }
        )
    }

    // Android Share Sheet confirmation dialog
    pendingShare?.let { share ->
        AlertDialog(
            onDismissRequest = { viewModel.setPendingShare(null) },
            title = { Text("Share to Windows") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val desc = when {
                        share.uris.isNotEmpty() -> "Send ${share.uris.size} item(s) straight to your paired Windows PC."
                        share.url != null -> "Open URL on Windows:\n${share.url}"
                        else -> "Send shared text:\n${share.text.orEmpty()}"
                    }
                    Text(desc, style = MaterialTheme.typography.bodyMedium)
                    if (share.uris.isEmpty() && (!share.text.isNullOrBlank() || share.url != null)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { viewModel.confirmPendingShareCopyClipboard() },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("To Clipboard")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.confirmPendingShareSendFiles() }) {
                    Text(
                        when {
                            share.uris.isNotEmpty() -> "Send Now"
                            share.url != null -> "Open URL"
                            else -> "Send to Chat"
                        }
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.setPendingShare(null) }) { Text("Cancel") }
            }
        )
    }
}
