use std::borrow::Cow;
use std::io::Cursor;
use std::time::Duration;

use arboard::{Clipboard, ImageData};
use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use image::{ImageFormat, RgbaImage};
use sha2::{Digest, Sha256};
use tracing::debug;

use crate::protocol::{now_unix_ms, ClipboardPayload, WsMessage};
use crate::state::AppState;

pub fn hash_clipboard(payload: &ClipboardPayload) -> String {
    let mut hasher = Sha256::new();
    hasher.update(payload.kind.as_bytes());
    if let Some(t) = &payload.text {
        // Normalize Windows CRLF -> LF so round-tripped clipboard text never echoes back.
        let normalized = t.replace("\r\n", "\n");
        hasher.update(normalized.as_bytes());
    }
    if let Some(b) = &payload.image_base64 {
        hasher.update(b.as_bytes());
    }
    hex::encode(hasher.finalize())
}

pub fn read_system_clipboard(source_device: &str) -> Result<ClipboardPayload, String> {
    let mut cb = Clipboard::new().map_err(|e| format!("Clipboard unavailable: {e}"))?;

    if let Ok(text) = cb.get_text() {
        if !text.is_empty() {
            return Ok(ClipboardPayload {
                kind: "text".to_string(),
                text: Some(text),
                image_base64: None,
                mime_type: Some("text/plain".to_string()),
                source_device: Some(source_device.to_string()),
                timestamp: Some(now_unix_ms()),
            });
        }
    }

    if let Ok(img) = cb.get_image() {
        let rgba = RgbaImage::from_raw(img.width as u32, img.height as u32, img.bytes.into_owned())
            .ok_or_else(|| "Invalid RGBA clipboard image dimensions".to_string())?;
        let mut png_bytes = Cursor::new(Vec::new());
        rgba.write_to(&mut png_bytes, ImageFormat::Png)
            .map_err(|e| format!("Failed to encode clipboard image PNG: {e}"))?;
        let encoded = BASE64.encode(png_bytes.into_inner());
        return Ok(ClipboardPayload {
            kind: "image".to_string(),
            text: None,
            image_base64: Some(encoded),
            mime_type: Some("image/png".to_string()),
            source_device: Some(source_device.to_string()),
            timestamp: Some(now_unix_ms()),
        });
    }

    Err("Clipboard is empty or contains an unsupported format".to_string())
}

pub fn write_system_clipboard(payload: &ClipboardPayload) -> Result<(), String> {
    let mut cb = Clipboard::new().map_err(|e| format!("Clipboard unavailable: {e}"))?;
    match payload.kind.as_str() {
        "text" => {
            let text = payload
                .text
                .as_deref()
                .ok_or_else(|| "Missing text field for clipboard payload".to_string())?;
            cb.set_text(text.to_string())
                .map_err(|e| format!("Failed to set clipboard text: {e}"))?;
            Ok(())
        }
        "image" => {
            let b64 = payload
                .image_base64
                .as_deref()
                .ok_or_else(|| "Missing imageBase64 field for clipboard payload".to_string())?;
            let bytes = BASE64
                .decode(b64)
                .map_err(|e| format!("Invalid base64 image payload: {e}"))?;
            let decoded = image::load_from_memory(&bytes)
                .map_err(|e| format!("Failed to decode clipboard image: {e}"))?
                .to_rgba8();
            let (w, h) = decoded.dimensions();
            let image_data = ImageData {
                width: w as usize,
                height: h as usize,
                bytes: Cow::Owned(decoded.into_raw()),
            };
            cb.set_image(image_data)
                .map_err(|e| format!("Failed to set clipboard image: {e}"))?;
            Ok(())
        }
        other => Err(format!("Unsupported clipboard kind: {other}")),
    }
}

pub async fn apply_incoming_clipboard(state: &AppState, payload: ClipboardPayload, source: &str) -> Result<(), String> {
    let hash = hash_clipboard(&payload);
    // Mark hash & suppression window before writing so the polling watcher never echoes it back.
    *state.last_clipboard_hash.write().await = Some(hash);
    *state.last_clipboard.write().await = Some(payload.clone());
    *state.clipboard_suppress_until.write().await =
        Some(std::time::Instant::now() + Duration::from_millis(2500));

    let write_payload = payload.clone();
    let res = tokio::task::spawn_blocking(move || write_system_clipboard(&write_payload))
        .await
        .map_err(|e| format!("Clipboard task failed: {e}"))
        .and_then(|r| r);
    if let Err(ref e) = res {
        debug!("System clipboard write skipped/failed: {e}");
    }

    state.emit_event("continuum://clipboard-updated", payload.clone());
    let detail = match payload.kind.as_str() {
        "text" => payload
            .text
            .as_deref()
            .map(|t| {
                if t.chars().count() > 64 {
                    format!("{}…", t.chars().take(64).collect::<String>())
                } else {
                    t.to_string()
                }
            })
            .unwrap_or_default(),
        _ => "Image synced (PNG)".to_string(),
    };
    state
        .record_activity("clipboard", &format!("Clipboard from {source}"), &detail)
        .await;
    res
}

pub fn spawn_clipboard_watcher(state: AppState) {
    tokio::spawn(async move {
        let mut ticker = tokio::time::interval(Duration::from_millis(900));
        loop {
            ticker.tick().await;
            let auto_sync = state.settings.read().await.auto_sync_clipboard;
            if !auto_sync || state.connected_device.read().await.is_none() {
                continue;
            }
            if let Some(until) = *state.clipboard_suppress_until.read().await {
                if std::time::Instant::now() < until {
                    continue;
                }
            }
            let pc_name = state.settings.read().await.pc_name.clone();
            let snapshot = tokio::task::spawn_blocking(move || read_system_clipboard(&pc_name)).await;
            let Ok(Ok(payload)) = snapshot else {
                continue;
            };
            // Avoid auto-broadcasting massive raw PNGs (> 16 MB encoded)
            if let Some(img) = &payload.image_base64 {
                if img.len() > 16 * 1024 * 1024 {
                    continue;
                }
            }
            let hash = hash_clipboard(&payload);
            let unchanged = state.last_clipboard_hash.read().await.as_deref() == Some(hash.as_str());
            if unchanged {
                continue;
            }
            *state.last_clipboard_hash.write().await = Some(hash);
            *state.last_clipboard.write().await = Some(payload.clone());
            state.emit_event("continuum://clipboard-updated", payload.clone());

            let pc_source = state.settings.read().await.pc_name.clone();
            let _ = state
                .send_ws(WsMessage::ClipboardSync {
                    kind: payload.kind,
                    text: payload.text,
                    image_base64: payload.image_base64,
                    mime_type: payload.mime_type,
                    timestamp: now_unix_ms(),
                    source: pc_source,
                })
                .await;
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clipboard_hash_normalizes_crlf_to_prevent_echo_loop() {
        let lf = ClipboardPayload {
            kind: "text".to_string(),
            text: Some("line1\nline2\nline3".to_string()),
            image_base64: None,
            mime_type: Some("text/plain".to_string()),
            source_device: Some("Pixel".to_string()),
            timestamp: Some(1),
        };
        let crlf = ClipboardPayload {
            text: Some("line1\r\nline2\r\nline3".to_string()),
            source_device: Some("Windows PC".to_string()),
            timestamp: Some(2),
            ..lf.clone()
        };
        assert_eq!(hash_clipboard(&lf), hash_clipboard(&crlf));
    }
}
