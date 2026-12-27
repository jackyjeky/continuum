use std::io::SeekFrom;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::Ordering;
use std::time::Instant;

use axum::body::Body;
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{ConnectInfo, DefaultBodyLimit, Path as AxumPath, Query, State};
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post, put};
use axum::{Json, Router};
use futures_util::{SinkExt, StreamExt};
use percent_encoding::{percent_decode_str, utf8_percent_encode, NON_ALPHANUMERIC};
use serde::Deserialize;
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::sync::mpsc;
use tokio_util::io::ReaderStream;
use tower_http::cors::{Any, CorsLayer};
use tracing::{debug, info, warn};
use uuid::Uuid;

use crate::clipboard::{apply_incoming_clipboard, read_system_clipboard};
use crate::protocol::{
    now_iso, now_unix_ms, sanitize_filename, validate_handoff_url, ChatMessage,
    ChatMessagesResponse, ClipboardPayload, ConnectedDeviceStatus, HandoffUrlRequest, MirrorState,
    PairVerifyRequest, PairVerifyResponse, RemoteActionRequest, ServerInfoResponse, TransferRecord,
    UploadAbortRequest, UploadChunkResponse, UploadCompleteRequest, UploadCompleteResponse,
    UploadInitRequest, UploadInitResponse, WsMessage, CHUNK_SIZE_BYTES, PROTOCOL_VERSION,
};
use crate::state::{
    is_terminal_transfer_status, AppState, PendingChunkedUpload, RemoteInputCommand,
};
use crate::transfers::{guess_mime_type, unique_destination_path};

#[derive(Debug, Deserialize)]
struct WsQuery {
    #[serde(default)]
    token: Option<String>,
}

#[derive(Debug, Deserialize)]
struct ProxyQuery {
    #[serde(default)]
    token: Option<String>,
    #[serde(default)]
    component: Option<String>,
    #[serde(default)]
    size: Option<u32>,
}

pub fn build_router(state: AppState) -> Router {
    let cors = CorsLayer::new()
        .allow_origin(Any)
        .allow_methods(Any)
        .allow_headers(Any);

    // Disable Axum's default 2 MiB body limit on all single-shot & chunked upload endpoints.
    let upload_routes = Router::new()
        .route("/api/v1/transfers/upload", post(upload_single_shot))
        .route("/api/v1/transfers/upload/init", post(upload_init))
        .route(
            "/api/v1/transfers/upload/{transferId}/chunk/{index}",
            put(upload_chunk),
        )
        .route(
            "/api/v1/transfers/upload/{transferId}/complete",
            post(upload_complete),
        )
        .route(
            "/api/v1/transfers/upload/{transferId}/abort",
            post(upload_abort),
        )
        .route("/api/v1/transfers/chunked/init", post(upload_init))
        .route(
            "/api/v1/transfers/chunked/{transferId}/chunk/{index}",
            put(upload_chunk),
        )
        .route(
            "/api/v1/transfers/chunked/{transferId}/complete",
            post(upload_complete),
        )
        .route(
            "/api/v1/transfers/chunked/{transferId}/abort",
            post(upload_abort),
        )
        .layer(DefaultBodyLimit::disable());

    Router::new()
        .route("/api/v1/info", get(get_info))
        .route("/api/v1/pair/verify", post(pair_verify))
        .route("/api/v1/ws", get(ws_handler))
        .merge(upload_routes)
        .route(
            "/api/v1/transfers/{transferId}/download",
            get(download_offered),
        )
        .route("/api/v1/clipboard", get(get_clipboard).post(post_clipboard))
        .route("/api/v1/chat/messages", get(get_chat_messages).post(post_chat_message))
        .route("/api/v1/handoff/url", post(handoff_url))
        .route("/api/v1/remote/action", post(remote_action))
        .route("/api/v1/mirror/stream", get(mirror_stream))
        .route("/api/v1/mirror/snapshot", get(mirror_snapshot))
        .route(
            "/api/v1/proxy/ios/thumbnail/{assetId}",
            get(proxy_ios_thumbnail),
        )
        .route(
            "/api/v1/proxy/ios/original/{assetId}",
            get(proxy_ios_original),
        )
        .layer(cors)
        .with_state(state)
}

fn extract_bearer(headers: &HeaderMap, query_token: Option<&str>) -> Option<String> {
    if let Some(auth) = headers.get(header::AUTHORIZATION) {
        if let Ok(s) = auth.to_str() {
            if let Some(rest) = s.strip_prefix("Bearer ").or_else(|| s.strip_prefix("bearer ")) {
                return Some(rest.trim().to_string());
            }
        }
    }
    query_token.map(|t| t.trim().to_string())
}

async fn require_device(
    state: &AppState,
    headers: &HeaderMap,
    query_token: Option<&str>,
) -> Result<crate::protocol::PairedDevice, Response> {
    let Some(token) = extract_bearer(headers, query_token) else {
        return Err((
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({ "error": "Missing bearer token" })),
        )
            .into_response());
    };
    match state.validate_bearer_token(&token).await {
        Some(dev) => {
            state.touch_device_last_seen(&dev.device_id).await;
            Ok(dev)
        }
        None => Err((
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({ "error": "Invalid or revoked token" })),
        )
            .into_response()),
    }
}

async fn get_info(State(state): State<AppState>) -> Json<ServerInfoResponse> {
    let pc_name = state.settings.read().await.pc_name.clone();
    let pairing_active = Instant::now() < state.active_pin.read().await.expires_at_instant;
    Json(ServerInfoResponse {
        pc_id: state.pc_id.clone(),
        pc_name,
        protocol_version: PROTOCOL_VERSION,
        pairing_active,
        os: std::env::consts::OS.to_string(),
    })
}

async fn pair_verify(
    State(state): State<AppState>,
    Json(req): Json<PairVerifyRequest>,
) -> Response {
    if let Err((code, msg)) = state.verify_pin(&req.pin).await {
        let status = StatusCode::from_u16(code).unwrap_or(StatusCode::UNAUTHORIZED);
        return (status, Json(serde_json::json!({ "error": msg }))).into_response();
    }

    let platform_label = match req.platform.as_deref() {
        Some("android") => "Android",
        _ => "iPhone",
    };
    let device = state
        .register_paired_device(
            req.device_id,
            req.device_name.clone(),
            req.device_model,
            req.ios_version,
            req.platform,
        )
        .await;
    let pc_name = state.settings.read().await.pc_name.clone();
    state
        .record_activity(
            "pair",
            &format!("{platform_label} paired"),
            &format!("{} connected via 6-digit PIN", req.device_name),
        )
        .await;

    let bootstrap = state.bootstrap_state().await;
    state.emit_event("continuum://paired-devices-updated", bootstrap.paired_devices);

    (
        StatusCode::OK,
        Json(PairVerifyResponse {
            token: device.token,
            pc_id: state.pc_id.clone(),
            pc_name,
            protocol_version: PROTOCOL_VERSION,
        }),
    )
        .into_response()
}

async fn ws_handler(
    State(state): State<AppState>,
    ConnectInfo(addr): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Query(query): Query<WsQuery>,
    ws: WebSocketUpgrade,
) -> Response {
    let device = match require_device(&state, &headers, query.token.as_deref()).await {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    let peer_ip = addr.ip().to_string();
    ws.on_upgrade(move |socket| handle_ws_socket(state, socket, device, peer_ip))
}

async fn handle_ws_socket(
    state: AppState,
    socket: WebSocket,
    device: crate::protocol::PairedDevice,
    peer_ip: String,
) {
    info!("WebSocket connected from {} ({})", device.device_name, peer_ip);
    let (mut ws_sink, mut ws_stream) = socket.split();
    let (tx, mut rx) = mpsc::unbounded_channel::<WsMessage>();

    let conn_id = state.ws_conn_seq.fetch_add(1, Ordering::SeqCst) + 1;
    state.active_ws_conn_id.store(conn_id, Ordering::SeqCst);
    *state.active_ws_tx.write().await = Some(tx.clone());
    let initial_status = ConnectedDeviceStatus {
        device_id: device.device_id.clone(),
        device_name: device.device_name.clone(),
        device_model: device.device_model.clone(),
        ios_version: device.ios_version.clone(),
        platform: device.platform.clone(),
        battery_level: -1,
        battery_state: "unknown".to_string(),
        media_port: None,
        media_server_active: false,
        rtt_ms: None,
        peer_ip: peer_ip.clone(),
        connected_at: now_iso(),
        capabilities: None,
    };
    *state.connected_device.write().await = Some(initial_status.clone());
    state.emit_event("continuum://device-status", Some(initial_status));
    let connected_label = if device.platform.as_deref() == Some("android") {
        "Android connected"
    } else {
        "iPhone connected"
    };
    state
        .record_activity("system", connected_label, &format!("{} ({peer_ip})", device.device_name))
        .await;

    let writer = tokio::spawn(async move {
        while let Some(msg) = rx.recv().await {
            if let Ok(json) = serde_json::to_string(&msg) {
                if ws_sink.send(Message::Text(json.into())).await.is_err() {
                    break;
                }
            }
        }
    });

    while let Some(Ok(frame)) = ws_stream.next().await {
        match frame {
            Message::Text(text) => match serde_json::from_str::<WsMessage>(&text) {
                Ok(msg) => process_ws_message(&state, &device.device_name, &peer_ip, &tx, msg).await,
                Err(e) => debug!("Ignoring malformed WS JSON: {e}"),
            },
            Message::Binary(bytes) => {
                if bytes.len() > 10 && &bytes[0..4] == b"CMIR" {
                    let width = u16::from_be_bytes([bytes[4], bytes[5]]);
                    let height = u16::from_be_bytes([bytes[6], bytes[7]]);
                    let rotation = u16::from_be_bytes([bytes[8], bytes[9]]);
                    let jpeg = bytes[10..].to_vec();
                    state.publish_mirror_frame(width, height, rotation, jpeg);

                    let needs_update = {
                        let cur = state.mirror_state.read().await;
                        !cur.active
                            || cur.width != width as u32
                            || cur.height != height as u32
                            || cur.needs_permission
                    };
                    if needs_update {
                        let next = {
                            let cur = state.mirror_state.read().await.clone();
                            MirrorState {
                                active: true,
                                width: width as u32,
                                height: height as u32,
                                fps: cur.fps,
                                touch_control_ready: cur.touch_control_ready,
                                needs_permission: false,
                                error: None,
                            }
                        };
                        state.update_mirror_state(next).await;
                    }
                }
            }
            Message::Ping(_) => {
                let _ = tx.send(WsMessage::Pong {
                    timestamp: now_unix_ms(),
                });
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    writer.abort();
    // Only clear active session if this socket generation is still the active one.
    if state.active_ws_conn_id.load(Ordering::SeqCst) == conn_id {
        *state.connected_device.write().await = None;
        *state.active_ws_tx.write().await = None;
        state.reset_mirror_session().await;
        let _ = state
            .fail_inflight_transfers_on_disconnect("Device disconnected")
            .await;
        state.emit_event(
            "continuum://device-status",
            Option::<ConnectedDeviceStatus>::None,
        );
        let disconnected_label = if device.platform.as_deref() == Some("android") {
            "Android disconnected"
        } else {
            "iPhone disconnected"
        };
        state
            .record_activity("system", disconnected_label, &device.device_name)
            .await;
    }
    info!("WebSocket closed for {}", device.device_name);
}

async fn process_ws_message(
    state: &AppState,
    device_name: &str,
    _peer_ip: &str,
    tx: &mpsc::UnboundedSender<WsMessage>,
    msg: WsMessage,
) {
    match msg {
        WsMessage::Ping { timestamp } => {
            let _ = tx.send(WsMessage::Pong { timestamp });
        }
        WsMessage::Pong { timestamp } => {
            let now = now_unix_ms();
            let rtt = now.saturating_sub(timestamp);
            let mut guard = state.connected_device.write().await;
            if let Some(dev) = guard.as_mut() {
                dev.rtt_ms = Some(rtt);
                let clone = dev.clone();
                drop(guard);
                state.emit_event("continuum://device-status", Some(clone));
            }
        }
        WsMessage::DeviceHello {
            device_id,
            device_name: name,
            device_model,
            ios_version,
            platform,
            battery_level,
            battery_state,
            media_port,
            media_server_active,
            capabilities,
        } => {
            let is_android = platform.as_deref() == Some("android");
            let mut guard = state.connected_device.write().await;
            if let Some(dev) = guard.as_mut() {
                dev.device_id = device_id;
                dev.device_name = name;
                dev.device_model = device_model;
                dev.ios_version = ios_version;
                if platform.is_some() {
                    dev.platform = platform;
                }
                dev.battery_level = battery_level;
                dev.battery_state = battery_state;
                dev.media_port = media_port;
                dev.media_server_active = media_server_active;
                if capabilities.is_some() {
                    dev.capabilities = capabilities;
                }
                let clone = dev.clone();
                drop(guard);
                state.emit_event("continuum://device-status", Some(clone));
            } else {
                drop(guard);
            }
            // Push recent Quick Chat history so mobile stays synchronized offline
            let history = state.chat_messages.read().await.clone();
            let _ = tx.send(WsMessage::ChatHistorySync { messages: history });
            if is_android {
                let _ = tx.send(WsMessage::NotificationRequestSync);
                let _ = tx.send(WsMessage::SmsRequestThreads { limit: Some(50) });
            }
        }
        WsMessage::DeviceStatus {
            battery_level,
            battery_state,
            media_port,
            media_server_active,
            capabilities,
        } => {
            let mut guard = state.connected_device.write().await;
            if let Some(dev) = guard.as_mut() {
                dev.battery_level = battery_level;
                dev.battery_state = battery_state;
                dev.media_port = media_port;
                dev.media_server_active = media_server_active;
                if capabilities.is_some() {
                    dev.capabilities = capabilities;
                }
                let clone = dev.clone();
                drop(guard);
                state.emit_event("continuum://device-status", Some(clone));
            }
        }
        WsMessage::ClipboardSync {
            kind,
            text,
            image_base64,
            mime_type,
            timestamp,
            source,
        } => {
            let payload = ClipboardPayload {
                kind,
                text,
                image_base64,
                mime_type,
                source_device: Some(source.clone()),
                timestamp: Some(timestamp),
            };
            let _ = apply_incoming_clipboard(state, payload, &source).await;
        }
        WsMessage::OpenUrl { url } => {
            if let Ok(valid) = validate_handoff_url(&url) {
                open_url_on_host(&valid);
                let label = state.connected_device_label().await;
                state
                    .record_activity("url", &format!("Opened link from {label}"), &valid)
                    .await;
            }
        }
        WsMessage::TransferProgress {
            transfer_id,
            direction: _,
            bytes_transferred,
            total_bytes,
            speed_bytes_per_sec,
            status,
            error,
        } => {
            if status == "failed" || status == "cancelled" {
                if let Some(pending) = state.pending_uploads.write().await.remove(&transfer_id) {
                    let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;
                }
                if let Some(offer) = state.offered_downloads.write().await.remove(&transfer_id) {
                    if offer.is_temp_archive {
                        let _ = tokio::fs::remove_file(&offer.file_path).await;
                    }
                }
            } else if status == "completed" {
                if let Some(offer) = state.offered_downloads.write().await.remove(&transfer_id) {
                    if offer.is_temp_archive {
                        let _ = tokio::fs::remove_file(&offer.file_path).await;
                    }
                }
            }
            let maybe = state.transfers.read().await.get(&transfer_id).cloned();
            if let Some(mut rec) = maybe {
                rec.bytes_transferred = bytes_transferred;
                if total_bytes > 0 {
                    rec.size_bytes = total_bytes;
                }
                let is_terminal = is_terminal_transfer_status(&status);
                rec.speed_bytes_per_sec = if is_terminal { 0.0 } else { speed_bytes_per_sec };
                rec.eta_seconds = if is_terminal {
                    if status == "completed" {
                        Some(0.0)
                    } else {
                        None
                    }
                } else if total_bytes > bytes_transferred && speed_bytes_per_sec > 0.0 {
                    Some((total_bytes - bytes_transferred) as f64 / speed_bytes_per_sec)
                } else {
                    None
                };
                rec.status = status;
                if error.is_some() {
                    rec.error = error;
                }
                rec.updated_at = now_iso();
                state.upsert_transfer_throttled(rec).await;
            }
        }
        WsMessage::RemoteMouseMove { dx, dy } => {
            let sensitivity = state.settings.read().await.trackpad_sensitivity;
            state.send_remote_input(RemoteInputCommand::MouseMove {
                dx,
                dy,
                sensitivity,
            });
            state.record_remote_stat("move", "Cursor Move").await;
        }
        WsMessage::RemoteMouseClick { button, action } => {
            state.send_remote_input(RemoteInputCommand::MouseClick {
                button: button.clone(),
                action: action.clone(),
            });
            state
                .record_remote_stat("click", &format!("Mouse {button} {action}"))
                .await;
        }
        WsMessage::RemoteScroll { dx, dy } => {
            let natural = state.settings.read().await.natural_scroll;
            state.send_remote_input(RemoteInputCommand::Scroll { dx, dy, natural });
            state.record_remote_stat("scroll", "Trackpad Scroll").await;
        }
        WsMessage::RemoteKey {
            key,
            modifiers,
            action,
        } => {
            if !state.settings.read().await.allow_remote_keyboard {
                return;
            }
            state.send_remote_input(RemoteInputCommand::Key {
                key: key.clone(),
                modifiers,
                action,
            });
            state
                .record_remote_stat("key", &format!("Key: {key}"))
                .await;
        }
        WsMessage::RemoteText { text } => {
            if !state.settings.read().await.allow_remote_keyboard {
                return;
            }
            state.send_remote_input(RemoteInputCommand::Text { text: text.clone() });
            state.record_remote_stat("text", "Keyboard Text").await;
        }
        WsMessage::RemoteMedia { command } => {
            if !state.settings.read().await.allow_remote_media {
                return;
            }
            state.send_remote_input(RemoteInputCommand::Media {
                command: command.clone(),
            });
            state
                .record_remote_stat("media", &format!("Media: {command}"))
                .await;
            state
                .record_activity("remote", &format!("Media control ({device_name})"), &command)
                .await;
        }
        WsMessage::RemotePower { command } => {
            if !state.settings.read().await.allow_remote_power {
                warn!("Blocked remote power command '{command}' (disabled in settings)");
                return;
            }
            state.send_remote_input(RemoteInputCommand::Power {
                command: command.clone(),
            });
            state
                .record_remote_stat("power", &format!("Power: {command}"))
                .await;
            state
                .record_activity("remote", &format!("Power command ({device_name})"), &command)
                .await;
        }
        WsMessage::ChatMessage { mut message } => {
            if let Some(att) = message.attachment.as_mut() {
                let found_path = state
                    .transfers
                    .read()
                    .await
                    .get(&att.transfer_id)
                    .and_then(|t| t.local_path.clone());
                att.local_path = found_path;
            }
            message.delivered = true;
            let saved = state.append_or_update_chat_message(message).await;
            let ack = WsMessage::ChatAck {
                message_id: saved.id.clone(),
                delivered_at: now_unix_ms(),
            };
            let _ = tx.send(ack);
            state.emit_event("continuum://chat-message", saved.clone());
            let detail = if !saved.text.is_empty() {
                saved.text.clone()
            } else {
                saved
                    .attachment
                    .as_ref()
                    .map(|a| a.file_name.clone())
                    .unwrap_or_else(|| "Attachment".to_string())
            };
            state
                .record_activity("chat", &format!("Message from {device_name}"), &detail)
                .await;
            send_desktop_notification(state, &format!("Message from {device_name}"), &detail).await;
        }
        WsMessage::ChatHistorySync { messages } => {
            state.merge_chat_history(messages).await;
        }
        WsMessage::ChatAck { message_id, .. } => {
            if state.mark_chat_delivered(&message_id).await {
                state.emit_event("continuum://chat-ack", serde_json::json!({ "messageId": message_id }));
            }
        }
        WsMessage::NotificationSync { notifications } => {
            let saved = state.set_notifications(notifications).await;
            state.emit_event("continuum://notifications-updated", saved);
        }
        WsMessage::NotificationPosted { notification } => {
            let is_ongoing = notification.is_ongoing;
            let app_name = notification.app_name.clone();
            let title = notification.title.clone();
            let body = notification.text.clone();
            let saved = state.upsert_notification(notification).await;
            state.emit_event("continuum://notifications-updated", saved);
            if !is_ongoing {
                let heading = if title.is_empty() {
                    app_name.clone()
                } else {
                    format!("{app_name}: {title}")
                };
                state.record_activity("notification", &heading, &body).await;
                send_desktop_notification(state, &heading, &body).await;
            }
        }
        WsMessage::NotificationRemoved { key } => {
            let saved = state.remove_notification(&key).await;
            state.emit_event("continuum://notifications-updated", saved);
        }
        WsMessage::NotificationReplyResult { key, ok, error } => {
            state.emit_event(
                "continuum://notification-reply-result",
                serde_json::json!({ "key": key, "ok": ok, "error": error }),
            );
        }
        WsMessage::SmsThreads { threads } => {
            let saved = state.set_sms_threads(threads).await;
            state.emit_event("continuum://sms-threads", saved);
        }
        WsMessage::SmsMessages { thread_id, messages } => {
            let saved = state.set_sms_messages(&thread_id, messages).await;
            state.emit_event(
                "continuum://sms-messages",
                serde_json::json!({ "threadId": thread_id, "messages": saved }),
            );
        }
        WsMessage::SmsSendResult {
            request_id,
            address,
            ok,
            error,
            message,
        } => {
            if let Some(msg) = message.clone() {
                let tid = msg.thread_id.clone();
                let (threads, thread_msgs) = state.record_sms_message(msg).await;
                state.emit_event("continuum://sms-threads", threads);
                state.emit_event(
                    "continuum://sms-messages",
                    serde_json::json!({ "threadId": tid, "messages": thread_msgs }),
                );
            }
            state.emit_event(
                "continuum://sms-send-result",
                serde_json::json!({
                    "requestId": request_id,
                    "address": address,
                    "ok": ok,
                    "error": error,
                    "message": message,
                }),
            );
        }
        WsMessage::SmsReceived { message } => {
            let tid = message.thread_id.clone();
            let sender = message
                .contact_name
                .clone()
                .unwrap_or_else(|| message.address.clone());
            let body = message.body.clone();
            let (threads, thread_msgs) = state.record_sms_message(message.clone()).await;
            state.emit_event("continuum://sms-received", message);
            state.emit_event("continuum://sms-threads", threads);
            state.emit_event(
                "continuum://sms-messages",
                serde_json::json!({ "threadId": tid, "messages": thread_msgs }),
            );
            state
                .record_activity("sms", &format!("SMS from {sender}"), &body)
                .await;
            send_desktop_notification(state, &format!("SMS from {sender}"), &body).await;
        }
        WsMessage::MirrorState {
            active,
            width,
            height,
            fps,
            touch_control_ready,
            needs_permission,
            error,
        } => {
            let next = MirrorState {
                active,
                width,
                height,
                fps,
                touch_control_ready,
                needs_permission,
                error,
            };
            if !active {
                state.mirror_frame_tx.send_replace(None);
            }
            state.update_mirror_state(next).await;
        }
        WsMessage::TransferOffer { .. }
        | WsMessage::NotificationReply { .. }
        | WsMessage::NotificationDismiss { .. }
        | WsMessage::NotificationRequestSync
        | WsMessage::SmsRequestThreads { .. }
        | WsMessage::SmsRequestMessages { .. }
        | WsMessage::SmsSend { .. }
        | WsMessage::MirrorStart { .. }
        | WsMessage::MirrorStop
        | WsMessage::MirrorTouch { .. }
        | WsMessage::MirrorKey { .. }
        | WsMessage::MirrorText { .. } => {}
    }
}

struct PartFileCleanupGuard {
    path: PathBuf,
    armed: bool,
}

impl Drop for PartFileCleanupGuard {
    fn drop(&mut self) {
        if self.armed {
            let _ = std::fs::remove_file(&self.path);
        }
    }
}

struct SingleShotCleanupGuard {
    dest_path: PathBuf,
    transfer_id: String,
    state: AppState,
    armed: bool,
}

impl Drop for SingleShotCleanupGuard {
    fn drop(&mut self) {
        if self.armed {
            let _ = std::fs::remove_file(&self.dest_path);
            let st = self.state.clone();
            let id = self.transfer_id.clone();
            if let Ok(handle) = tokio::runtime::Handle::try_current() {
                handle.spawn(async move {
                    st.fail_transfer(&id, "Upload connection interrupted").await;
                });
            }
        }
    }
}

struct DownloadStreamState<R> {
    stream: ReaderStream<R>,
    state: AppState,
    transfer_id: String,
    total_bytes: u64,
    bytes_sent: u64,
    started: Instant,
    track_completion: bool,
    is_temp_archive: bool,
    archive_path: PathBuf,
    finished: bool,
}

impl<R> Drop for DownloadStreamState<R> {
    fn drop(&mut self) {
        if self.track_completion && !self.finished {
            let st = self.state.clone();
            let id = self.transfer_id.clone();
            if let Ok(handle) = tokio::runtime::Handle::try_current() {
                handle.spawn(async move {
                    st.fail_transfer(&id, "Download connection interrupted").await;
                });
            }
        }
    }
}

async fn upload_init(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<UploadInitRequest>,
) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }
    let clean_id = sanitize_filename(&req.transfer_id);
    let clean_name = sanitize_filename(&req.file_name);
    let temp_dir = state
        .data_dir
        .join("incoming_chunks")
        .join(&clean_id);
    if let Err(e) = tokio::fs::create_dir_all(&temp_dir).await {
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(serde_json::json!({ "error": format!("Cannot create temp dir: {e}") })),
        )
            .into_response();
    }

    let now_inst = Instant::now();
    let pending = PendingChunkedUpload {
        transfer_id: req.transfer_id.clone(),
        file_name: clean_name.clone(),
        mime_type: req.mime_type.clone(),
        size_bytes: req.size_bytes,
        total_chunks: req.total_chunks,
        expected_sha256: req.sha256.clone(),
        temp_dir,
        received_chunks: Default::default(),
        bytes_received: 0,
        started_at: now_inst,
        last_activity: now_inst,
    };
    state
        .pending_uploads
        .write()
        .await
        .insert(req.transfer_id.clone(), pending);

    let now = now_iso();
    state
        .upsert_transfer_throttled(TransferRecord {
            transfer_id: req.transfer_id.clone(),
            file_name: clean_name,
            mime_type: req.mime_type,
            direction: "upload".to_string(),
            size_bytes: req.size_bytes,
            bytes_transferred: 0,
            speed_bytes_per_sec: 0.0,
            eta_seconds: None,
            status: "inProgress".to_string(),
            is_folder_archive: false,
            local_path: None,
            error: None,
            created_at: now.clone(),
            updated_at: now,
        })
        .await;

    (
        StatusCode::OK,
        Json(UploadInitResponse {
            transfer_id: req.transfer_id,
            chunk_size_bytes: CHUNK_SIZE_BYTES,
            received_chunks: Vec::new(),
        }),
    )
        .into_response()
}

async fn upload_chunk(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath((transfer_id, index)): AxumPath<(String, u32)>,
    body: Body,
) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }

    let (chunk_path, temp_part_path, prior_other_bytes, total_bytes, started_at) = {
        let mut uploads = state.pending_uploads.write().await;
        let Some(entry) = uploads.get_mut(&transfer_id) else {
            return (
                StatusCode::NOT_FOUND,
                Json(serde_json::json!({ "error": "Unknown transferId" })),
            )
                .into_response();
        };
        if entry.total_chunks == 0 || index >= entry.total_chunks {
            return (
                StatusCode::BAD_REQUEST,
                Json(serde_json::json!({ "error": "Chunk index out of bounds" })),
            )
                .into_response();
        }
        entry.last_activity = Instant::now();
        let final_path = entry.temp_dir.join(format!("chunk_{index:06}.part"));
        let tmp_path = entry
            .temp_dir
            .join(format!("chunk_{index:06}.{}.part.tmp", Uuid::new_v4()));
        let other: u64 = entry
            .received_chunks
            .iter()
            .filter(|(k, _)| **k != index)
            .map(|(_, v)| *v)
            .sum();
        (final_path, tmp_path, other, entry.size_bytes, entry.started_at)
    };

    let mut file = match tokio::fs::File::create(&temp_part_path).await {
        Ok(f) => f,
        Err(e) => {
            state
                .fail_transfer(&transfer_id, &format!("Chunk {index} create failed: {e}"))
                .await;
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(serde_json::json!({ "error": format!("Chunk create failed: {e}") })),
            )
                .into_response();
        }
    };

    let mut guard = PartFileCleanupGuard {
        path: temp_part_path.clone(),
        armed: true,
    };

    let mut chunk_written: u64 = 0;
    let mut stream = body.into_data_stream();

    while let Some(part_res) = stream.next().await {
        match part_res {
            Ok(bytes) => {
                if let Err(e) = file.write_all(&bytes).await {
                    drop(file);
                    drop(guard);
                    state
                        .fail_transfer(&transfer_id, &format!("Chunk {index} write failed: {e}"))
                        .await;
                    return (
                        StatusCode::INTERNAL_SERVER_ERROR,
                        Json(serde_json::json!({ "error": format!("Chunk write failed: {e}") })),
                    )
                        .into_response();
                }
                chunk_written += bytes.len() as u64;
                let live_total = prior_other_bytes + chunk_written;
                if let Some(entry) = state.pending_uploads.write().await.get_mut(&transfer_id) {
                    entry.last_activity = Instant::now();
                }
                let elapsed = started_at.elapsed().as_secs_f64().max(0.001);
                let speed = live_total as f64 / elapsed;
                let existing = state.transfers.read().await.get(&transfer_id).cloned();
                if let Some(mut rec) = existing {
                    if !is_terminal_transfer_status(&rec.status) {
                        rec.bytes_transferred = live_total;
                        rec.size_bytes = total_bytes.max(live_total);
                        rec.speed_bytes_per_sec = speed;
                        rec.eta_seconds = if total_bytes > live_total && speed > 0.0 {
                            Some((total_bytes - live_total) as f64 / speed)
                        } else {
                            None
                        };
                        rec.updated_at = now_iso();
                        state.upsert_transfer_throttled(rec).await;
                    }
                }
            }
            Err(e) => {
                drop(file);
                drop(guard);
                state
                    .fail_transfer(&transfer_id, &format!("Chunk {index} interrupted: {e}"))
                    .await;
                return (
                    StatusCode::BAD_REQUEST,
                    Json(serde_json::json!({ "error": format!("Chunk stream failed: {e}") })),
                )
                    .into_response();
            }
        }
    }

    if let Err(e) = file.flush().await {
        drop(file);
        drop(guard);
        state
            .fail_transfer(&transfer_id, &format!("Chunk {index} flush failed: {e}"))
            .await;
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(serde_json::json!({ "error": format!("Chunk flush failed: {e}") })),
        )
            .into_response();
    }
    drop(file);

    if let Err(e) = tokio::fs::rename(&temp_part_path, &chunk_path).await {
        drop(guard);
        state
            .fail_transfer(&transfer_id, &format!("Chunk {index} commit failed: {e}"))
            .await;
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(serde_json::json!({ "error": format!("Chunk commit failed: {e}") })),
        )
            .into_response();
    }
    guard.armed = false;

    let (bytes_received, final_total_bytes, elapsed_secs) = {
        let mut uploads = state.pending_uploads.write().await;
        let Some(entry) = uploads.get_mut(&transfer_id) else {
            // Upload was cancelled/aborted while chunk was finishing.
            let _ = tokio::fs::remove_file(&chunk_path).await;
            return (
                StatusCode::NOT_FOUND,
                Json(serde_json::json!({ "error": "Transfer cancelled or unknown" })),
            )
                .into_response();
        };
        entry.received_chunks.insert(index, chunk_written);
        entry.bytes_received = entry.received_chunks.values().sum();
        entry.last_activity = Instant::now();
        (
            entry.bytes_received,
            entry.size_bytes,
            entry.started_at.elapsed().as_secs_f64().max(0.001),
        )
    };

    let speed = bytes_received as f64 / elapsed_secs;
    let existing = state.transfers.read().await.get(&transfer_id).cloned();
    if let Some(mut rec) = existing {
        if !is_terminal_transfer_status(&rec.status) {
            rec.bytes_transferred = bytes_received;
            rec.size_bytes = final_total_bytes.max(bytes_received);
            rec.speed_bytes_per_sec = speed;
            rec.eta_seconds = if final_total_bytes > bytes_received && speed > 0.0 {
                Some((final_total_bytes - bytes_received) as f64 / speed)
            } else {
                None
            };
            rec.updated_at = now_iso();
            state.upsert_transfer_throttled(rec).await;
        }
    }

    (
        StatusCode::OK,
        Json(UploadChunkResponse {
            transfer_id,
            index,
            bytes_received,
        }),
    )
        .into_response()
}

async fn upload_complete(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(transfer_id): AxumPath<String>,
    req: Option<Json<UploadCompleteRequest>>,
) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }

    // Check completeness before removing `pending` so clients can still send missing chunks.
    {
        let uploads = state.pending_uploads.read().await;
        let Some(pending) = uploads.get(&transfer_id) else {
            return (
                StatusCode::NOT_FOUND,
                Json(serde_json::json!({ "error": "Unknown transferId" })),
            )
                .into_response();
        };
        if pending.received_chunks.len() < pending.total_chunks as usize {
            return (
                StatusCode::BAD_REQUEST,
                Json(serde_json::json!({
                    "error": format!(
                        "Missing chunks: received {} of {}",
                        pending.received_chunks.len(),
                        pending.total_chunks
                    )
                })),
            )
                .into_response();
        }
    }

    let Some(pending) = state.pending_uploads.write().await.remove(&transfer_id) else {
        return (
            StatusCode::NOT_FOUND,
            Json(serde_json::json!({ "error": "Unknown transferId" })),
        )
            .into_response();
    };

    let downloads_dir = PathBuf::from(&state.settings.read().await.downloads_dir);
    let (saved_name, dest_path) = unique_destination_path(&downloads_dir, &pending.file_name);

    let mut out_file = match tokio::fs::File::create(&dest_path).await {
        Ok(f) => f,
        Err(e) => {
            let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;
            state
                .fail_transfer(&transfer_id, &format!("Create file failed: {e}"))
                .await;
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(serde_json::json!({ "error": format!("Create file failed: {e}") })),
            )
                .into_response();
        }
    };

    let mut total_written: u64 = 0;
    let mut hasher = Sha256::new();
    let mut copy_buf = vec![0u8; 64 * 1024];

    for idx in 0..pending.total_chunks {
        let part_path = pending.temp_dir.join(format!("chunk_{idx:06}.part"));
        let mut part_file = match tokio::fs::File::open(&part_path).await {
            Ok(f) => f,
            Err(e) => {
                drop(out_file);
                let _ = tokio::fs::remove_file(&dest_path).await;
                let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;
                state
                    .fail_transfer(&transfer_id, &format!("Missing chunk {idx}: {e}"))
                    .await;
                return (
                    StatusCode::INTERNAL_SERVER_ERROR,
                    Json(serde_json::json!({ "error": format!("Missing chunk {idx}: {e}") })),
                )
                    .into_response();
            }
        };
        loop {
            match part_file.read(&mut copy_buf).await {
                Ok(0) => break,
                Ok(n) => {
                    if let Err(e) = out_file.write_all(&copy_buf[..n]).await {
                        drop(out_file);
                        let _ = tokio::fs::remove_file(&dest_path).await;
                        let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;
                        state
                            .fail_transfer(&transfer_id, &format!("Assemble write failed: {e}"))
                            .await;
                        return (
                            StatusCode::INTERNAL_SERVER_ERROR,
                            Json(serde_json::json!({ "error": format!("Assemble write failed: {e}") })),
                        )
                            .into_response();
                    }
                    hasher.update(&copy_buf[..n]);
                    total_written += n as u64;
                }
                Err(e) => {
                    drop(out_file);
                    let _ = tokio::fs::remove_file(&dest_path).await;
                    let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;
                    state
                        .fail_transfer(&transfer_id, &format!("Read chunk {idx} failed: {e}"))
                        .await;
                    return (
                        StatusCode::INTERNAL_SERVER_ERROR,
                        Json(serde_json::json!({ "error": format!("Read chunk {idx} failed: {e}") })),
                    )
                        .into_response();
                }
            }
        }
    }

    if let Err(e) = out_file.flush().await {
        drop(out_file);
        let _ = tokio::fs::remove_file(&dest_path).await;
        let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;
        state
            .fail_transfer(&transfer_id, &format!("Flush failed: {e}"))
            .await;
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(serde_json::json!({ "error": format!("Flush failed: {e}") })),
        )
            .into_response();
    }
    drop(out_file);
    let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;

    let actual_sha256 = hex::encode(hasher.finalize());
    let expected_hash = req
        .and_then(|j| j.0.sha256)
        .or(pending.expected_sha256);
    if let Some(expected) = expected_hash {
        let trimmed = expected.trim();
        if !trimmed.is_empty() && !actual_sha256.eq_ignore_ascii_case(trimmed) {
            let _ = tokio::fs::remove_file(&dest_path).await;
            state
                .fail_transfer(&transfer_id, "SHA-256 integrity check failed")
                .await;
            return (
                StatusCode::UNPROCESSABLE_ENTITY,
                Json(serde_json::json!({ "error": "SHA-256 mismatch" })),
            )
                .into_response();
        }
    }

    let elapsed = pending.started_at.elapsed().as_secs_f64().max(0.001);
    let saved_path_str = dest_path.to_string_lossy().to_string();
    let created_at = state
        .transfers
        .read()
        .await
        .get(&transfer_id)
        .map(|r| r.created_at.clone())
        .unwrap_or_else(now_iso);

    state
        .upsert_transfer_throttled(TransferRecord {
            transfer_id: transfer_id.clone(),
            file_name: saved_name.clone(),
            mime_type: pending.mime_type,
            direction: "upload".to_string(),
            size_bytes: total_written,
            bytes_transferred: total_written,
            speed_bytes_per_sec: total_written as f64 / elapsed,
            eta_seconds: Some(0.0),
            status: "completed".to_string(),
            is_folder_archive: false,
            local_path: Some(saved_path_str.clone()),
            error: None,
            created_at,
            updated_at: now_iso(),
        })
        .await;

    let peer_label = state.connected_device_label().await;
    let activity_title = format!("Received from {peer_label}");
    state
        .record_activity("transfer", &activity_title, &saved_name)
        .await;
    send_desktop_notification(&state, &activity_title, &saved_name).await;

    (
        StatusCode::OK,
        Json(UploadCompleteResponse {
            transfer_id,
            saved_file_name: saved_name,
            saved_path: saved_path_str,
            size_bytes: total_written,
        }),
    )
        .into_response()
}

async fn upload_abort(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(transfer_id): AxumPath<String>,
    req: Option<Json<UploadAbortRequest>>,
) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }
    let reason = req
        .and_then(|j| j.0.error)
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "Upload aborted by sender".to_string());
    state.fail_transfer(&transfer_id, &reason).await;
    (StatusCode::OK, Json(serde_json::json!({ "ok": true }))).into_response()
}

async fn upload_single_shot(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }

    let transfer_id = headers
        .get("x-transfer-id")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.to_string())
        .unwrap_or_else(|| Uuid::new_v4().to_string());

    let raw_name = headers
        .get("x-file-name")
        .and_then(|v| v.to_str().ok())
        .map(|s| percent_decode_str(s).decode_utf8_lossy().to_string())
        .unwrap_or_else(|| "shared_item.bin".to_string());

    let declared_size = headers
        .get("x-file-size")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.parse::<u64>().ok())
        .unwrap_or(0);

    let downloads_dir = PathBuf::from(&state.settings.read().await.downloads_dir);
    let (saved_name, dest_path) = unique_destination_path(&downloads_dir, &raw_name);
    let mime_type = headers
        .get("x-mime-type")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.to_string())
        .unwrap_or_else(|| guess_mime_type(&saved_name));

    let created_at = now_iso();
    let mut record = TransferRecord {
        transfer_id: transfer_id.clone(),
        file_name: saved_name.clone(),
        mime_type,
        direction: "upload".to_string(),
        size_bytes: declared_size,
        bytes_transferred: 0,
        speed_bytes_per_sec: 0.0,
        eta_seconds: None,
        status: "inProgress".to_string(),
        is_folder_archive: false,
        local_path: Some(dest_path.to_string_lossy().to_string()),
        error: None,
        created_at,
        updated_at: now_iso(),
    };
    state.upsert_transfer_throttled(record.clone()).await;

    let mut file = match tokio::fs::File::create(&dest_path).await {
        Ok(f) => f,
        Err(e) => {
            record.status = "failed".to_string();
            record.error = Some(e.to_string());
            record.updated_at = now_iso();
            state.upsert_transfer_throttled(record).await;
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(serde_json::json!({ "error": format!("Cannot create file: {e}") })),
            )
                .into_response();
        }
    };

    let mut guard = SingleShotCleanupGuard {
        dest_path: dest_path.clone(),
        transfer_id: transfer_id.clone(),
        state: state.clone(),
        armed: true,
    };

    let started = Instant::now();
    let mut bytes_written: u64 = 0;
    let mut stream = body.into_data_stream();

    while let Some(chunk_res) = stream.next().await {
        match chunk_res {
            Ok(bytes) => {
                if let Err(e) = file.write_all(&bytes).await {
                    drop(file);
                    guard.armed = false;
                    let _ = tokio::fs::remove_file(&dest_path).await;
                    record.status = "failed".to_string();
                    record.speed_bytes_per_sec = 0.0;
                    record.eta_seconds = None;
                    record.error = Some(e.to_string());
                    record.updated_at = now_iso();
                    state.upsert_transfer_throttled(record).await;
                    return (
                        StatusCode::INTERNAL_SERVER_ERROR,
                        Json(serde_json::json!({ "error": format!("Write error: {e}") })),
                    )
                        .into_response();
                }
                bytes_written += bytes.len() as u64;
                let elapsed = started.elapsed().as_secs_f64().max(0.001);
                let speed = bytes_written as f64 / elapsed;
                record.bytes_transferred = bytes_written;
                record.size_bytes = declared_size.max(bytes_written);
                record.speed_bytes_per_sec = speed;
                record.eta_seconds = if declared_size > bytes_written && speed > 0.0 {
                    Some((declared_size - bytes_written) as f64 / speed)
                } else {
                    None
                };
                record.updated_at = now_iso();
                state.upsert_transfer_throttled(record.clone()).await;
            }
            Err(e) => {
                drop(file);
                guard.armed = false;
                let _ = tokio::fs::remove_file(&dest_path).await;
                record.status = "failed".to_string();
                record.speed_bytes_per_sec = 0.0;
                record.eta_seconds = None;
                record.error = Some(e.to_string());
                record.updated_at = now_iso();
                state.upsert_transfer_throttled(record).await;
                return (
                    StatusCode::BAD_REQUEST,
                    Json(serde_json::json!({ "error": format!("Upload stream failed: {e}") })),
                )
                    .into_response();
            }
        }
    }

    if let Err(e) = file.flush().await {
        drop(file);
        guard.armed = false;
        let _ = tokio::fs::remove_file(&dest_path).await;
        record.status = "failed".to_string();
        record.speed_bytes_per_sec = 0.0;
        record.eta_seconds = None;
        record.error = Some(e.to_string());
        record.updated_at = now_iso();
        state.upsert_transfer_throttled(record).await;
        return (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(serde_json::json!({ "error": format!("Flush error: {e}") })),
        )
            .into_response();
    }
    drop(file);

    if declared_size > 0 && bytes_written != declared_size {
        guard.armed = false;
        let _ = tokio::fs::remove_file(&dest_path).await;
        record.status = "failed".to_string();
        record.speed_bytes_per_sec = 0.0;
        record.eta_seconds = None;
        record.error = Some(format!(
            "Incomplete upload stream: received {bytes_written} of {declared_size} bytes"
        ));
        record.updated_at = now_iso();
        state.upsert_transfer_throttled(record).await;
        return (
            StatusCode::BAD_REQUEST,
            Json(serde_json::json!({ "error": "Incomplete upload stream" })),
        )
            .into_response();
    }

    guard.armed = false;
    let elapsed = started.elapsed().as_secs_f64().max(0.001);
    let saved_path_str = dest_path.to_string_lossy().to_string();
    record.size_bytes = bytes_written;
    record.bytes_transferred = bytes_written;
    record.speed_bytes_per_sec = bytes_written as f64 / elapsed;
    record.eta_seconds = Some(0.0);
    record.status = "completed".to_string();
    record.updated_at = now_iso();
    state.upsert_transfer_throttled(record).await;

    let peer_label = state.connected_device_label().await;
    let activity_title = format!("Received from {peer_label}");
    state
        .record_activity("transfer", &activity_title, &saved_name)
        .await;
    send_desktop_notification(&state, &activity_title, &saved_name).await;

    (
        StatusCode::OK,
        Json(UploadCompleteResponse {
            transfer_id,
            saved_file_name: saved_name,
            saved_path: saved_path_str,
            size_bytes: bytes_written,
        }),
    )
        .into_response()
}

async fn download_offered(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(transfer_id): AxumPath<String>,
) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }

    let Some(offer) = state.offered_downloads.read().await.get(&transfer_id).cloned() else {
        return (
            StatusCode::NOT_FOUND,
            Json(serde_json::json!({ "error": "Transfer not found" })),
        )
            .into_response();
    };

    let mut file = match tokio::fs::File::open(&offer.file_path).await {
        Ok(f) => f,
        Err(e) => {
            state
                .fail_transfer(&transfer_id, &format!("File missing: {e}"))
                .await;
            return (
                StatusCode::NOT_FOUND,
                Json(serde_json::json!({ "error": format!("File missing: {e}") })),
            )
                .into_response();
        }
    };

    let file_size = offer.size_bytes;
    let range_header = headers
        .get(header::RANGE)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| parse_range_header(s, file_size));

    let safe_disposition = format!(
        "attachment; filename=\"{}\"",
        offer.file_name.replace('"', "_")
    );

    if let Some((start, end)) = range_header {
        let len = end - start + 1;
        if let Err(e) = file.seek(SeekFrom::Start(start)).await {
            return (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(serde_json::json!({ "error": format!("Seek failed: {e}") })),
            )
                .into_response();
        }
        let limited = file.take(len);
        let stream_state = DownloadStreamState {
            stream: ReaderStream::new(limited),
            state: state.clone(),
            transfer_id: transfer_id.clone(),
            total_bytes: file_size,
            bytes_sent: 0,
            started: Instant::now(),
            track_completion: false,
            is_temp_archive: offer.is_temp_archive,
            archive_path: offer.file_path.clone(),
            finished: false,
        };
        let stream = futures_util::stream::unfold(stream_state, |mut ds| async move {
            match ds.stream.next().await {
                Some(Ok(chunk)) => {
                    ds.bytes_sent += chunk.len() as u64;
                    let elapsed = ds.started.elapsed().as_secs_f64().max(0.001);
                    let speed = ds.bytes_sent as f64 / elapsed;
                    let existing = ds.state.transfers.read().await.get(&ds.transfer_id).cloned();
                    if let Some(mut rec) = existing {
                        if !is_terminal_transfer_status(&rec.status) {
                            rec.status = "inProgress".to_string();
                            rec.bytes_transferred = rec.bytes_transferred.max(ds.bytes_sent);
                            rec.speed_bytes_per_sec = speed;
                            rec.updated_at = now_iso();
                            ds.state.upsert_transfer_throttled(rec).await;
                        }
                    }
                    Some((Ok::<_, std::io::Error>(chunk), ds))
                }
                Some(Err(e)) => Some((Err(e), ds)),
                None => None,
            }
        });
        let mut resp = Response::new(Body::from_stream(stream));
        *resp.status_mut() = StatusCode::PARTIAL_CONTENT;
        let h = resp.headers_mut();
        h.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
        h.insert(
            header::CONTENT_RANGE,
            HeaderValue::from_str(&format!("bytes {start}-{end}/{file_size}")).unwrap(),
        );
        h.insert(
            header::CONTENT_LENGTH,
            HeaderValue::from_str(&len.to_string()).unwrap(),
        );
        if let Ok(ct) = HeaderValue::from_str(&offer.mime_type) {
            h.insert(header::CONTENT_TYPE, ct);
        }
        if let Ok(cd) = HeaderValue::from_str(&safe_disposition) {
            h.insert(header::CONTENT_DISPOSITION, cd);
        }
        return resp;
    }

    let existing = state.transfers.read().await.get(&transfer_id).cloned();
    if let Some(mut rec) = existing {
        rec.status = "inProgress".to_string();
        rec.bytes_transferred = 0;
        rec.updated_at = now_iso();
        state.upsert_transfer_throttled(rec).await;
    }

    let stream_state = DownloadStreamState {
        stream: ReaderStream::new(file),
        state: state.clone(),
        transfer_id: transfer_id.clone(),
        total_bytes: file_size,
        bytes_sent: 0,
        started: Instant::now(),
        track_completion: true,
        is_temp_archive: offer.is_temp_archive,
        archive_path: offer.file_path.clone(),
        finished: false,
    };

    let stream = futures_util::stream::unfold(stream_state, |mut ds| async move {
        match ds.stream.next().await {
            Some(Ok(chunk)) => {
                ds.bytes_sent += chunk.len() as u64;
                let elapsed = ds.started.elapsed().as_secs_f64().max(0.001);
                let speed = ds.bytes_sent as f64 / elapsed;
                let existing = ds.state.transfers.read().await.get(&ds.transfer_id).cloned();
                if let Some(mut rec) = existing {
                    if !is_terminal_transfer_status(&rec.status) {
                        rec.status = "inProgress".to_string();
                        rec.bytes_transferred = ds.bytes_sent;
                        rec.size_bytes = ds.total_bytes.max(ds.bytes_sent);
                        rec.speed_bytes_per_sec = speed;
                        rec.eta_seconds = if ds.total_bytes > ds.bytes_sent && speed > 0.0 {
                            Some((ds.total_bytes - ds.bytes_sent) as f64 / speed)
                        } else {
                            None
                        };
                        rec.updated_at = now_iso();
                        ds.state.upsert_transfer_throttled(rec).await;
                    }
                }
                Some((Ok::<_, std::io::Error>(chunk), ds))
            }
            Some(Err(e)) => {
                ds.finished = true;
                ds.state
                    .fail_transfer(&ds.transfer_id, &format!("Download read error: {e}"))
                    .await;
                Some((Err(e), ds))
            }
            None => {
                ds.finished = true;
                let elapsed = ds.started.elapsed().as_secs_f64().max(0.001);
                if ds.bytes_sent >= ds.total_bytes {
                    if ds.is_temp_archive {
                        ds.state.offered_downloads.write().await.remove(&ds.transfer_id);
                        let _ = tokio::fs::remove_file(&ds.archive_path).await;
                    }
                    let existing = ds.state.transfers.read().await.get(&ds.transfer_id).cloned();
                    if let Some(mut rec) = existing {
                        if !is_terminal_transfer_status(&rec.status) {
                            rec.status = "completed".to_string();
                            rec.bytes_transferred = ds.bytes_sent;
                            rec.size_bytes = ds.total_bytes.max(ds.bytes_sent);
                            rec.speed_bytes_per_sec = ds.bytes_sent as f64 / elapsed;
                            rec.eta_seconds = Some(0.0);
                            rec.updated_at = now_iso();
                            ds.state.upsert_transfer_throttled(rec).await;
                        }
                    }
                } else {
                    ds.state
                        .fail_transfer(&ds.transfer_id, "Download ended prematurely")
                        .await;
                }
                None
            }
        }
    });

    let mut resp = Response::new(Body::from_stream(stream));
    *resp.status_mut() = StatusCode::OK;
    let h = resp.headers_mut();
    h.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    h.insert(
        header::CONTENT_LENGTH,
        HeaderValue::from_str(&file_size.to_string()).unwrap(),
    );
    if let Ok(ct) = HeaderValue::from_str(&offer.mime_type) {
        h.insert(header::CONTENT_TYPE, ct);
    }
    if let Ok(cd) = HeaderValue::from_str(&safe_disposition) {
        h.insert(header::CONTENT_DISPOSITION, cd);
    }
    resp
}

fn parse_range_header(val: &str, total: u64) -> Option<(u64, u64)> {
    if total == 0 {
        return None;
    }
    let spec = val.strip_prefix("bytes=")?;
    let (start_s, end_s) = spec.split_once('-')?;
    let start = if start_s.is_empty() {
        return None;
    } else {
        start_s.parse::<u64>().ok()?
    };
    let end = if end_s.is_empty() {
        total - 1
    } else {
        end_s.parse::<u64>().ok()?.min(total - 1)
    };
    if start > end || start >= total {
        return None;
    }
    Some((start, end))
}

async fn get_clipboard(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }
    let pc_name = state.settings.read().await.pc_name.clone();
    match tokio::task::spawn_blocking(move || read_system_clipboard(&pc_name)).await {
        Ok(Ok(payload)) => (StatusCode::OK, Json(payload)).into_response(),
        Ok(Err(e)) => {
            if let Some(last) = state.last_clipboard.read().await.clone() {
                (StatusCode::OK, Json(last)).into_response()
            } else {
                (
                    StatusCode::NOT_FOUND,
                    Json(serde_json::json!({ "error": e })),
                )
                    .into_response()
            }
        }
        Err(e) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(serde_json::json!({ "error": format!("{e}") })),
        )
            .into_response(),
    }
}

async fn post_clipboard(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<ClipboardPayload>,
) -> Response {
    let device = match require_device(&state, &headers, None).await {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    let source = payload
        .source_device
        .clone()
        .unwrap_or_else(|| device.device_name.clone());
    let _ = apply_incoming_clipboard(&state, payload, &source).await;
    (StatusCode::OK, Json(serde_json::json!({ "ok": true }))).into_response()
}

async fn get_chat_messages(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }
    let messages = state.chat_messages.read().await.clone();
    (StatusCode::OK, Json(ChatMessagesResponse { messages })).into_response()
}

async fn post_chat_message(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(mut message): Json<ChatMessage>,
) -> Response {
    let device = match require_device(&state, &headers, None).await {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    if let Some(att) = message.attachment.as_mut() {
        let found_path = state
            .transfers
            .read()
            .await
            .get(&att.transfer_id)
            .and_then(|t| t.local_path.clone());
        att.local_path = found_path;
    }
    if message.sender_name.trim().is_empty() {
        message.sender_name = device.device_name.clone();
    }
    message.delivered = true;
    let saved = state.append_or_update_chat_message(message).await;
    let delivered_at = now_unix_ms();
    state.emit_event("continuum://chat-message", saved.clone());
    let detail = if !saved.text.is_empty() {
        saved.text.clone()
    } else {
        saved
            .attachment
            .as_ref()
            .map(|a| a.file_name.clone())
            .unwrap_or_else(|| "Attachment".to_string())
    };
    state
        .record_activity("chat", &format!("Message from {}", device.device_name), &detail)
        .await;
    send_desktop_notification(&state, &format!("Message from {}", device.device_name), &detail).await;
    (
        StatusCode::OK,
        Json(serde_json::json!({
            "ok": true,
            "messageId": saved.id,
            "deliveredAt": delivered_at,
        })),
    )
        .into_response()
}

async fn handoff_url(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<HandoffUrlRequest>,
) -> Response {
    if let Err(resp) = require_device(&state, &headers, None).await {
        return resp;
    }
    let valid = match validate_handoff_url(&req.url) {
        Ok(u) => u,
        Err(e) => {
            return (
                StatusCode::BAD_REQUEST,
                Json(serde_json::json!({ "error": e })),
            )
                .into_response();
        }
    };
    open_url_on_host(&valid);
    state
        .record_activity("url", "Opened link via Shortcuts / Share", &valid)
        .await;
    (
        StatusCode::OK,
        Json(serde_json::json!({ "ok": true, "url": valid })),
    )
        .into_response()
}

async fn remote_action(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<RemoteActionRequest>,
) -> Response {
    let device = match require_device(&state, &headers, None).await {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    match req.action.as_str() {
        "playPause" | "next" | "previous" | "volumeUp" | "volumeDown" | "mute" => {
            if !state.settings.read().await.allow_remote_media {
                return (
                    StatusCode::FORBIDDEN,
                    Json(serde_json::json!({ "error": "Remote media controls are disabled" })),
                )
                    .into_response();
            }
            state.send_remote_input(RemoteInputCommand::Media {
                command: req.action.clone(),
            });
            state
                .record_remote_stat("media", &format!("Action: {}", req.action))
                .await;
            state
                .record_activity(
                    "remote",
                    &format!("Remote action ({})", device.device_name),
                    &req.action,
                )
                .await;
            (StatusCode::OK, Json(serde_json::json!({ "ok": true }))).into_response()
        }
        "lock" | "sleep" => {
            if !state.settings.read().await.allow_remote_power {
                return (
                    StatusCode::FORBIDDEN,
                    Json(serde_json::json!({ "error": "Remote Lock & Sleep is disabled in Continuum Settings" })),
                )
                    .into_response();
            }
            state.send_remote_input(RemoteInputCommand::Power {
                command: req.action.clone(),
            });
            state
                .record_remote_stat("power", &format!("Power: {}", req.action))
                .await;
            state
                .record_activity(
                    "remote",
                    &format!("Power action ({})", device.device_name),
                    &req.action,
                )
                .await;
            (StatusCode::OK, Json(serde_json::json!({ "ok": true }))).into_response()
        }
        other => (
            StatusCode::BAD_REQUEST,
            Json(serde_json::json!({ "error": format!("Unsupported action: {other}") })),
        )
            .into_response(),
    }
}

async fn proxy_ios_thumbnail(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(asset_id): AxumPath<String>,
    Query(query): Query<ProxyQuery>,
) -> Response {
    let Some(tok) = extract_bearer(&headers, query.token.as_deref()) else {
        return StatusCode::UNAUTHORIZED.into_response();
    };
    if !state.is_local_proxy_token_valid(&tok).await {
        return StatusCode::UNAUTHORIZED.into_response();
    }
    let label = state.connected_device_label().await;
    let Some((peer_ip, media_port, device_token)) = state.paired_media_target().await else {
        return (
            StatusCode::SERVICE_UNAVAILABLE,
            Json(serde_json::json!({ "error": format!("{label} Photo Library server inactive") })),
        )
            .into_response();
    };
    let size = query.size.unwrap_or(360).clamp(64, 1280);
    let encoded_id = utf8_percent_encode(&asset_id, NON_ALPHANUMERIC).to_string();
    let url = format!("http://{peer_ip}:{media_port}/media/v1/assets/{encoded_id}/thumbnail?size={size}");
    proxy_ios_request(&state.http_client, &url, &device_token, &label).await
}

async fn proxy_ios_original(
    State(state): State<AppState>,
    headers: HeaderMap,
    AxumPath(asset_id): AxumPath<String>,
    Query(query): Query<ProxyQuery>,
) -> Response {
    let Some(tok) = extract_bearer(&headers, query.token.as_deref()) else {
        return StatusCode::UNAUTHORIZED.into_response();
    };
    if !state.is_local_proxy_token_valid(&tok).await {
        return StatusCode::UNAUTHORIZED.into_response();
    }
    let label = state.connected_device_label().await;
    let Some((peer_ip, media_port, device_token)) = state.paired_media_target().await else {
        return (
            StatusCode::SERVICE_UNAVAILABLE,
            Json(serde_json::json!({ "error": format!("{label} Photo Library server inactive") })),
        )
            .into_response();
    };
    let component = match query.component.as_deref() {
        Some("pairedVideo") => "pairedVideo",
        _ => "primary",
    };
    let encoded_id = utf8_percent_encode(&asset_id, NON_ALPHANUMERIC).to_string();
    let url = format!(
        "http://{peer_ip}:{media_port}/media/v1/assets/{encoded_id}/original?component={component}"
    );
    proxy_ios_request(&state.http_client, &url, &device_token, &label).await
}

async fn proxy_ios_request(
    client: &reqwest::Client,
    url: &str,
    device_token: &str,
    label: &str,
) -> Response {
    let upstream = match client
        .get(url)
        .timeout(std::time::Duration::from_secs(60))
        .bearer_auth(device_token)
        .send()
        .await
    {
        Ok(r) => r,
        Err(e) => {
            return (
                StatusCode::BAD_GATEWAY,
                Json(serde_json::json!({ "error": format!("{label} fetch error: {e}") })),
            )
                .into_response();
        }
    };
    let status =
        StatusCode::from_u16(upstream.status().as_u16()).unwrap_or(StatusCode::BAD_GATEWAY);
    let content_type = upstream
        .headers()
        .get(header::CONTENT_TYPE)
        .cloned()
        .unwrap_or_else(|| HeaderValue::from_static("application/octet-stream"));
    let content_len = upstream.headers().get(header::CONTENT_LENGTH).cloned();
    let stream = upstream.bytes_stream();
    let mut resp = Response::new(Body::from_stream(stream));
    *resp.status_mut() = status;
    resp.headers_mut().insert(header::CONTENT_TYPE, content_type);
    if let Some(len) = content_len {
        resp.headers_mut().insert(header::CONTENT_LENGTH, len);
    }
    resp.headers_mut().insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static("private, max-age=180"),
    );
    resp
}

pub fn open_url_on_host(url: &str) {
    #[cfg(target_os = "windows")]
    {
        let _ = std::process::Command::new("rundll32.exe")
            .args(["url.dll,FileProtocolHandler", url])
            .spawn();
    }
    #[cfg(target_os = "macos")]
    {
        let _ = std::process::Command::new("open").arg(url).spawn();
    }
    #[cfg(target_os = "linux")]
    {
        let _ = std::process::Command::new("xdg-open").arg(url).spawn();
    }
}

async fn send_desktop_notification(state: &AppState, title: &str, body: &str) {
    if let Some(handle) = state.app_handle.read().await.as_ref() {
        use tauri_plugin_notification::NotificationExt;
        let _ = handle.notification().builder().title(title).body(body).show();
    }
}

async fn mirror_stream(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<ProxyQuery>,
) -> Response {
    let Some(token) = extract_bearer(&headers, query.token.as_deref()) else {
        return (
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({ "error": "Missing token" })),
        )
            .into_response();
    };
    if !state.is_local_proxy_token_valid(&token).await {
        return (
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({ "error": "Invalid token" })),
        )
            .into_response();
    }

    let rx = state.mirror_frame_tx.subscribe();
    let stream = futures_util::stream::unfold((rx, true), |(mut rx, first)| async move {
        if first {
            let current = rx.borrow().clone();
            if let Some(frame) = current {
                let mut part = Vec::with_capacity(frame.jpeg.len() + 96);
                let header = format!(
                    "--continuumframe\r\nContent-Type: image/jpeg\r\nContent-Length: {}\r\n\r\n",
                    frame.jpeg.len()
                );
                part.extend_from_slice(header.as_bytes());
                part.extend_from_slice(&frame.jpeg);
                part.extend_from_slice(b"\r\n");
                return Some((Ok::<_, std::convert::Infallible>(axum::body::Bytes::from(part)), (rx, false)));
            }
        }
        loop {
            if rx.changed().await.is_err() {
                return None;
            }
            let current = rx.borrow_and_update().clone();
            if let Some(frame) = current {
                let mut part = Vec::with_capacity(frame.jpeg.len() + 96);
                let header = format!(
                    "--continuumframe\r\nContent-Type: image/jpeg\r\nContent-Length: {}\r\n\r\n",
                    frame.jpeg.len()
                );
                part.extend_from_slice(header.as_bytes());
                part.extend_from_slice(&frame.jpeg);
                part.extend_from_slice(b"\r\n");
                return Some((Ok::<_, std::convert::Infallible>(axum::body::Bytes::from(part)), (rx, false)));
            }
        }
    });

    let mut resp = Response::new(Body::from_stream(stream));
    *resp.status_mut() = StatusCode::OK;
    resp.headers_mut().insert(
        header::CONTENT_TYPE,
        HeaderValue::from_static("multipart/x-mixed-replace; boundary=continuumframe"),
    );
    resp.headers_mut().insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static("no-store, no-cache, must-revalidate"),
    );
    resp
}

async fn mirror_snapshot(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<ProxyQuery>,
) -> Response {
    let Some(token) = extract_bearer(&headers, query.token.as_deref()) else {
        return (
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({ "error": "Missing token" })),
        )
            .into_response();
    };
    if !state.is_local_proxy_token_valid(&token).await {
        return (
            StatusCode::UNAUTHORIZED,
            Json(serde_json::json!({ "error": "Invalid token" })),
        )
            .into_response();
    }
    let current = state.mirror_frame_tx.borrow().clone();
    match current {
        Some(frame) => {
            let mut resp = Response::new(Body::from(frame.jpeg.clone()));
            *resp.status_mut() = StatusCode::OK;
            resp.headers_mut()
                .insert(header::CONTENT_TYPE, HeaderValue::from_static("image/jpeg"));
            resp.headers_mut().insert(
                header::CACHE_CONTROL,
                HeaderValue::from_static("no-store"),
            );
            resp
        }
        None => StatusCode::NO_CONTENT.into_response(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::Request;
    use http_body_util::BodyExt;
    use tower::ServiceExt;

    #[tokio::test]
    async fn full_pairing_chunked_upload_download_and_security_flow() {
        let dir = tempfile::tempdir().unwrap();
        let state = AppState::new(dir.path().to_path_buf());
        {
            let mut s = state.settings.write().await;
            s.downloads_dir = dir.path().join("downloads").to_string_lossy().to_string();
            state.save_settings_disk(&s);
        }
        let pin = state.active_pin.read().await.pin.clone();
        let app = build_router(state.clone());

        // 1. /api/v1/info works unauthenticated
        let resp = app
            .clone()
            .oneshot(Request::builder().uri("/api/v1/info").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);

        // 2. Protected route rejects missing token
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/handoff/url")
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"url":"https://apple.com"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::UNAUTHORIZED);

        // 3. Pair with valid PIN
        let body = serde_json::json!({
            "pin": pin,
            "deviceId": "ios-test-1",
            "deviceName": "Test iPhone",
            "deviceModel": "iPhone",
            "iosVersion": "18.2"
        });
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/pair/verify")
                    .header("content-type", "application/json")
                    .body(Body::from(body.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        let pair: PairVerifyResponse = serde_json::from_slice(&bytes).unwrap();
        let auth = format!("Bearer {}", pair.token);

        // 4. Handoff rejects dangerous scheme
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/handoff/url")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"url":"file:///etc/passwd"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::BAD_REQUEST);

        // 5. Remote power rejected when disabled by default
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/remote/action")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"action":"lock"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::FORBIDDEN);

        // 6. Chunked upload with path-traversal attempt and SHA-256 verification
        let part0 = b"Hello ".to_vec();
        let part1 = b"Continuum LAN!".to_vec();
        let mut combined = part0.clone();
        combined.extend_from_slice(&part1);
        use sha2::{Digest, Sha256};
        let digest = hex::encode(Sha256::digest(&combined));

        let init = serde_json::json!({
            "transferId": "tx-1",
            "fileName": "../../evil/greeting.txt",
            "mimeType": "text/plain",
            "sizeBytes": combined.len(),
            "totalChunks": 2,
            "sha256": digest
        });
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload/init")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from(init.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);

        for (i, chunk) in [part0, part1].iter().enumerate() {
            let resp = app
                .clone()
                .oneshot(
                    Request::builder()
                        .method("PUT")
                        .uri(format!("/api/v1/transfers/upload/tx-1/chunk/{i}"))
                        .header("authorization", &auth)
                        .body(Body::from(chunk.clone()))
                        .unwrap(),
                )
                .await
                .unwrap();
            assert_eq!(resp.status(), StatusCode::OK);
        }

        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload/tx-1/complete")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        let done: UploadCompleteResponse = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(done.saved_file_name, "greeting.txt");
        assert_eq!(std::fs::read(&done.saved_path).unwrap(), combined);

        // 7. Range download of offered file
        let offer_path = PathBuf::from(&done.saved_path);
        let offers = crate::transfers::offer_paths_to_iphone(&state, vec![offer_path])
            .await
            .unwrap();
        let dl_id = &offers[0].transfer_id;
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri(format!("/api/v1/transfers/{dl_id}/download"))
                    .header("authorization", &auth)
                    .header("range", "bytes=0-4")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::PARTIAL_CONTENT);
        let slice = resp.into_body().collect().await.unwrap().to_bytes();
        assert_eq!(&slice[..], b"Hello");

        // 8. Quick Chat REST POST + GET + disk persistence
        let chat_payload = serde_json::json!({
            "id": "chat-test-1",
            "sender": "mobile",
            "senderName": "Test Pixel",
            "text": "Quick note https://example.com",
            "timestamp": 1766830000000u64,
            "delivered": false
        });
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/chat/messages")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from(chat_payload.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);

        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/api/v1/chat/messages")
                    .header("authorization", &auth)
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        let list: ChatMessagesResponse = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(list.messages.len(), 1);
        assert!(list.messages[0].delivered);
        assert_eq!(list.messages[0].text, "Quick note https://example.com");

        // Verify persisted on disk
        let reloaded = AppState::new(dir.path().to_path_buf());
        assert_eq!(reloaded.chat_messages.read().await.len(), 1);
    }

    #[tokio::test]
    async fn mirror_snapshot_and_notification_sms_state_flow() {
        let dir = tempfile::tempdir().unwrap();
        let state = AppState::new(dir.path().to_path_buf());
        let proxy_token = state.local_proxy_token.clone();
        let app = build_router(state.clone());

        // Missing token -> 401
        let unauth = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/api/v1/mirror/snapshot")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(unauth.status(), StatusCode::UNAUTHORIZED);

        // Authorized, no frame yet -> 204
        let empty = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri(format!("/api/v1/mirror/snapshot?token={proxy_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(empty.status(), StatusCode::NO_CONTENT);

        // Publish synthetic JPEG frame -> 200 with exact bytes
        let fake_jpeg = vec![0xFF, 0xD8, 0xFF, 0xE0, 0x01, 0x02, 0xFF, 0xD9];
        state.publish_mirror_frame(540, 1200, 0, fake_jpeg.clone());
        let snap = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri(format!("/api/v1/mirror/snapshot?token={proxy_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(snap.status(), StatusCode::OK);
        let body = snap.into_body().collect().await.unwrap().to_bytes();
        assert_eq!(body.to_vec(), fake_jpeg);

        // Reset session clears frame
        state.reset_mirror_session().await;
        assert!(state.mirror_frame_tx.borrow().is_none());

        // Notification upsert & removal
        state
            .upsert_notification(crate::protocol::NotificationItem {
                key: "n-1".into(),
                package_name: "com.whatsapp".into(),
                app_name: "WhatsApp".into(),
                title: "Alex".into(),
                text: "Ping".into(),
                sub_text: None,
                timestamp: 100,
                can_reply: true,
                reply_label: Some("Reply".into()),
                icon_base64: None,
                category: Some("msg".into()),
                is_ongoing: false,
            })
            .await;
        assert_eq!(state.notifications.read().await.len(), 1);
        state.remove_notification("n-1").await;
        assert!(state.notifications.read().await.is_empty());

        // SMS record updates thread list & messages map
        let (threads, msgs) = state
            .record_sms_message(crate::protocol::SmsMessage {
                id: "s-1".into(),
                thread_id: "t-1".into(),
                address: "+15551234567".into(),
                contact_name: Some("Mom".into()),
                body: "Call me".into(),
                timestamp: 200,
                direction: "incoming".into(),
                status: "received".into(),
                read: false,
            })
            .await;
        assert_eq!(threads.len(), 1);
        assert_eq!(threads[0].unread_count, 1);
        assert_eq!(threads[0].snippet, "Call me");
        assert_eq!(msgs.len(), 1);
    }

    async fn setup_paired_app() -> (tempfile::TempDir, AppState, Router, String) {
        let dir = tempfile::tempdir().unwrap();
        let state = AppState::new(dir.path().to_path_buf());
        {
            let mut s = state.settings.write().await;
            s.downloads_dir = dir.path().join("downloads").to_string_lossy().to_string();
            state.save_settings_disk(&s);
        }
        let dev = state
            .register_paired_device(
                "android-test-1".into(),
                "Test Pixel".into(),
                "Pixel 9".into(),
                "Android 15".into(),
                Some("android".into()),
            )
            .await;
        let app = build_router(state.clone());
        let auth = format!("Bearer {}", dev.token);
        (dir, state, app, auth)
    }

    #[tokio::test]
    async fn large_chunked_upload_exceeds_default_2mib_body_limit() {
        let (_dir, state, app, auth) = setup_paired_app().await;
        // 5 MiB total sent via /api/v1/transfers/chunked/* alias with a 4 MiB chunk (> Axum 2 MiB default).
        let chunk0 = vec![0xABu8; 4 * 1024 * 1024];
        let chunk1 = vec![0xCDu8; 1024 * 1024];
        let mut hasher = Sha256::new();
        hasher.update(&chunk0);
        hasher.update(&chunk1);
        let digest = hex::encode(hasher.finalize());
        let total = (chunk0.len() + chunk1.len()) as u64;

        let init = serde_json::json!({
            "transferId": "tx-big-5m",
            "fileName": "video sample.mp4",
            "mimeType": "video/mp4",
            "sizeBytes": total,
            "totalChunks": 2,
            "sha256": digest
        });
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/chunked/init")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from(init.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);

        for (i, data) in [chunk0, chunk1].into_iter().enumerate() {
            let resp = app
                .clone()
                .oneshot(
                    Request::builder()
                        .method("PUT")
                        .uri(format!("/api/v1/transfers/chunked/tx-big-5m/chunk/{i}"))
                        .header("authorization", &auth)
                        .body(Body::from(data))
                        .unwrap(),
                )
                .await
                .unwrap();
            assert_eq!(resp.status(), StatusCode::OK);
        }

        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/chunked/tx-big-5m/complete")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        let done: UploadCompleteResponse = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(done.size_bytes, total);
        assert_eq!(done.saved_file_name, "video sample.mp4");
        assert_eq!(
            state.transfers.read().await.get("tx-big-5m").unwrap().status,
            "completed"
        );
    }

    #[tokio::test]
    async fn zero_byte_and_exact_4mib_boundary_uploads() {
        let (_dir, _state, app, auth) = setup_paired_app().await;

        // 0-byte single-shot upload
        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload")
                    .header("authorization", &auth)
                    .header("x-transfer-id", "tx-zero-ss")
                    .header("x-file-name", "empty.txt")
                    .header("x-file-size", "0")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let done_zero: UploadCompleteResponse =
            serde_json::from_slice(&resp.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(done_zero.size_bytes, 0);

        // 0-byte chunked upload (totalChunks = 0)
        let init_zero = serde_json::json!({
            "transferId": "tx-zero-chunked",
            "fileName": "empty_chunked.bin",
            "mimeType": "application/octet-stream",
            "sizeBytes": 0,
            "totalChunks": 0
        });
        assert_eq!(
            app.clone()
                .oneshot(
                    Request::builder()
                        .method("POST")
                        .uri("/api/v1/transfers/upload/init")
                        .header("authorization", &auth)
                        .header("content-type", "application/json")
                        .body(Body::from(init_zero.to_string()))
                        .unwrap(),
                )
                .await
                .unwrap()
                .status(),
            StatusCode::OK
        );
        let resp_zero_done = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload/tx-zero-chunked/complete")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp_zero_done.status(), StatusCode::OK);

        // Exact 4 MiB single-shot upload (must not return HTTP 413)
        let exact_4m = vec![0x42u8; CHUNK_SIZE_BYTES];
        let resp_4m = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload")
                    .header("authorization", &auth)
                    .header("x-transfer-id", "tx-4m-exact")
                    .header("x-file-name", "four_mib.bin")
                    .header("x-file-size", exact_4m.len().to_string())
                    .body(Body::from(exact_4m))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp_4m.status(), StatusCode::OK);
        let done_4m: UploadCompleteResponse =
            serde_json::from_slice(&resp_4m.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(done_4m.size_bytes, CHUNK_SIZE_BYTES as u64);
    }

    #[tokio::test]
    async fn out_of_order_and_missing_chunks_handling() {
        let (_dir, state, app, auth) = setup_paired_app().await;
        let p0 = b"FIRST-".to_vec();
        let p1 = b"SECOND".to_vec();
        let init = serde_json::json!({
            "transferId": "tx-ooo",
            "fileName": "ordered.txt",
            "mimeType": "text/plain",
            "sizeBytes": p0.len() + p1.len(),
            "totalChunks": 2
        });
        assert_eq!(
            app.clone()
                .oneshot(
                    Request::builder()
                        .method("POST")
                        .uri("/api/v1/transfers/upload/init")
                        .header("authorization", &auth)
                        .header("content-type", "application/json")
                        .body(Body::from(init.to_string()))
                        .unwrap(),
                )
                .await
                .unwrap()
                .status(),
            StatusCode::OK
        );

        // Send chunk 1 first (out of order)
        let r1 = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri("/api/v1/transfers/upload/tx-ooo/chunk/1")
                    .header("authorization", &auth)
                    .body(Body::from(p1.clone()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(r1.status(), StatusCode::OK);

        // Retry chunk 1 -> must NOT double-count bytes_received
        let r1_dup = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri("/api/v1/transfers/upload/tx-ooo/chunk/1")
                    .header("authorization", &auth)
                    .body(Body::from(p1.clone()))
                    .unwrap(),
            )
            .await
            .unwrap();
        let dup_body: UploadChunkResponse =
            serde_json::from_slice(&r1_dup.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(dup_body.bytes_received, p1.len() as u64);

        // Complete early -> 400 AND pending upload preserved so chunk 0 can still arrive
        let early = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload/tx-ooo/complete")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(early.status(), StatusCode::BAD_REQUEST);
        assert!(state.pending_uploads.read().await.contains_key("tx-ooo"));

        // Send chunk 0 and complete cleanly
        assert_eq!(
            app.clone()
                .oneshot(
                    Request::builder()
                        .method("PUT")
                        .uri("/api/v1/transfers/upload/tx-ooo/chunk/0")
                        .header("authorization", &auth)
                        .body(Body::from(p0))
                        .unwrap(),
                )
                .await
                .unwrap()
                .status(),
            StatusCode::OK
        );
        let done_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload/tx-ooo/complete")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from("{}"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(done_resp.status(), StatusCode::OK);
        let done: UploadCompleteResponse =
            serde_json::from_slice(&done_resp.into_body().collect().await.unwrap().to_bytes()).unwrap();
        assert_eq!(std::fs::read(&done.saved_path).unwrap(), b"FIRST-SECOND");
    }

    #[tokio::test]
    async fn upload_abort_reaper_and_ws_disconnect_cleanup() {
        let (_dir, state, app, auth) = setup_paired_app().await;

        // 1. Explicit abort transitions to failed and deletes temp dir
        let init_a = serde_json::json!({
            "transferId": "tx-abort",
            "fileName": "aborted.bin",
            "mimeType": "application/octet-stream",
            "sizeBytes": 100,
            "totalChunks": 2
        });
        assert_eq!(
            app.clone()
                .oneshot(
                    Request::builder()
                        .method("POST")
                        .uri("/api/v1/transfers/upload/init")
                        .header("authorization", &auth)
                        .header("content-type", "application/json")
                        .body(Body::from(init_a.to_string()))
                        .unwrap(),
                )
                .await
                .unwrap()
                .status(),
            StatusCode::OK
        );
        let temp_a = state.pending_uploads.read().await.get("tx-abort").unwrap().temp_dir.clone();
        assert!(temp_a.exists());

        let abort_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload/tx-abort/abort")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"error":"Sender dropped Wi-Fi"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(abort_resp.status(), StatusCode::OK);
        assert!(!temp_a.exists());
        let rec_a = state.transfers.read().await.get("tx-abort").unwrap().clone();
        assert_eq!(rec_a.status, "failed");
        assert_eq!(rec_a.error.as_deref(), Some("Sender dropped Wi-Fi"));

        // 2. Idle reaper transitions abandoned uploads to failed
        let init_b = serde_json::json!({
            "transferId": "tx-stale",
            "fileName": "stale.bin",
            "mimeType": "application/octet-stream",
            "sizeBytes": 100,
            "totalChunks": 1
        });
        app.clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload/init")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from(init_b.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        let reaped = state
            .reap_stale_transfers(
                std::time::Duration::from_secs(0),
                std::time::Duration::from_secs(0),
            )
            .await;
        assert!(reaped >= 1);
        assert_eq!(
            state.transfers.read().await.get("tx-stale").unwrap().status,
            "failed"
        );

        // 3. Disconnect fails queued outgoing download and in-flight upload
        let init_c = serde_json::json!({
            "transferId": "tx-disc",
            "fileName": "disc.bin",
            "mimeType": "application/octet-stream",
            "sizeBytes": 50,
            "totalChunks": 1
        });
        app.clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/api/v1/transfers/upload/init")
                    .header("authorization", &auth)
                    .header("content-type", "application/json")
                    .body(Body::from(init_c.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        let failed = state
            .fail_inflight_transfers_on_disconnect("Device disconnected")
            .await;
        assert!(failed >= 1);
        assert_eq!(
            state.transfers.read().await.get("tx-disc").unwrap().status,
            "failed"
        );
    }

    #[tokio::test]
    async fn download_offered_marks_transfer_completed() {
        let (dir, state, app, auth) = setup_paired_app().await;
        let src = dir.path().join("hello.txt");
        std::fs::write(&src, b"Continuum download test").unwrap();
        let offers = crate::transfers::offer_paths_to_iphone(&state, vec![src])
            .await
            .unwrap();
        let dl_id = offers[0].transfer_id.clone();

        let resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri(format!("/api/v1/transfers/{dl_id}/download"))
                    .header("authorization", &auth)
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let payload = resp.into_body().collect().await.unwrap().to_bytes();
        assert_eq!(&payload[..], b"Continuum download test");
        assert_eq!(
            state.transfers.read().await.get(&dl_id).unwrap().status,
            "completed"
        );
    }
}
