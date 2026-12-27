use std::path::PathBuf;
use std::time::Instant;

use futures_util::StreamExt;
use percent_encoding::{percent_decode_str, utf8_percent_encode, NON_ALPHANUMERIC};
use serde::{Deserialize, Serialize};
use tokio::io::AsyncWriteExt;
use uuid::Uuid;

use crate::protocol::{
    now_iso, AlbumsResponse, AssetsPageResponse, PhotoAssetDTO, TransferRecord,
};
use crate::state::AppState;
use crate::transfers::{guess_mime_type, unique_destination_path};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadedMediaResult {
    pub asset_id: String,
    pub saved_paths: Vec<String>,
    pub transfer_ids: Vec<String>,
}

fn http_client() -> reqwest::Client {
    reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(120))
        .connect_timeout(std::time::Duration::from_secs(5))
        .build()
        .expect("build reqwest client")
}

pub async fn fetch_ios_albums(state: &AppState) -> Result<AlbumsResponse, String> {
    let (peer_ip, media_port, token) = state
        .paired_media_target()
        .await
        .ok_or_else(|| "iPhone Photo Library server is inactive. Open Continuum on your iPhone to browse photos.".to_string())?;
    let url = format!("http://{peer_ip}:{media_port}/media/v1/albums");
    let resp = http_client()
        .get(&url)
        .bearer_auth(&token)
        .send()
        .await
        .map_err(|e| format!("Failed to reach iPhone media server: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("iPhone returned HTTP {}", resp.status()));
    }
    resp.json::<AlbumsResponse>()
        .await
        .map_err(|e| format!("Invalid albums payload from iPhone: {e}"))
}

pub async fn fetch_ios_assets(
    state: &AppState,
    album_id: &str,
    offset: usize,
    limit: usize,
) -> Result<AssetsPageResponse, String> {
    let (peer_ip, media_port, token) = state
        .paired_media_target()
        .await
        .ok_or_else(|| "iPhone Photo Library server is inactive. Keep Continuum open in the foreground on iPhone.".to_string())?;
    let encoded_album = utf8_percent_encode(album_id, NON_ALPHANUMERIC).to_string();
    let url = format!(
        "http://{peer_ip}:{media_port}/media/v1/albums/{encoded_album}/assets?offset={offset}&limit={limit}"
    );
    let resp = http_client()
        .get(&url)
        .bearer_auth(&token)
        .send()
        .await
        .map_err(|e| format!("Failed to load iPhone assets: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("iPhone returned HTTP {}", resp.status()));
    }
    resp.json::<AssetsPageResponse>()
        .await
        .map_err(|e| format!("Invalid assets payload from iPhone: {e}"))
}

async fn download_component(
    state: &AppState,
    asset: &PhotoAssetDTO,
    component: &str,
) -> Result<(String, String), String> {
    let (peer_ip, media_port, token) = state
        .paired_media_target()
        .await
        .ok_or_else(|| "iPhone Photo Library server is inactive.".to_string())?;

    let encoded_id = utf8_percent_encode(&asset.id, NON_ALPHANUMERIC).to_string();
    let url = format!(
        "http://{peer_ip}:{media_port}/media/v1/assets/{encoded_id}/original?component={component}"
    );
    let resp = http_client()
        .get(&url)
        .bearer_auth(&token)
        .send()
        .await
        .map_err(|e| format!("Failed to download media component: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("iPhone media download failed: HTTP {}", resp.status()));
    }

    let raw_name = resp
        .headers()
        .get("x-continuum-filename")
        .and_then(|v| v.to_str().ok())
        .map(|s| percent_decode_str(s).decode_utf8_lossy().to_string())
        .unwrap_or_else(|| {
            if component == "pairedVideo" {
                let stem = std::path::Path::new(&asset.filename)
                    .file_stem()
                    .and_then(|s| s.to_str())
                    .unwrap_or("live_photo");
                format!("{stem}.MOV")
            } else {
                asset.filename.clone()
            }
        });

    let total_bytes = resp.content_length().unwrap_or(asset.file_size);
    let downloads_dir = PathBuf::from(&state.settings.read().await.downloads_dir);
    let (saved_name, dest_path) = unique_destination_path(&downloads_dir, &raw_name);
    let transfer_id = Uuid::new_v4().to_string();
    let mime_type = guess_mime_type(&saved_name);

    let created_at = now_iso();
    let mut record = TransferRecord {
        transfer_id: transfer_id.clone(),
        file_name: saved_name.clone(),
        mime_type,
        direction: "upload".to_string(),
        size_bytes: total_bytes,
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
    state.upsert_transfer(record.clone()).await;

    let mut file = tokio::fs::File::create(&dest_path)
        .await
        .map_err(|e| format!("Failed to create destination file: {e}"))?;

    let mut stream = resp.bytes_stream();
    let started = Instant::now();
    let mut downloaded: u64 = 0;
    let mut last_emit = Instant::now();

    while let Some(chunk_res) = stream.next().await {
        let chunk = match chunk_res {
            Ok(c) => c,
            Err(e) => {
                record.status = "failed".to_string();
                record.error = Some(e.to_string());
                record.updated_at = now_iso();
                state.upsert_transfer(record).await;
                let _ = tokio::fs::remove_file(&dest_path).await;
                return Err(format!("Stream interrupted: {e}"));
            }
        };
        file.write_all(&chunk)
            .await
            .map_err(|e| format!("Disk write error: {e}"))?;
        downloaded += chunk.len() as u64;

        if last_emit.elapsed().as_millis() >= 120 {
            let elapsed = started.elapsed().as_secs_f64().max(0.001);
            let speed = downloaded as f64 / elapsed;
            record.bytes_transferred = downloaded;
            record.size_bytes = total_bytes.max(downloaded);
            record.speed_bytes_per_sec = speed;
            record.eta_seconds = if total_bytes > downloaded && speed > 0.0 {
                Some((total_bytes - downloaded) as f64 / speed)
            } else {
                None
            };
            record.updated_at = now_iso();
            state.upsert_transfer(record.clone()).await;
            last_emit = Instant::now();
        }
    }

    file.flush()
        .await
        .map_err(|e| format!("Disk flush error: {e}"))?;

    let elapsed = started.elapsed().as_secs_f64().max(0.001);
    record.bytes_transferred = downloaded;
    record.size_bytes = downloaded;
    record.speed_bytes_per_sec = downloaded as f64 / elapsed;
    record.eta_seconds = Some(0.0);
    record.status = "completed".to_string();
    record.updated_at = now_iso();
    state.upsert_transfer(record).await;

    Ok((transfer_id, dest_path.to_string_lossy().to_string()))
}

pub async fn download_ios_asset(
    state: &AppState,
    asset: PhotoAssetDTO,
    include_live_photo_video: bool,
) -> Result<DownloadedMediaResult, String> {
    let mut saved_paths = Vec::new();
    let mut transfer_ids = Vec::new();

    let (tid, path) = download_component(state, &asset, "primary").await?;
    transfer_ids.push(tid);
    saved_paths.push(path);

    if include_live_photo_video && asset.has_live_photo {
        if let Ok((v_tid, v_path)) = download_component(state, &asset, "pairedVideo").await {
            transfer_ids.push(v_tid);
            saved_paths.push(v_path);
        }
    }

    let summary = if saved_paths.len() == 2 {
        format!("{} (Live Photo pair)", asset.filename)
    } else {
        asset.filename.clone()
    };
    state
        .record_activity("photo", "Saved from iPhone Photos", &summary)
        .await;

    Ok(DownloadedMediaResult {
        asset_id: asset.id,
        saved_paths,
        transfer_ids,
    })
}
