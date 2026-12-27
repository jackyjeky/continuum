package com.continuum.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.continuum.android.session.ContinuumViewModel
import com.continuum.android.ui.theme.ContinuumTheme
import kotlin.math.hypot

@Composable
fun RemoteScreen(viewModel: ContinuumViewModel) {
    val c = ContinuumTheme.colors
    val haptics = LocalHapticFeedback.current

    var dragLock by remember { mutableStateOf(false) }
    var textBuffer by remember { mutableStateOf("") }
    var confirmPower by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Remote", style = MaterialTheme.typography.displaySmall, color = c.primaryText)
                    Text("1-finger move · 2-finger scroll & right-click", style = MaterialTheme.typography.bodyMedium, color = c.secondaryText)
                }
                FilterChip(
                    selected = dragLock,
                    onClick = {
                        dragLock = !dragLock
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.sendMouseClick("left", if (dragLock) "press" else "release")
                    },
                    label = { Text(if (dragLock) "Dragging" else "Drag") },
                    leadingIcon = { Icon(Icons.Rounded.Mouse, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
            }
        }

        // Precision Trackpad surface
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(270.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(c.surface)
                    .border(ContinuumTheme.hairlineBorder(1.dp), RoundedCornerShape(28.dp))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val startTime = System.currentTimeMillis()
                            var maxPointers = 1
                            var totalDist = 0f
                            var prevCentroid = down.position
                            var prevCount = 1

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                maxPointers = maxOf(maxPointers, pressed.size)
                                val centroid = pressed.fold(Offset.Zero) { acc, p -> acc + p.position } / pressed.size.toFloat()

                                if (pressed.size == prevCount) {
                                    val delta = centroid - prevCentroid
                                    totalDist += hypot(delta.x, delta.y)
                                    if (pressed.size == 1) {
                                        if (delta != Offset.Zero) {
                                            viewModel.sendMouseMove(delta.x.toDouble(), delta.y.toDouble())
                                        }
                                    } else if (pressed.size >= 2) {
                                        if (delta != Offset.Zero) {
                                            viewModel.sendScroll(delta.x.toDouble() * 0.4, delta.y.toDouble() * 0.4)
                                        }
                                    }
                                }
                                prevCentroid = centroid
                                prevCount = pressed.size
                                event.changes.forEach { it.consume() }
                            }

                            val elapsed = System.currentTimeMillis() - startTime
                            if (elapsed < 260 && totalDist < 16f) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (maxPointers >= 2) {
                                    viewModel.sendMouseClick("right", "click")
                                } else {
                                    viewModel.sendMouseClick("left", "click")
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Trackpad",
                    style = MaterialTheme.typography.titleMedium,
                    color = c.secondaryText.copy(alpha = 0.45f)
                )
            }
        }

        // Left / Right click buttons
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.sendMouseClick("left", "click")
                    },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Left Click")
                }
                OutlinedButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.sendMouseClick("right", "click")
                    },
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Right Click")
                }
            }
        }

        // Keyboard input + shortcut strip
        item {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = c.surface,
                border = ContinuumTheme.hairlineBorder(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = textBuffer,
                            onValueChange = { textBuffer = it },
                            placeholder = { Text("Type text to Windows…") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (textBuffer.isNotEmpty()) {
                                    viewModel.sendRemoteText(textBuffer)
                                    textBuffer = ""
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = c.accentBlue)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send text")
                        }
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        KeyChip("Esc") { viewModel.sendKey("escape") }
                        KeyChip("Tab") { viewModel.sendKey("tab") }
                        KeyChip("Win") { viewModel.sendKey("win") }
                        IconKeyChip(Icons.AutoMirrored.Rounded.Backspace, "Backspace") { viewModel.sendKey("backspace") }
                        IconKeyChip(Icons.AutoMirrored.Rounded.KeyboardReturn, "Enter") { viewModel.sendKey("return") }
                        IconKeyChip(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Left") { viewModel.sendKey("left") }
                        IconKeyChip(Icons.Rounded.KeyboardArrowUp, "Up") { viewModel.sendKey("up") }
                        IconKeyChip(Icons.Rounded.KeyboardArrowDown, "Down") { viewModel.sendKey("down") }
                        IconKeyChip(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Right") { viewModel.sendKey("right") }
                    }
                }
            }
        }

        // Media controls
        item {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = c.surface,
                border = ContinuumTheme.hairlineBorder(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Media & Volume", style = MaterialTheme.typography.titleMedium, color = c.primaryText)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        MediaBtn(Icons.Rounded.SkipPrevious, "Prev") { viewModel.sendMedia("previous") }
                        MediaBtn(Icons.Rounded.PlayArrow, "Play/Pause") { viewModel.sendMedia("playPause") }
                        MediaBtn(Icons.Rounded.SkipNext, "Next") { viewModel.sendMedia("next") }
                        MediaBtn(Icons.AutoMirrored.Rounded.VolumeDown, "Vol-") { viewModel.sendMedia("volumeDown") }
                        MediaBtn(Icons.AutoMirrored.Rounded.VolumeOff, "Mute") { viewModel.sendMedia("mute") }
                        MediaBtn(Icons.AutoMirrored.Rounded.VolumeUp, "Vol+") { viewModel.sendMedia("volumeUp") }
                    }
                }
            }
        }

        // Safety-gated power controls
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { confirmPower = "lock" },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Lock PC")
                }
                OutlinedButton(
                    onClick = { confirmPower = "sleep" },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Rounded.Bedtime, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Sleep PC")
                }
            }
        }
    }

    confirmPower?.let { cmd ->
        AlertDialog(
            onDismissRequest = { confirmPower = null },
            title = { Text(if (cmd == "lock") "Lock Windows PC?" else "Sleep Windows PC?") },
            text = { Text("Confirm sending the '$cmd' command to your paired Windows PC.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.sendPower(cmd)
                        confirmPower = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = c.systemOrange)
                ) {
                    Text(if (cmd == "lock") "Lock" else "Sleep")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmPower = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun KeyChip(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = ContinuumTheme.colors.subtleFill,
        onClick = onClick
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = ContinuumTheme.colors.primaryText,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun IconKeyChip(icon: ImageVector, contentDesc: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = ContinuumTheme.colors.subtleFill,
        onClick = onClick
    ) {
        Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Icon(icon, contentDescription = contentDesc, tint = ContinuumTheme.colors.primaryText, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun MediaBtn(icon: ImageVector, contentDesc: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(icon, contentDescription = contentDesc, tint = ContinuumTheme.colors.accentBlue)
    }
}
