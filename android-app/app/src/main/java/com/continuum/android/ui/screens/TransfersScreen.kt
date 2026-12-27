package com.continuum.android.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.continuum.android.protocol.ContinuumFormat
import com.continuum.android.protocol.TransferDirection
import com.continuum.android.protocol.TransferItem
import com.continuum.android.protocol.TransferStatus
import com.continuum.android.session.ContinuumViewModel
import com.continuum.android.ui.theme.ContinuumTheme

@Composable
fun TransfersScreen(viewModel: ContinuumViewModel) {
    val c = ContinuumTheme.colors
    val transfers by viewModel.transfers.collectAsState()

    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.sendFiles(uris)
    }
    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) viewModel.sendFiles(uris)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Text("Transfers", style = MaterialTheme.typography.displaySmall, color = c.primaryText)
                Text("4 MiB chunked streaming over LAN", style = MaterialTheme.typography.bodyMedium, color = c.secondaryText)
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { docPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = c.accentBlue)
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Send Files")
                }
                OutlinedButton(
                    onClick = {
                        mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Media")
                }
            }
        }

        if (transfers.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = c.surface,
                    border = ContinuumTheme.hairlineBorder(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.SwapVert, contentDescription = null, tint = c.secondaryText, modifier = Modifier.size(32.dp))
                        Text("No transfers yet", style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                        Text(
                            "Send files above or share from any Android app using the Continuum share target.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.secondaryText
                        )
                    }
                }
            }
        } else {
            items(transfers, key = { it.id }, contentType = { "transfer" }) { item ->
                TransferRowCard(item)
            }
        }
    }
}

@Composable
private fun TransferRowCard(item: TransferItem) {
    val c = ContinuumTheme.colors
    val ringColor = when (item.status) {
        TransferStatus.COMPLETED -> c.systemGreen
        TransferStatus.FAILED, TransferStatus.CANCELLED -> c.systemRed
        else -> c.accentBlue
    }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = c.surface,
        border = ContinuumTheme.hairlineBorder(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawArc(
                        color = ringColor.copy(alpha = 0.18f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = Stroke(width = 6f)
                    )
                    drawArc(
                        color = ringColor,
                        startAngle = -90f,
                        sweepAngle = item.progress * 360f,
                        useCenter = false,
                        style = Stroke(width = 6f, cap = StrokeCap.Round)
                    )
                }
                when (item.status) {
                    TransferStatus.COMPLETED -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = c.systemGreen, modifier = Modifier.size(20.dp))
                    TransferStatus.FAILED, TransferStatus.CANCELLED -> Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = c.systemRed, modifier = Modifier.size(20.dp))
                    else -> Icon(
                        if (item.direction == TransferDirection.UPLOAD) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                        contentDescription = null,
                        tint = ringColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    item.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val metric = when (item.status) {
                    TransferStatus.QUEUED -> "${ContinuumFormat.bytes(item.totalBytes)} · Waiting"
                    TransferStatus.COMPLETED -> "${ContinuumFormat.bytes(item.totalBytes)} · Done"
                    TransferStatus.FAILED -> if (item.error.isNullOrBlank()) "Failed" else "Failed: ${item.error}"
                    TransferStatus.CANCELLED -> "Cancelled"
                    TransferStatus.IN_PROGRESS -> "${ContinuumFormat.bytes(item.bytesTransferred)} / ${ContinuumFormat.bytes(item.totalBytes)} · ${ContinuumFormat.speed(item.speedBytesPerSec)}"
                }
                Text(
                    metric,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = if (item.status == TransferStatus.FAILED || item.status == TransferStatus.CANCELLED) c.systemRed else c.secondaryText
                )
                if (item.status == TransferStatus.IN_PROGRESS || item.status == TransferStatus.QUEUED) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(ringColor.copy(alpha = 0.16f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .graphicsLayer {
                                    scaleX = item.progress.coerceIn(0f, 1f)
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                }
                                .background(ringColor)
                        )
                    }
                }
            }
        }
    }
}
