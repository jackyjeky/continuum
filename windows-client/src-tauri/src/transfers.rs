use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};
use uuid::Uuid;
use walkdir::WalkDir;
use zip::write::SimpleFileOptions;
use zip::ZipWriter;

use crate::protocol::{now_iso, sanitize_filename, TransferRecord, WsMessage};
use crate::state::{AppState, OfferedDownload};

/// Resolves a unique destination path inside `downloads_dir`, appending ` (1)`, ` (2)`, etc.
pub fn unique_destination_path(downloads_dir: &Path, raw_name: &str) -> (String, PathBuf) {
    let clean = sanitize_filename(raw_name);
    let _ = fs::create_dir_all(downloads_dir);

    let candidate = downloads_dir.join(&clean);
    if !candidate.exists() {
        return (clean, candidate);
    }

    let path_obj = Path::new(&clean);
    let stem = path_obj
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("file");
    let ext = path_obj.extension().and_then(|e| e.to_str());

    for n in 1..10_000 {
        let name = match ext {
            Some(e) if !e.is_empty() => format!("{stem} ({n}).{e}"),
            _ => format!("{stem} ({n})"),
        };
        let p = downloads_dir.join(&name);
        if !p.exists() {
            return (name, p);
        }
    }

    let fallback = format!("{}_{}", Uuid::new_v4(), clean);
    let p = downloads_dir.join(&fallback);
    (fallback, p)
}

pub fn guess_mime_type(file_name: &str) -> String {
    let ext = Path::new(file_name)
        .extension()
        .and_then(|s| s.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    match ext.as_str() {
        "heic" => "image/heic",
        "heif" => "image/heif",
        "jpg" | "jpeg" => "image/jpeg",
        "png" => "image/png",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "mov" => "video/quicktime",
        "mp4" | "m4v" => "video/mp4",
        "mp3" => "audio/mpeg",
        "m4a" => "audio/mp4",
        "wav" => "audio/wav",
        "pdf" => "application/pdf",
        "zip" => "application/zip",
        "txt" | "md" | "log" => "text/plain",
        "json" => "application/json",
        _ => "application/octet-stream",
    }
    .to_string()
}

pub fn zip_directory_to_temp(dir_path: &Path, temp_dir: &Path) -> Result<(String, PathBuf, u64), String> {
    if !dir_path.is_dir() {
        return Err("Selected path is not a folder".to_string());
    }
    let _ = fs::create_dir_all(temp_dir);
    let base_name = dir_path
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("Folder");
    let archive_name = sanitize_filename(&format!("{base_name}.zip"));
    let out_path = temp_dir.join(format!("{}_{}", Uuid::new_v4(), archive_name));

    let file = File::create(&out_path).map_err(|e| format!("Failed to create zip file: {e}"))?;
    let mut zip = ZipWriter::new(file);
    let options = SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated)
        .unix_permissions(0o644);

    let mut buffer = [0u8; 64 * 1024];
    for entry in WalkDir::new(dir_path).follow_links(false) {
        let entry = entry.map_err(|e| format!("WalkDir error: {e}"))?;
        let path = entry.path();
        if path == dir_path {
            continue;
        }
        let rel = path
            .strip_prefix(dir_path)
            .map_err(|e| format!("Strip prefix error: {e}"))?;
        let name = rel.to_string_lossy().replace('\\', "/");

        if path.is_dir() {
            let dir_entry = if name.ends_with('/') {
                name
            } else {
                format!("{name}/")
            };
            zip.add_directory(dir_entry, options)
                .map_err(|e| format!("Zip dir error: {e}"))?;
        } else if path.is_file() {
            zip.start_file(name, options)
                .map_err(|e| format!("Zip start file error: {e}"))?;
            let mut f = File::open(path).map_err(|e| format!("Open file error: {e}"))?;
            loop {
                let n = f
                    .read(&mut buffer)
                    .map_err(|e| format!("Read file error: {e}"))?;
                if n == 0 {
                    break;
                }
                zip.write_all(&buffer[..n])
                    .map_err(|e| format!("Zip write error: {e}"))?;
            }
        }
    }

    let mut finished = zip
        .finish()
        .map_err(|e| format!("Zip finish error: {e}"))?;
    finished
        .flush()
        .map_err(|e| format!("Zip flush error: {e}"))?;
    let size = fs::metadata(&out_path)
        .map_err(|e| format!("Stat zip error: {e}"))?
        .len();
    Ok((archive_name, out_path, size))
}

pub fn sha256_file(path: &Path) -> Result<String, String> {
    let mut f = File::open(path).map_err(|e| format!("Open for hash error: {e}"))?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = f.read(&mut buf).map_err(|e| format!("Read for hash error: {e}"))?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hex::encode(hasher.finalize()))
}

pub async fn offer_paths_to_iphone(
    state: &AppState,
    paths: Vec<PathBuf>,
) -> Result<Vec<TransferRecord>, String> {
    let temp_dir = state.data_dir.join("outgoing_tmp");
    let mut records = Vec::new();

    for path in paths {
        if !path.exists() {
            return Err(format!("Path does not exist: {}", path.display()));
        }

        let (file_name, serve_path, size_bytes, is_folder_archive) = if path.is_dir() {
            let p_clone = path.clone();
            let t_clone = temp_dir.clone();
            let (zip_name, zip_path, sz) =
                tokio::task::spawn_blocking(move || zip_directory_to_temp(&p_clone, &t_clone))
                    .await
                    .map_err(|e| format!("Zip worker failed: {e}"))??;
            (zip_name, zip_path, sz, true)
        } else {
            let name = path
                .file_name()
                .and_then(|s| s.to_str())
                .map(sanitize_filename)
                .unwrap_or_else(|| "file.bin".to_string());
            let sz = fs::metadata(&path)
                .map_err(|e| format!("Failed to read file metadata: {e}"))?
                .len();
            (name, path.clone(), sz, false)
        };

        let transfer_id = Uuid::new_v4().to_string();
        let mime_type = guess_mime_type(&file_name);
        let download_path = format!("/api/v1/transfers/{transfer_id}/download");

        state.offered_downloads.write().await.insert(
            transfer_id.clone(),
            OfferedDownload {
                transfer_id: transfer_id.clone(),
                file_name: file_name.clone(),
                mime_type: mime_type.clone(),
                size_bytes,
                file_path: serve_path.clone(),
                is_temp_archive: is_folder_archive,
                created_at: std::time::Instant::now(),
            },
        );

        let now = now_iso();
        let record = TransferRecord {
            transfer_id: transfer_id.clone(),
            file_name: file_name.clone(),
            mime_type: mime_type.clone(),
            direction: "download".to_string(),
            size_bytes,
            bytes_transferred: 0,
            speed_bytes_per_sec: 0.0,
            eta_seconds: None,
            status: "queued".to_string(),
            is_folder_archive,
            local_path: Some(path.to_string_lossy().to_string()),
            error: None,
            created_at: now.clone(),
            updated_at: now,
        };
        state.upsert_transfer_throttled(record.clone()).await;

        let sent = state
            .send_ws(WsMessage::TransferOffer {
                transfer_id: transfer_id.clone(),
                file_name: file_name.clone(),
                mime_type,
                size_bytes,
                is_folder_archive,
                download_path,
            })
            .await;

        let label = state.connected_device_label().await;
        if sent {
            state
                .record_activity("transfer", &format!("Offered file to {label}"), &file_name)
                .await;
        } else {
            state
                .record_activity(
                    "transfer",
                    &format!("Queued for {label} (offline)"),
                    &format!("{file_name} — connect {label} to accept"),
                )
                .await;
        }

        records.push(record);
    }

    Ok(records)
}

#[cfg(test)]
mod tests {
    use super::*;
    use zip::ZipArchive;

    #[test]
    fn unique_path_resolves_collisions() {
        let dir = tempfile::tempdir().unwrap();
        let (n1, p1) = unique_destination_path(dir.path(), "photo.heic");
        assert_eq!(n1, "photo.heic");
        fs::write(&p1, b"abc").unwrap();

        let (n2, p2) = unique_destination_path(dir.path(), "photo.heic");
        assert_eq!(n2, "photo (1).heic");
        fs::write(&p2, b"def").unwrap();

        let (n3, _p3) = unique_destination_path(dir.path(), "../photo.heic");
        assert_eq!(n3, "photo (2).heic");
    }

    #[test]
    fn folder_zip_roundtrip() {
        let root = tempfile::tempdir().unwrap();
        let src = root.path().join("TripAlbum");
        let sub = src.join("day1");
        fs::create_dir_all(&sub).unwrap();
        fs::write(src.join("notes.txt"), b"hello continuum").unwrap();
        fs::write(sub.join("pic.jpg"), b"JPEGDATA").unwrap();

        let out_tmp = root.path().join("tmp");
        let (name, zip_path, size) = zip_directory_to_temp(&src, &out_tmp).unwrap();
        assert_eq!(name, "TripAlbum.zip");
        assert!(size > 0);

        let f = File::open(&zip_path).unwrap();
        let mut archive = ZipArchive::new(f).unwrap();
        let mut names: Vec<String> = (0..archive.len())
            .map(|i| archive.by_index(i).unwrap().name().to_string())
            .collect();
        names.sort();
        assert!(names.contains(&"notes.txt".to_string()));
        assert!(names.contains(&"day1/pic.jpg".to_string()));
    }
}
