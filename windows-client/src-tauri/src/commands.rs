use std::path::PathBuf;

use tauri::State;
use tauri_plugin_dialog::DialogExt;

use crate::clipboard::{hash_clipboard, read_system_clipboard, write_system_clipboard};
use crate::ios_photos::{download_ios_asset as dl_asset, fetch_ios_albums, fetch_ios_assets, DownloadedMediaResult};
use crate::protocol::{
    now_iso, now_unix_ms, validate_handoff_url, AlbumsResponse, AppSettings, AssetsPageResponse,
    BootstrapState, ClipboardPayload, PairingCodeInfo, PhotoAssetDTO, RemoteStats, TransferRecord,
    WsMessage,
};
use crate::state::AppState;
use crate::transfers::offer_paths_to_iphone;

#[tauri::command]
pub async fn get_bootstrap_state(state: State<'_, AppState>) -> Result<BootstrapState, String> {
    Ok(state.bootstrap_state().await)
}

#[tauri::command]
pub async fn refresh_pairing_code(state: State<'_, AppState>) -> Result<PairingCodeInfo, String> {
    Ok(state.refresh_pin().await)
}

#[tauri::command]
pub async fn unpair_device(state: State<'_, AppState>, device_id: String) -> Result<bool, String> {
    let removed = state.unpair_device(&device_id).await;
    let bootstrap = state.bootstrap_state().await;
    state.emit_event("continuum://paired-devices-updated", bootstrap.paired_devices);
    Ok(removed)
}

#[tauri::command]
pub async fn update_settings(
    state: State<'_, AppState>,
    settings: AppSettings,
) -> Result<AppSettings, String> {
    let _ = std::fs::create_dir_all(&settings.downloads_dir);
    *state.settings.write().await = settings.clone();
    state.save_settings_disk(&settings);
    state.emit_event("continuum://settings-updated", settings.clone());
    Ok(settings)
}

#[tauri::command]
pub async fn pick_download_folder(app: tauri::AppHandle) -> Result<Option<String>, String> {
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog().file().pick_folder(move |folder| {
        let _ = tx.send(folder.map(|p| p.to_string()));
    });
    rx.await.map_err(|e| format!("Dialog failed: {e}"))
}

#[tauri::command]
pub async fn get_ios_albums(state: State<'_, AppState>) -> Result<AlbumsResponse, String> {
    fetch_ios_albums(&state).await
}

#[tauri::command]
pub async fn get_ios_assets(
    state: State<'_, AppState>,
    album_id: String,
    offset: usize,
    limit: usize,
) -> Result<AssetsPageResponse, String> {
    fetch_ios_assets(&state, &album_id, offset, limit).await
}

#[tauri::command]
pub async fn download_ios_asset(
    state: State<'_, AppState>,
    asset: PhotoAssetDTO,
    include_live_photo_video: bool,
) -> Result<DownloadedMediaResult, String> {
    dl_asset(&state, asset, include_live_photo_video).await
}

#[tauri::command]
pub async fn download_ios_assets_batch(
    state: State<'_, AppState>,
    assets: Vec<PhotoAssetDTO>,
    include_live_photo_video: bool,
) -> Result<Vec<DownloadedMediaResult>, String> {
    let mut results = Vec::new();
    for asset in assets {
        results.push(dl_asset(&state, asset, include_live_photo_video).await?);
    }
    Ok(results)
}

#[tauri::command]
pub async fn offer_files_to_iphone(
    state: State<'_, AppState>,
    paths: Vec<String>,
) -> Result<Vec<TransferRecord>, String> {
    let path_bufs = paths.into_iter().map(PathBuf::from).collect();
    offer_paths_to_iphone(&state, path_bufs).await
}

#[tauri::command]
pub async fn pick_and_send_files(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
) -> Result<Vec<TransferRecord>, String> {
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog().file().pick_files(move |files| {
        let paths = files
            .unwrap_or_default()
            .into_iter()
            .filter_map(|fp| fp.into_path().ok())
            .collect::<Vec<_>>();
        let _ = tx.send(paths);
    });
    let paths = rx.await.map_err(|e| format!("Dialog failed: {e}"))?;
    if paths.is_empty() {
        return Ok(Vec::new());
    }
    offer_paths_to_iphone(&state, paths).await
}

#[tauri::command]
pub async fn pick_and_send_folder(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
) -> Result<Vec<TransferRecord>, String> {
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog().file().pick_folder(move |folder| {
        let _ = tx.send(folder.and_then(|fp| fp.into_path().ok()));
    });
    let folder = rx.await.map_err(|e| format!("Dialog failed: {e}"))?;
    let Some(dir) = folder else {
        return Ok(Vec::new());
    };
    offer_paths_to_iphone(&state, vec![dir]).await
}

#[tauri::command]
pub async fn cancel_transfer(
    state: State<'_, AppState>,
    transfer_id: String,
) -> Result<bool, String> {
    if let Some(offer) = state.offered_downloads.write().await.remove(&transfer_id) {
        if offer.is_temp_archive {
            let _ = tokio::fs::remove_file(&offer.file_path).await;
        }
    }
    if let Some(pending) = state.pending_uploads.write().await.remove(&transfer_id) {
        let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;
    }
    let existing = state.transfers.read().await.get(&transfer_id).cloned();
    if let Some(mut rec) = existing {
        rec.status = "cancelled".to_string();
        rec.speed_bytes_per_sec = 0.0;
        rec.eta_seconds = None;
        rec.updated_at = now_iso();
        state.upsert_transfer_throttled(rec).await;
        return Ok(true);
    }
    Ok(false)
}

#[tauri::command]
pub async fn reveal_in_folder(path: String) -> Result<(), String> {
    let target = PathBuf::from(&path);
    let open_dir = if target.is_dir() {
        target.clone()
    } else {
        target
            .parent()
            .map(|p| p.to_path_buf())
            .unwrap_or_else(|| target.clone())
    };
    #[cfg(target_os = "windows")]
    {
        if target.is_file() {
            let _ = std::process::Command::new("explorer.exe")
                .args(["/select,", &target.to_string_lossy()])
                .spawn();
        } else {
            let _ = std::process::Command::new("explorer.exe")
                .arg(open_dir)
                .spawn();
        }
    }
    #[cfg(target_os = "macos")]
    {
        let _ = std::process::Command::new("open")
            .args(["-R", &target.to_string_lossy()])
            .spawn();
    }
    #[cfg(target_os = "linux")]
    {
        let _ = std::process::Command::new("xdg-open").arg(open_dir).spawn();
    }
    Ok(())
}

#[tauri::command]
pub async fn push_clipboard_to_iphone(
    state: State<'_, AppState>,
) -> Result<ClipboardPayload, String> {
    let pc_name = state.settings.read().await.pc_name.clone();
    let payload = tokio::task::spawn_blocking(move || read_system_clipboard(&pc_name))
        .await
        .map_err(|e| format!("Clipboard task failed: {e}"))??;
    let hash = hash_clipboard(&payload);
    *state.last_clipboard_hash.write().await = Some(hash);
    *state.last_clipboard.write().await = Some(payload.clone());
    state.emit_event("continuum://clipboard-updated", payload.clone());

    let pc_source = state.settings.read().await.pc_name.clone();
    let sent = state
        .send_ws(WsMessage::ClipboardSync {
            kind: payload.kind.clone(),
            text: payload.text.clone(),
            image_base64: payload.image_base64.clone(),
            mime_type: payload.mime_type.clone(),
            timestamp: now_unix_ms(),
            source: pc_source,
        })
        .await;
    let label = state.connected_device_label().await;
    let title = if sent {
        format!("Pushed clipboard to {label}")
    } else {
        format!("Clipboard captured ({label} offline)")
    };
    let detail = payload
        .text
        .clone()
        .unwrap_or_else(|| "PNG Image".to_string());
    state.record_activity("clipboard", &title, &detail).await;
    Ok(payload)
}

#[tauri::command]
pub async fn pull_clipboard_from_iphone(
    state: State<'_, AppState>,
) -> Result<Option<ClipboardPayload>, String> {
    let last = state.last_clipboard.read().await.clone();
    if let Some(ref payload) = last {
        let hash = hash_clipboard(payload);
        *state.last_clipboard_hash.write().await = Some(hash);
        *state.clipboard_suppress_until.write().await =
            Some(std::time::Instant::now() + std::time::Duration::from_millis(2500));
        let to_write = payload.clone();
        let _ = tokio::task::spawn_blocking(move || write_system_clipboard(&to_write)).await;
        state
            .record_activity("clipboard", "Applied last synced clipboard", &payload.kind)
            .await;
    }
    Ok(last)
}

#[tauri::command]
pub async fn send_url_to_iphone(state: State<'_, AppState>, url: String) -> Result<String, String> {
    let valid = validate_handoff_url(&url)?;
    let sent = state.send_ws(WsMessage::OpenUrl { url: valid.clone() }).await;
    let label = state.connected_device_label().await;
    let title = if sent {
        format!("Sent URL to {label}")
    } else {
        format!("URL validated (connect {label} to hand off)")
    };
    state.record_activity("url", &title, &valid).await;
    Ok(valid)
}

#[tauri::command]
pub async fn get_remote_stats(state: State<'_, AppState>) -> Result<RemoteStats, String> {
    Ok(state.remote_stats.read().await.clone())
}

#[tauri::command]
pub async fn trigger_local_media_test(
    state: State<'_, AppState>,
    command: String,
) -> Result<(), String> {
    match command.as_str() {
        "playPause" | "next" | "previous" | "volumeUp" | "volumeDown" | "mute" => {
            state.send_remote_input(crate::state::RemoteInputCommand::Media {
                command: command.clone(),
            });
            state
                .record_remote_stat("media", &format!("Local test: {command}"))
                .await;
            Ok(())
        }
        other => Err(format!("Unsupported media command: {other}")),
    }
}

#[tauri::command]
pub async fn get_chat_messages(
    state: State<'_, AppState>,
) -> Result<Vec<crate::protocol::ChatMessage>, String> {
    Ok(state.chat_messages.read().await.clone())
}

#[tauri::command]
pub async fn pick_chat_attachments(app: tauri::AppHandle) -> Result<Vec<String>, String> {
    let (tx, rx) = tokio::sync::oneshot::channel();
    app.dialog().file().pick_files(move |files| {
        let paths = files
            .unwrap_or_default()
            .into_iter()
            .filter_map(|fp| fp.into_path().ok())
            .map(|p| p.to_string_lossy().to_string())
            .collect::<Vec<_>>();
        let _ = tx.send(paths);
    });
    rx.await.map_err(|e| format!("Dialog failed: {e}"))
}

#[tauri::command]
pub async fn send_chat_message(
    state: State<'_, AppState>,
    text: String,
    attachment_paths: Vec<String>,
) -> Result<Vec<crate::protocol::ChatMessage>, String> {
    use base64::engine::general_purpose::STANDARD as BASE64;
    use base64::Engine;
    use crate::protocol::{ChatAttachment, ChatMessage};
    use uuid::Uuid;

    let pc_name = state.settings.read().await.pc_name.clone();
    let mut created: Vec<ChatMessage> = Vec::new();
    let trimmed = text.trim().to_string();

    if attachment_paths.is_empty() {
        if trimmed.is_empty() {
            return Err("Message cannot be empty".to_string());
        }
        let msg = ChatMessage {
            id: Uuid::new_v4().to_string(),
            sender: "pc".to_string(),
            sender_name: pc_name,
            text: trimmed,
            timestamp: now_unix_ms(),
            delivered: false,
            attachment: None,
        };
        let saved = state.append_or_update_chat_message(msg.clone()).await;
        state.emit_event("continuum://chat-message", saved.clone());
        let _ = state
            .send_ws(WsMessage::ChatMessage {
                message: saved.clone(),
            })
            .await;
        state
            .record_activity("chat", "Sent Quick Chat message", &saved.text)
            .await;
        created.push(saved);
        return Ok(created);
    }

    let path_bufs: Vec<PathBuf> = attachment_paths.into_iter().map(PathBuf::from).collect();
    let offers = offer_paths_to_iphone(&state, path_bufs.clone()).await?;

    for (idx, offer) in offers.into_iter().enumerate() {
        let maybe_thumb = path_bufs.get(idx).and_then(|p| {
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            if !matches!(ext.as_str(), "png" | "jpg" | "jpeg" | "webp" | "gif") {
                return None;
            }
            let img = image::open(p).ok()?;
            let thumb = img.thumbnail(320, 320);
            let mut buf = std::io::Cursor::new(Vec::new());
            thumb.write_to(&mut buf, image::ImageFormat::Jpeg).ok()?;
            Some(BASE64.encode(buf.into_inner()))
        });

        let attachment = ChatAttachment {
            transfer_id: offer.transfer_id.clone(),
            file_name: offer.file_name.clone(),
            mime_type: offer.mime_type.clone(),
            size_bytes: offer.size_bytes,
            download_path: Some(format!("/api/v1/transfers/{}/download", offer.transfer_id)),
            local_path: offer.local_path.clone(),
            thumbnail_base64: maybe_thumb,
        };

        let msg = ChatMessage {
            id: Uuid::new_v4().to_string(),
            sender: "pc".to_string(),
            sender_name: pc_name.clone(),
            text: if idx == 0 { trimmed.clone() } else { String::new() },
            timestamp: now_unix_ms() + idx as u64,
            delivered: false,
            attachment: Some(attachment),
        };
        let saved = state.append_or_update_chat_message(msg).await;
        state.emit_event("continuum://chat-message", saved.clone());
        let _ = state
            .send_ws(WsMessage::ChatMessage {
                message: saved.clone(),
            })
            .await;
        state
            .record_activity("chat", "Sent attachment in Quick Chat", &offer.file_name)
            .await;
        created.push(saved);
    }

    Ok(created)
}

#[tauri::command]
pub async fn clear_chat_history(state: State<'_, AppState>) -> Result<(), String> {
    state.clear_chat_messages().await;
    Ok(())
}

#[tauri::command]
pub async fn get_notifications(
    state: State<'_, AppState>,
) -> Result<Vec<crate::protocol::NotificationItem>, String> {
    Ok(state.notifications.read().await.clone())
}

#[tauri::command]
pub async fn reply_notification(
    state: State<'_, AppState>,
    key: String,
    reply_text: String,
) -> Result<bool, String> {
    let trimmed = reply_text.trim().to_string();
    if trimmed.is_empty() {
        return Err("Reply cannot be empty".to_string());
    }
    let sent = state
        .send_ws(WsMessage::NotificationReply {
            key,
            reply_text: trimmed.clone(),
        })
        .await;
    if !sent {
        return Err("Android device is not connected.".to_string());
    }
    state
        .record_activity("notification", "Replied to phone notification", &trimmed)
        .await;
    Ok(true)
}

#[tauri::command]
pub async fn dismiss_notification(state: State<'_, AppState>, key: String) -> Result<bool, String> {
    let updated = state.remove_notification(&key).await;
    state.emit_event("continuum://notifications-updated", updated);
    let sent = state.send_ws(WsMessage::NotificationDismiss { key }).await;
    Ok(sent)
}

#[tauri::command]
pub async fn request_notifications_sync(state: State<'_, AppState>) -> Result<bool, String> {
    Ok(state.send_ws(WsMessage::NotificationRequestSync).await)
}

#[tauri::command]
pub async fn get_sms_threads(
    state: State<'_, AppState>,
) -> Result<Vec<crate::protocol::SmsThread>, String> {
    Ok(state.sms_threads.read().await.clone())
}

#[tauri::command]
pub async fn get_sms_messages(
    state: State<'_, AppState>,
    thread_id: String,
) -> Result<Vec<crate::protocol::SmsMessage>, String> {
    Ok(state
        .sms_messages
        .read()
        .await
        .get(&thread_id)
        .cloned()
        .unwrap_or_default())
}

#[tauri::command]
pub async fn request_sms_threads(state: State<'_, AppState>) -> Result<bool, String> {
    Ok(state
        .send_ws(WsMessage::SmsRequestThreads { limit: Some(50) })
        .await)
}

#[tauri::command]
pub async fn request_sms_messages(
    state: State<'_, AppState>,
    thread_id: String,
) -> Result<bool, String> {
    Ok(state
        .send_ws(WsMessage::SmsRequestMessages {
            thread_id,
            limit: Some(80),
        })
        .await)
}

#[tauri::command]
pub async fn send_sms(
    state: State<'_, AppState>,
    address: String,
    body: String,
) -> Result<String, String> {
    let clean_addr = address.trim().to_string();
    let clean_body = body.trim().to_string();
    if clean_addr.is_empty() {
        return Err("Recipient phone number is required.".to_string());
    }
    if clean_body.is_empty() {
        return Err("SMS message body cannot be empty.".to_string());
    }
    let request_id = uuid::Uuid::new_v4().to_string();
    let sent = state
        .send_ws(WsMessage::SmsSend {
            request_id: request_id.clone(),
            address: clean_addr.clone(),
            body: clean_body.clone(),
        })
        .await;
    if !sent {
        return Err("Android device is not connected.".to_string());
    }
    state
        .record_activity("sms", &format!("Sending SMS to {clean_addr}"), &clean_body)
        .await;
    Ok(request_id)
}

#[tauri::command]
pub async fn get_mirror_state(
    state: State<'_, AppState>,
) -> Result<crate::protocol::MirrorState, String> {
    Ok(state.mirror_state.read().await.clone())
}

#[tauri::command]
pub async fn start_screen_mirror(
    state: State<'_, AppState>,
    max_width: Option<u32>,
    fps: Option<u32>,
    quality: Option<u32>,
) -> Result<bool, String> {
    let sent = state
        .send_ws(WsMessage::MirrorStart {
            max_width,
            fps,
            quality,
        })
        .await;
    if !sent {
        return Err("Android device is not connected.".to_string());
    }
    state
        .record_activity("mirror", "Requested Android screen mirror", "Waiting for device stream")
        .await;
    Ok(true)
}

#[tauri::command]
pub async fn stop_screen_mirror(state: State<'_, AppState>) -> Result<bool, String> {
    let sent = state.send_ws(WsMessage::MirrorStop).await;
    state.reset_mirror_session().await;
    Ok(sent)
}

#[tauri::command]
pub async fn send_mirror_touch(
    state: State<'_, AppState>,
    action: String,
    x: f64,
    y: f64,
    end_x: Option<f64>,
    end_y: Option<f64>,
    duration_ms: Option<u64>,
) -> Result<bool, String> {
    let clamped_x = x.clamp(0.0, 1.0);
    let clamped_y = y.clamp(0.0, 1.0);
    let clamped_end_x = end_x.map(|v| v.clamp(0.0, 1.0));
    let clamped_end_y = end_y.map(|v| v.clamp(0.0, 1.0));
    Ok(state
        .send_ws(WsMessage::MirrorTouch {
            action,
            x: clamped_x,
            y: clamped_y,
            end_x: clamped_end_x,
            end_y: clamped_end_y,
            duration_ms,
        })
        .await)
}

#[tauri::command]
pub async fn send_mirror_key(state: State<'_, AppState>, action: String) -> Result<bool, String> {
    Ok(state.send_ws(WsMessage::MirrorKey { action }).await)
}

#[tauri::command]
pub async fn send_mirror_text(state: State<'_, AppState>, text: String) -> Result<bool, String> {
    if text.is_empty() {
        return Ok(false);
    }
    Ok(state.send_ws(WsMessage::MirrorText { text }).await)
}
