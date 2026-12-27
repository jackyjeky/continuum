package com.continuum.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.continuum.android.protocol.ChatMessage
import com.continuum.android.protocol.ContinuumFormat
import com.continuum.android.session.ContinuumViewModel
import com.continuum.android.ui.theme.ContinuumTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val URL_REGEX = Regex("""https?://[^\s<>"]+""")

@Composable
fun ChatScreen(viewModel: ContinuumViewModel) {
    val c = ContinuumTheme.colors
    val context = LocalContext.current
    val messages by viewModel.chatMessages.collectAsState()
    val isSending by viewModel.isSendingChat.collectAsState()
    val listState = rememberLazyListState()

    var composerText by remember { mutableStateOf("") }
    var pendingAttachmentUri by remember { mutableStateOf<Uri?>(null) }

    val attachLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) pendingAttachmentUri = uri
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Messages", style = MaterialTheme.typography.displaySmall, color = c.primaryText)
                Text("Local LAN Scratchpad · Offline", style = MaterialTheme.typography.bodyMedium, color = c.secondaryText)
            }
            if (messages.isNotEmpty()) {
                IconButton(onClick = { viewModel.clearChatHistory() }) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear history", tint = c.secondaryText)
                }
            }
        }

        HorizontalDivider(color = c.hairline)

        // Messages List
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 64.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Send quick notes, links, or photos straight to Windows over Wi-Fi.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.secondaryText
                        )
                    }
                }
            } else {
                items(messages, key = { it.id }) { msg ->
                    ChatBubbleRow(
                        message = msg,
                        onCopy = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Continuum Message", msg.text))
                            viewModel.showBanner("Message copied")
                        },
                        onDownloadAttachment = { viewModel.downloadChatAttachment(msg) }
                    )
                }
            }
        }

        // Pending attachment preview strip
        pendingAttachmentUri?.let { uri ->
            val meta = remember(uri) { viewModel.httpClient.queryUriMeta(context, uri) }
            Surface(
                color = c.surface,
                border = ContinuumTheme.hairlineBorder(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, contentDescription = null, tint = c.accentBlue, modifier = Modifier.size(18.dp))
                    Text(
                        meta.first,
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { pendingAttachmentUri = null }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Remove", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // Composer bar
        Surface(color = c.chromeBar, tonalElevation = 2.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = { attachLauncher.launch("*/*") }) {
                    Icon(Icons.Rounded.AttachFile, contentDescription = "Attach file", tint = c.accentBlue)
                }
                OutlinedTextField(
                    value = composerText,
                    onValueChange = { composerText = it },
                    placeholder = { Text("iMessage-style note…") },
                    shape = RoundedCornerShape(22.dp),
                    maxLines = 4,
                    modifier = Modifier.weight(1f)
                )
                val canSend = (composerText.isNotBlank() || pendingAttachmentUri != null) && !isSending
                Surface(
                    shape = CircleShape,
                    color = if (canSend) c.accentBlue else c.subtleFill,
                    modifier = Modifier
                        .size(42.dp)
                        .clickable(enabled = canSend) {
                            viewModel.sendChatMessage(composerText, pendingAttachmentUri)
                            composerText = ""
                            pendingAttachmentUri = null
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isSending) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            Icon(
                                Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send",
                                tint = if (canSend) Color.White else c.secondaryText,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun ChatBubbleRow(
    message: ChatMessage,
    onCopy: () -> Unit,
    onDownloadAttachment: () -> Unit
) {
    val c = ContinuumTheme.colors
    val uriHandler = LocalUriHandler.current
    val isMine = message.sender == "mobile"
    val bubbleColor = if (isMine) c.outgoingBubble else c.incomingBubble
    val textColor = if (isMine) Color.White else c.primaryText
    val secondaryColor = if (isMine) Color.White.copy(alpha = 0.78f) else c.secondaryText
    val timeText = remember(message.timestamp) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
    ) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = if (isMine) 20.dp else 6.dp,
                bottomEnd = if (isMine) 6.dp else 20.dp
            ),
            modifier = Modifier.widthIn(max = 290.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                message.attachment?.let { att ->
                    val bitmap = remember(att.thumbnailBase64) {
                        att.thumbnailBase64?.let { b64 ->
                            runCatching {
                                val bytes = Base64.decode(b64, Base64.DEFAULT)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                            }.getOrNull()
                        }
                    }
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = att.fileName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp)
                                .clip(RoundedCornerShape(14.dp))
                        )
                    }
                    Surface(
                        color = if (isMine) Color.White.copy(alpha = 0.18f) else c.surface.copy(alpha = 0.9f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !att.downloadPath.isNullOrBlank()) { onDownloadAttachment() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.InsertDriveFile,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    att.fileName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = textColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    ContinuumFormat.bytes(att.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = secondaryColor
                                )
                            }
                            if (!att.downloadPath.isNullOrBlank()) {
                                Icon(Icons.Rounded.Download, contentDescription = "Save", tint = textColor, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }

                if (message.text.isNotBlank()) {
                    val annotated = remember(message.text, textColor) {
                        buildAnnotatedString {
                            append(message.text)
                            URL_REGEX.findAll(message.text).forEach { match ->
                                addStyle(
                                    style = SpanStyle(
                                        color = if (isMine) Color.White else c.accentBlue,
                                        textDecoration = TextDecoration.Underline
                                    ),
                                    start = match.range.first,
                                    end = match.range.last + 1
                                )
                                addStringAnnotation(
                                    tag = "URL",
                                    annotation = match.value,
                                    start = match.range.first,
                                    end = match.range.last + 1
                                )
                            }
                        }
                    }
                    ClickableText(
                        text = annotated,
                        style = MaterialTheme.typography.bodyLarge.copy(color = textColor),
                        onClick = { offset ->
                            annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.let {
                                runCatching { uriHandler.openUri(it.item) }
                            }
                        }
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(timeText, style = MaterialTheme.typography.labelSmall, color = secondaryColor)
                    if (isMine) {
                        Icon(
                            imageVector = if (message.delivered) Icons.Rounded.DoneAll else Icons.Rounded.Check,
                            contentDescription = null,
                            tint = secondaryColor,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    if (message.text.isNotBlank()) {
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            Icons.Rounded.ContentCopy,
                            contentDescription = "Copy",
                            tint = secondaryColor,
                            modifier = Modifier
                                .size(13.dp)
                                .clickable { onCopy() }
                        )
                    }
                }
            }
        }
    }
}
