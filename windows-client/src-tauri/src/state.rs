use std::collections::{HashMap, VecDeque};
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use percent_encoding::{utf8_percent_encode, NON_ALPHANUMERIC};
use qrcode::render::svg;
use qrcode::QrCode;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use subtle::ConstantTimeEq;
use tokio::sync::{mpsc, watch, RwLock};
use uuid::Uuid;

use crate::protocol::{
    now_iso, ActivityItem, AppSettings, BootstrapState, ChatMessage, ClipboardPayload,
    ConnectedDeviceStatus, MirrorState, NotificationItem, PairedDevice, PairedDevicePublic,
    PairingCodeInfo, RemoteStats, SmsMessage, SmsThread, TransferRecord, WsMessage,
};

#[derive(Debug, Clone)]
pub struct MirrorFrame {
    pub seq: u64,
    pub width: u16,
    pub height: u16,
    pub rotation: u16,
    pub jpeg: Vec<u8>,
}

pub const PIN_TTL_SECS: u64 = 300;
pub const MAX_PAIR_ATTEMPTS: usize = 5;
pub const PAIR_WINDOW_SECS: u64 = 60;

#[derive(Debug, Clone, Serialize, Deserialize)]
struct IdentityFile {
    pc_id: String,
}

#[derive(Debug, Clone)]
pub struct ActivePin {
    pub pin: String,
    pub expires_at_instant: Instant,
    pub expires_at_iso: String,
}

#[derive(Debug, Clone)]
pub struct PendingChunkedUpload {
    pub transfer_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
    pub total_chunks: u32,
    pub expected_sha256: Option<String>,
    pub temp_dir: PathBuf,
    /// Maps chunk index -> exact byte count so duplicate/retried chunks never double-count.
    pub received_chunks: HashMap<u32, u64>,
    pub bytes_received: u64,
    pub started_at: Instant,
    pub last_activity: Instant,
}

#[derive(Debug, Clone)]
pub struct OfferedDownload {
    pub transfer_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
    pub file_path: PathBuf,
    pub is_temp_archive: bool,
    pub created_at: Instant,
}

pub fn is_terminal_transfer_status(status: &str) -> bool {
    matches!(status, "completed" | "failed" | "cancelled")
}

/// Rate-limits transfer progress IPC events to prevent UI flicker while always flushing
/// initial (`0%`), status transitions, `100%`, and terminal states immediately.
#[derive(Debug, Default)]
pub struct ProgressThrottle {
    pub min_interval: Duration,
    last_emitted: HashMap<String, (Instant, String)>,
}

impl ProgressThrottle {
    pub fn new(min_interval: Duration) -> Self {
        Self {
            min_interval,
            last_emitted: HashMap::new(),
        }
    }

    pub fn should_emit(
        &mut self,
        transfer_id: &str,
        status: &str,
        bytes_transferred: u64,
        size_bytes: u64,
        now: Instant,
    ) -> bool {
        if is_terminal_transfer_status(status) {
            self.last_emitted.remove(transfer_id);
            return true;
        }
        let is_complete_bytes = size_bytes > 0 && bytes_transferred >= size_bytes;
        let emit = match self.last_emitted.get(transfer_id) {
            None => true,
            Some((prev_time, prev_status)) => {
                prev_status != status
                    || is_complete_bytes
                    || now.duration_since(*prev_time) >= self.min_interval
            }
        };
        if emit {
            self.last_emitted
                .insert(transfer_id.to_string(), (now, status.to_string()));
        }
        emit
    }
}

#[derive(Debug, Clone)]
pub enum RemoteInputCommand {
    MouseMove {
        dx: f64,
        dy: f64,
        sensitivity: f64,
    },
    MouseClick {
        button: String,
        action: String,
    },
    Scroll {
        dx: f64,
        dy: f64,
        natural: bool,
    },
    Key {
        key: String,
        modifiers: Vec<String>,
        action: String,
    },
    Text {
        text: String,
    },
    Media {
        command: String,
    },
    Power {
        command: String,
    },
}

#[derive(Clone)]
pub struct AppState {
    pub pc_id: String,
    pub data_dir: PathBuf,
    pub local_proxy_token: String,
    pub http_client: reqwest::Client,
    pub server_port: Arc<RwLock<u16>>,
    pub mdns_active: Arc<RwLock<bool>>,
    pub settings: Arc<RwLock<AppSettings>>,
    pub active_pin: Arc<RwLock<ActivePin>>,
    pub pair_failures: Arc<RwLock<VecDeque<Instant>>>,
    pub paired_devices: Arc<RwLock<Vec<PairedDevice>>>,
    pub connected_device: Arc<RwLock<Option<ConnectedDeviceStatus>>>,
    pub active_ws_tx: Arc<RwLock<Option<mpsc::UnboundedSender<WsMessage>>>>,
    pub active_ws_conn_id: Arc<AtomicU64>,
    pub ws_conn_seq: Arc<AtomicU64>,
    pub transfers: Arc<RwLock<HashMap<String, TransferRecord>>>,
    pub transfer_order: Arc<RwLock<VecDeque<String>>>,
    pub transfer_throttle: Arc<RwLock<ProgressThrottle>>,
    pub transfer_last_activity: Arc<RwLock<HashMap<String, Instant>>>,
    pub pending_uploads: Arc<RwLock<HashMap<String, PendingChunkedUpload>>>,
    pub offered_downloads: Arc<RwLock<HashMap<String, OfferedDownload>>>,
    pub activities: Arc<RwLock<VecDeque<ActivityItem>>>,
    pub last_clipboard: Arc<RwLock<Option<ClipboardPayload>>>,
    pub last_clipboard_hash: Arc<RwLock<Option<String>>>,
    pub clipboard_suppress_until: Arc<RwLock<Option<Instant>>>,
    pub chat_messages: Arc<RwLock<Vec<ChatMessage>>>,
    pub notifications: Arc<RwLock<Vec<NotificationItem>>>,
    pub sms_threads: Arc<RwLock<Vec<SmsThread>>>,
    pub sms_messages: Arc<RwLock<HashMap<String, Vec<SmsMessage>>>>,
    pub mirror_state: Arc<RwLock<MirrorState>>,
    pub mirror_frame_tx: watch::Sender<Option<Arc<MirrorFrame>>>,
    pub mirror_frame_seq: Arc<AtomicU64>,
    pub remote_stats: Arc<RwLock<RemoteStats>>,
    pub remote_tx: Arc<RwLock<Option<mpsc::UnboundedSender<RemoteInputCommand>>>>,
    pub app_handle: Arc<RwLock<Option<tauri::AppHandle>>>,
}

impl AppState {
    pub fn new(data_dir: PathBuf) -> Self {
        let _ = std::fs::create_dir_all(&data_dir);

        let pc_id = load_or_create_pc_id(&data_dir);
        let settings = load_settings(&data_dir);
        let _ = std::fs::create_dir_all(&settings.downloads_dir);
        let paired_devices = load_paired_devices(&data_dir);
        let chat_messages = load_chat_messages(&data_dir);
        let active_pin = generate_active_pin();
        let local_proxy_token = generate_hex_token();
        let initial_port = settings.port;
        let (mirror_frame_tx, _) = watch::channel(None);
        let http_client = reqwest::Client::builder()
            .timeout(Duration::from_secs(120))
            .connect_timeout(Duration::from_secs(5))
            .build()
            .expect("build shared reqwest client");

        Self {
            pc_id,
            data_dir,
            local_proxy_token,
            http_client,
            server_port: Arc::new(RwLock::new(initial_port)),
            mdns_active: Arc::new(RwLock::new(false)),
            settings: Arc::new(RwLock::new(settings)),
            active_pin: Arc::new(RwLock::new(active_pin)),
            pair_failures: Arc::new(RwLock::new(VecDeque::new())),
            paired_devices: Arc::new(RwLock::new(paired_devices)),
            connected_device: Arc::new(RwLock::new(None)),
            active_ws_tx: Arc::new(RwLock::new(None)),
            active_ws_conn_id: Arc::new(AtomicU64::new(0)),
            ws_conn_seq: Arc::new(AtomicU64::new(0)),
            transfers: Arc::new(RwLock::new(HashMap::new())),
            transfer_order: Arc::new(RwLock::new(VecDeque::new())),
            transfer_throttle: Arc::new(RwLock::new(ProgressThrottle::new(Duration::from_millis(100)))),
            transfer_last_activity: Arc::new(RwLock::new(HashMap::new())),
            pending_uploads: Arc::new(RwLock::new(HashMap::new())),
            offered_downloads: Arc::new(RwLock::new(HashMap::new())),
            activities: Arc::new(RwLock::new(VecDeque::new())),
            last_clipboard: Arc::new(RwLock::new(None)),
            last_clipboard_hash: Arc::new(RwLock::new(None)),
            clipboard_suppress_until: Arc::new(RwLock::new(None)),
            chat_messages: Arc::new(RwLock::new(chat_messages)),
            notifications: Arc::new(RwLock::new(Vec::new())),
            sms_threads: Arc::new(RwLock::new(Vec::new())),
            sms_messages: Arc::new(RwLock::new(HashMap::new())),
            mirror_state: Arc::new(RwLock::new(MirrorState::default())),
            mirror_frame_tx,
            mirror_frame_seq: Arc::new(AtomicU64::new(0)),
            remote_stats: Arc::new(RwLock::new(RemoteStats::default())),
            remote_tx: Arc::new(RwLock::new(None)),
            app_handle: Arc::new(RwLock::new(None)),
        }
    }

    pub fn emit_event<S: Serialize + Clone>(&self, event: &str, payload: S) {
        if let Ok(guard) = self.app_handle.try_read() {
            if let Some(handle) = guard.as_ref() {
                use tauri::Emitter;
                let _ = handle.emit(event, payload);
            }
        }
    }

    pub fn save_settings_disk(&self, settings: &AppSettings) {
        let path = self.data_dir.join("config.json");
        if let Ok(json) = serde_json::to_string_pretty(settings) {
            let _ = std::fs::write(path, json);
        }
    }

    pub fn save_paired_devices_disk(&self, devices: &[PairedDevice]) {
        let path = self.data_dir.join("paired_devices.json");
        if let Ok(json) = serde_json::to_string_pretty(devices) {
            let _ = std::fs::write(path, json);
        }
    }

    pub fn save_chat_messages_disk(&self, messages: &[ChatMessage]) {
        let path = self.data_dir.join("chat_history.json");
        if let Ok(json) = serde_json::to_string_pretty(messages) {
            let _ = std::fs::write(path, json);
        }
    }

    pub async fn record_activity(&self, kind: &str, title: &str, detail: &str) {
        let item = ActivityItem {
            id: Uuid::new_v4().to_string(),
            kind: kind.to_string(),
            title: title.to_string(),
            detail: detail.to_string(),
            timestamp: now_iso(),
        };
        {
            let mut list = self.activities.write().await;
            list.push_front(item.clone());
            while list.len() > 80 {
                list.pop_back();
            }
        }
        self.emit_event("continuum://activity", item);
    }

    pub async fn upsert_transfer(&self, record: TransferRecord) {
        self.upsert_transfer_throttled(record).await;
    }

    pub async fn upsert_transfer_throttled(&self, record: TransferRecord) {
        let now = Instant::now();
        let should_emit = {
            let mut throttle = self.transfer_throttle.write().await;
            throttle.should_emit(
                &record.transfer_id,
                &record.status,
                record.bytes_transferred,
                record.size_bytes,
                now,
            )
        };
        {
            let mut activity = self.transfer_last_activity.write().await;
            if is_terminal_transfer_status(&record.status) {
                activity.remove(&record.transfer_id);
            } else {
                activity.insert(record.transfer_id.clone(), now);
            }
        }
        {
            let mut map = self.transfers.write().await;
            let is_new = !map.contains_key(&record.transfer_id);
            map.insert(record.transfer_id.clone(), record.clone());
            if is_new {
                let mut order = self.transfer_order.write().await;
                order.push_front(record.transfer_id.clone());
                while order.len() > 100 {
                    if let Some(old_id) = order.pop_back() {
                        map.remove(&old_id);
                        self.transfer_last_activity.write().await.remove(&old_id);
                    }
                }
            }
        }
        if should_emit {
            self.emit_event("continuum://transfer-updated", record);
        }
    }

    pub async fn fail_transfer(&self, transfer_id: &str, reason: &str) {
        if let Some(pending) = self.pending_uploads.write().await.remove(transfer_id) {
            let _ = tokio::fs::remove_dir_all(&pending.temp_dir).await;
        }
        if let Some(offer) = self.offered_downloads.write().await.remove(transfer_id) {
            if offer.is_temp_archive {
                let _ = tokio::fs::remove_file(&offer.file_path).await;
            }
        }
        let existing = self.transfers.read().await.get(transfer_id).cloned();
        if let Some(mut rec) = existing {
            if !is_terminal_transfer_status(&rec.status) {
                rec.status = "failed".to_string();
                rec.speed_bytes_per_sec = 0.0;
                rec.eta_seconds = None;
                rec.error = Some(reason.to_string());
                rec.updated_at = now_iso();
                self.upsert_transfer_throttled(rec).await;
            }
        } else {
            self.transfer_last_activity.write().await.remove(transfer_id);
        }
    }

    pub async fn fail_inflight_transfers_on_disconnect(&self, reason: &str) -> usize {
        let mut ids_to_fail: Vec<String> = {
            let map = self.transfers.read().await;
            map.values()
                .filter(|r| {
                    r.status == "inProgress" || (r.status == "queued" && r.direction == "download")
                })
                .map(|r| r.transfer_id.clone())
                .collect()
        };
        let orphan_uploads: Vec<String> = self
            .pending_uploads
            .read()
            .await
            .keys()
            .cloned()
            .collect();
        for id in orphan_uploads {
            if !ids_to_fail.contains(&id) {
                ids_to_fail.push(id);
            }
        }
        let count = ids_to_fail.len();
        for id in ids_to_fail {
            self.fail_transfer(&id, reason).await;
        }
        count
    }

    pub async fn reap_stale_transfers(
        &self,
        upload_idle_timeout: Duration,
        download_idle_timeout: Duration,
    ) -> usize {
        let now = Instant::now();
        let mut to_fail: Vec<(String, &'static str)> = Vec::new();
        let pending_ids: Vec<String> = {
            let uploads = self.pending_uploads.read().await;
            for (id, entry) in uploads.iter() {
                if now.duration_since(entry.last_activity) >= upload_idle_timeout {
                    to_fail.push((id.clone(), "Transfer timed out (no data received)"));
                }
            }
            uploads.keys().cloned().collect()
        };
        {
            let map = self.transfers.read().await;
            let activity = self.transfer_last_activity.read().await;
            for (id, rec) in map.iter() {
                if is_terminal_transfer_status(&rec.status) || pending_ids.contains(id) {
                    continue;
                }
                let Some(last) = activity.get(id) else {
                    continue;
                };
                let elapsed = now.duration_since(*last);
                if rec.status == "inProgress" && elapsed >= download_idle_timeout {
                    to_fail.push((id.clone(), "Transfer timed out"));
                } else if rec.status == "queued" && elapsed >= download_idle_timeout * 2 {
                    to_fail.push((id.clone(), "Transfer expired before acceptance"));
                }
            }
        }
        let count = to_fail.len();
        for (id, reason) in to_fail {
            self.fail_transfer(&id, reason).await;
        }
        count
    }

    pub async fn connected_device_label(&self) -> String {
        match self
            .connected_device
            .read()
            .await
            .as_ref()
            .and_then(|d| d.platform.as_deref())
        {
            Some("android") => "Android".to_string(),
            Some("ios") => "iPhone".to_string(),
            _ => "Phone".to_string(),
        }
    }

    pub async fn list_transfers(&self) -> Vec<TransferRecord> {
        let order = self.transfer_order.read().await;
        let map = self.transfers.read().await;
        order
            .iter()
            .filter_map(|id| map.get(id).cloned())
            .collect()
    }

    pub async fn send_ws(&self, msg: WsMessage) -> bool {
        let tx = self.active_ws_tx.read().await.clone();
        if let Some(sender) = tx {
            sender.send(msg).is_ok()
        } else {
            false
        }
    }

    pub async fn refresh_pin(&self) -> PairingCodeInfo {
        let next = generate_active_pin();
        *self.active_pin.write().await = next.clone();
        let info = self.build_pairing_info(&next).await;
        self.emit_event("continuum://pairing-updated", info.clone());
        info
    }

    pub async fn get_pairing_info(&self) -> PairingCodeInfo {
        let mut active = self.active_pin.read().await.clone();
        if Instant::now() >= active.expires_at_instant {
            active = generate_active_pin();
            *self.active_pin.write().await = active.clone();
        }
        self.build_pairing_info(&active).await
    }

    async fn build_pairing_info(&self, active: &ActivePin) -> PairingCodeInfo {
        let port = *self.server_port.read().await;
        let pc_name = self.settings.read().await.pc_name.clone();
        let host_ips = detect_lan_ips();
        let primary_host = host_ips
            .first()
            .cloned()
            .unwrap_or_else(|| "127.0.0.1".to_string());
        let encoded_name = utf8_percent_encode(&pc_name, NON_ALPHANUMERIC).to_string();
        let qr_payload = format!(
            "continuum://pair?host={}&port={}&pin={}&name={}&id={}",
            primary_host, port, active.pin, encoded_name, self.pc_id
        );
        let qr_svg = render_qr_svg(&qr_payload);
        PairingCodeInfo {
            pin: active.pin.clone(),
            expires_at: active.expires_at_iso.clone(),
            qr_payload,
            qr_svg,
            host_ips,
            port,
        }
    }

    /// Validates 6-digit PIN with sliding-window rate limit & constant-time compare.
    pub async fn verify_pin(&self, candidate: &str) -> Result<(), (u16, String)> {
        let now = Instant::now();
        {
            let mut failures = self.pair_failures.write().await;
            while let Some(front) = failures.front() {
                if now.duration_since(*front) > Duration::from_secs(PAIR_WINDOW_SECS) {
                    failures.pop_front();
                } else {
                    break;
                }
            }
            if failures.len() >= MAX_PAIR_ATTEMPTS {
                return Err((
                    429,
                    "Too many failed pairing attempts. Wait 60 seconds and try again.".to_string(),
                ));
            }
        }

        let active = self.active_pin.read().await.clone();
        if now >= active.expires_at_instant {
            return Err((401, "Pairing PIN has expired. Refresh PIN on PC.".to_string()));
        }

        let cleaned = candidate.trim();
        let matches = cleaned.len() == active.pin.len()
            && bool::from(cleaned.as_bytes().ct_eq(active.pin.as_bytes()));
        if !matches {
            self.pair_failures.write().await.push_back(now);
            return Err((401, "Invalid pairing PIN.".to_string()));
        }

        self.pair_failures.write().await.clear();
        Ok(())
    }

    pub async fn register_paired_device(
        &self,
        device_id: String,
        device_name: String,
        device_model: String,
        ios_version: String,
        platform: Option<String>,
    ) -> PairedDevice {
        let token = generate_hex_token();
        let timestamp = now_iso();
        let record = PairedDevice {
            device_id: device_id.clone(),
            device_name,
            device_model,
            ios_version,
            platform: Some(platform.unwrap_or_else(|| "ios".to_string())),
            token,
            paired_at: timestamp.clone(),
            last_seen_at: timestamp,
        };
        let mut devices = self.paired_devices.write().await;
        devices.retain(|d| d.device_id != device_id);
        devices.push(record.clone());
        self.save_paired_devices_disk(&devices);
        drop(devices);

        // Rotate PIN after successful pairing so the same code cannot be reused
        let _ = self.refresh_pin().await;
        record
    }

    pub async fn validate_bearer_token(&self, token: &str) -> Option<PairedDevice> {
        let trimmed = token.trim();
        if trimmed.is_empty() {
            return None;
        }
        let devices = self.paired_devices.read().await;
        devices
            .iter()
            .find(|d| {
                d.token.len() == trimmed.len()
                    && bool::from(d.token.as_bytes().ct_eq(trimmed.as_bytes()))
            })
            .cloned()
    }

    pub async fn is_local_proxy_token_valid(&self, token: &str) -> bool {
        let trimmed = token.trim();
        if trimmed.len() == self.local_proxy_token.len()
            && bool::from(
                trimmed
                    .as_bytes()
                    .ct_eq(self.local_proxy_token.as_bytes()),
            )
        {
            return true;
        }
        self.validate_bearer_token(trimmed).await.is_some()
    }

    pub async fn touch_device_last_seen(&self, device_id: &str) {
        let mut devices = self.paired_devices.write().await;
        if let Some(dev) = devices.iter_mut().find(|d| d.device_id == device_id) {
            dev.last_seen_at = now_iso();
            self.save_paired_devices_disk(&devices);
        }
    }

    pub async fn unpair_device(&self, device_id: &str) -> bool {
        let mut devices = self.paired_devices.write().await;
        let before = devices.len();
        devices.retain(|d| d.device_id != device_id);
        let removed = devices.len() < before;
        if removed {
            self.save_paired_devices_disk(&devices);
        }
        drop(devices);

        if removed {
            let mut connected = self.connected_device.write().await;
            if connected
                .as_ref()
                .map(|c| c.device_id == device_id)
                .unwrap_or(false)
            {
                *connected = None;
                *self.active_ws_tx.write().await = None;
                self.emit_event("continuum://device-status", Option::<ConnectedDeviceStatus>::None);
            }
            self.record_activity("pair", "Device unpaired", device_id)
                .await;
        }
        removed
    }

    pub async fn bootstrap_state(&self) -> BootstrapState {
        let settings = self.settings.read().await.clone();
        let server_port = *self.server_port.read().await;
        let mdns_active = *self.mdns_active.read().await;
        let pairing = self.get_pairing_info().await;
        let connected = self.connected_device.read().await.clone();
        let connected_id = connected.as_ref().map(|c| c.device_id.clone());
        let paired_devices = self
            .paired_devices
            .read()
            .await
            .iter()
            .map(|d| PairedDevicePublic {
                device_id: d.device_id.clone(),
                device_name: d.device_name.clone(),
                device_model: d.device_model.clone(),
                ios_version: d.ios_version.clone(),
                platform: d.platform.clone(),
                paired_at: d.paired_at.clone(),
                last_seen_at: d.last_seen_at.clone(),
                connected: connected_id.as_deref() == Some(d.device_id.as_str()),
            })
            .collect();
        let transfers = self.list_transfers().await;
        let activities = self.activities.read().await.iter().cloned().collect();
        let last_clipboard = self.last_clipboard.read().await.clone();
        let chat_messages = self.chat_messages.read().await.clone();
        let notifications = self.notifications.read().await.clone();
        let sms_threads = self.sms_threads.read().await.clone();
        let mirror_state = self.mirror_state.read().await.clone();
        let remote_stats = self.remote_stats.read().await.clone();

        BootstrapState {
            pc_id: self.pc_id.clone(),
            settings,
            server_port,
            host_ips: pairing.host_ips.clone(),
            mdns_active,
            local_proxy_token: self.local_proxy_token.clone(),
            pairing,
            paired_devices,
            connected_device: connected,
            transfers,
            activities,
            last_clipboard,
            chat_messages,
            notifications,
            sms_threads,
            mirror_state,
            remote_stats,
        }
    }

    pub async fn set_notifications(&self, mut items: Vec<NotificationItem>) -> Vec<NotificationItem> {
        items.sort_by_key(|a| std::cmp::Reverse(a.timestamp));
        if items.len() > 80 {
            items.truncate(80);
        }
        *self.notifications.write().await = items.clone();
        items
    }

    pub async fn upsert_notification(&self, item: NotificationItem) -> Vec<NotificationItem> {
        let mut list = self.notifications.write().await;
        list.retain(|n| n.key != item.key);
        list.push(item);
        list.sort_by_key(|a| std::cmp::Reverse(a.timestamp));
        if list.len() > 80 {
            list.truncate(80);
        }
        list.clone()
    }

    pub async fn remove_notification(&self, key: &str) -> Vec<NotificationItem> {
        let mut list = self.notifications.write().await;
        list.retain(|n| n.key != key);
        list.clone()
    }

    pub async fn set_sms_threads(&self, mut threads: Vec<SmsThread>) -> Vec<SmsThread> {
        threads.sort_by_key(|a| std::cmp::Reverse(a.timestamp));
        *self.sms_threads.write().await = threads.clone();
        threads
    }

    pub async fn set_sms_messages(&self, thread_id: &str, mut msgs: Vec<SmsMessage>) -> Vec<SmsMessage> {
        msgs.sort_by_key(|m| m.timestamp);
        self.sms_messages
            .write()
            .await
            .insert(thread_id.to_string(), msgs.clone());
        msgs
    }

    pub async fn record_sms_message(&self, msg: SmsMessage) -> (Vec<SmsThread>, Vec<SmsMessage>) {
        let thread_msgs = {
            let mut map = self.sms_messages.write().await;
            let entry = map.entry(msg.thread_id.clone()).or_default();
            if let Some(existing) = entry.iter_mut().find(|m| m.id == msg.id) {
                *existing = msg.clone();
            } else {
                entry.push(msg.clone());
            }
            entry.sort_by_key(|m| m.timestamp);
            entry.clone()
        };

        let threads = {
            let mut list = self.sms_threads.write().await;
            if let Some(t) = list
                .iter_mut()
                .find(|t| t.thread_id == msg.thread_id || t.address == msg.address)
            {
                if msg.timestamp >= t.timestamp {
                    t.snippet = msg.body.clone();
                    t.timestamp = msg.timestamp;
                }
                if msg.direction == "incoming" && !msg.read {
                    t.unread_count = t.unread_count.saturating_add(1);
                }
                t.message_count = t.message_count.saturating_add(1);
                if t.contact_name.is_none() && msg.contact_name.is_some() {
                    t.contact_name = msg.contact_name.clone();
                }
            } else {
                list.push(SmsThread {
                    thread_id: msg.thread_id.clone(),
                    address: msg.address.clone(),
                    contact_name: msg.contact_name.clone(),
                    snippet: msg.body.clone(),
                    timestamp: msg.timestamp,
                    unread_count: if msg.direction == "incoming" && !msg.read {
                        1
                    } else {
                        0
                    },
                    message_count: 1,
                });
            }
            list.sort_by_key(|a| std::cmp::Reverse(a.timestamp));
            list.clone()
        };

        (threads, thread_msgs)
    }

    pub async fn update_mirror_state(&self, next: MirrorState) {
        *self.mirror_state.write().await = next.clone();
        self.emit_event("continuum://mirror-state", next);
    }

    pub fn publish_mirror_frame(&self, width: u16, height: u16, rotation: u16, jpeg: Vec<u8>) {
        let seq = self.mirror_frame_seq.fetch_add(1, Ordering::Relaxed) + 1;
        self.mirror_frame_tx.send_replace(Some(Arc::new(MirrorFrame {
            seq,
            width,
            height,
            rotation,
            jpeg,
        })));
    }

    pub async fn reset_mirror_session(&self) {
        let next = {
            let mut m = self.mirror_state.write().await;
            m.active = false;
            m.needs_permission = false;
            m.error = None;
            m.clone()
        };
        self.mirror_frame_tx.send_replace(None);
        self.emit_event("continuum://mirror-state", next);
    }

    pub async fn append_or_update_chat_message(&self, msg: ChatMessage) -> ChatMessage {
        let mut list = self.chat_messages.write().await;
        if let Some(existing) = list.iter_mut().find(|m| m.id == msg.id) {
            existing.delivered = existing.delivered || msg.delivered;
            if existing.attachment.is_none() {
                existing.attachment = msg.attachment.clone();
            } else if let (Some(ext_att), Some(new_att)) = (&mut existing.attachment, &msg.attachment) {
                if ext_att.local_path.is_none() {
                    ext_att.local_path = new_att.local_path.clone();
                }
            }
            let updated = existing.clone();
            self.save_chat_messages_disk(&list);
            return updated;
        }
        list.push(msg.clone());
        list.sort_by_key(|m| m.timestamp);
        if list.len() > 200 {
            let excess = list.len() - 200;
            list.drain(0..excess);
        }
        self.save_chat_messages_disk(&list);
        msg
    }

    pub async fn merge_chat_history(&self, incoming: Vec<ChatMessage>) {
        let mut list = self.chat_messages.write().await;
        let mut changed = false;
        for msg in incoming {
            if !list.iter().any(|m| m.id == msg.id) {
                list.push(msg);
                changed = true;
            }
        }
        if changed {
            list.sort_by_key(|m| m.timestamp);
            if list.len() > 200 {
                let excess = list.len() - 200;
                list.drain(0..excess);
            }
            self.save_chat_messages_disk(&list);
        }
    }

    pub async fn mark_chat_delivered(&self, message_id: &str) -> bool {
        let mut list = self.chat_messages.write().await;
        if let Some(msg) = list.iter_mut().find(|m| m.id == message_id) {
            msg.delivered = true;
            self.save_chat_messages_disk(&list);
            return true;
        }
        false
    }

    pub async fn clear_chat_messages(&self) {
        let mut list = self.chat_messages.write().await;
        list.clear();
        self.save_chat_messages_disk(&list);
    }

    pub async fn paired_media_target(&self) -> Option<(String, u16, String)> {
        let connected = self.connected_device.read().await.clone()?;
        if !connected.media_server_active {
            return None;
        }
        let media_port = connected.media_port?;
        let token = self
            .paired_devices
            .read()
            .await
            .iter()
            .find(|d| d.device_id == connected.device_id)
            .map(|d| d.token.clone())?;
        Some((connected.peer_ip, media_port, token))
    }

    pub fn send_remote_input(&self, cmd: RemoteInputCommand) {
        if let Ok(guard) = self.remote_tx.try_read() {
            if let Some(tx) = guard.as_ref() {
                let _ = tx.send(cmd);
            }
        }
    }

    pub async fn record_remote_stat(&self, kind: &str, label: &str) {
        let stats = {
            let mut s = self.remote_stats.write().await;
            s.total_events += 1;
            match kind {
                "move" => s.cursor_moves += 1,
                "click" => s.clicks += 1,
                "scroll" => s.scrolls += 1,
                "key" | "text" => s.keystrokes += 1,
                "media" => s.media_commands += 1,
                "power" => s.power_commands += 1,
                _ => {}
            }
            s.last_event = Some(label.to_string());
            s.last_event_at = Some(now_iso());
            s.clone()
        };
        // Avoid flooding IPC on every pixel of cursor move
        if kind != "move" || stats.cursor_moves % 25 == 0 {
            self.emit_event("continuum://remote-stats", stats);
        }
    }
}

fn load_or_create_pc_id(data_dir: &Path) -> String {
    let path = data_dir.join("identity.json");
    if let Ok(raw) = std::fs::read_to_string(&path) {
        if let Ok(parsed) = serde_json::from_str::<IdentityFile>(&raw) {
            if !parsed.pc_id.trim().is_empty() {
                return parsed.pc_id;
            }
        }
    }
    let id = Uuid::new_v4().to_string();
    let payload = IdentityFile { pc_id: id.clone() };
    if let Ok(json) = serde_json::to_string_pretty(&payload) {
        let _ = std::fs::write(path, json);
    }
    id
}

fn load_settings(data_dir: &Path) -> AppSettings {
    let path = data_dir.join("config.json");
    if let Ok(raw) = std::fs::read_to_string(path) {
        if let Ok(parsed) = serde_json::from_str::<AppSettings>(&raw) {
            return parsed;
        }
    }
    AppSettings::default()
}

fn load_paired_devices(data_dir: &Path) -> Vec<PairedDevice> {
    let path = data_dir.join("paired_devices.json");
    if let Ok(raw) = std::fs::read_to_string(path) {
        if let Ok(parsed) = serde_json::from_str::<Vec<PairedDevice>>(&raw) {
            return parsed;
        }
    }
    Vec::new()
}

fn load_chat_messages(data_dir: &Path) -> Vec<ChatMessage> {
    let path = data_dir.join("chat_history.json");
    if let Ok(raw) = std::fs::read_to_string(path) {
        if let Ok(parsed) = serde_json::from_str::<Vec<ChatMessage>>(&raw) {
            return parsed;
        }
    }
    Vec::new()
}

pub fn generate_hex_token() -> String {
    let mut bytes = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    hex::encode(bytes)
}

pub fn generate_active_pin() -> ActivePin {
    let mut bytes = [0u8; 4];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    let num = u32::from_le_bytes(bytes) % 1_000_000;
    let pin = format!("{num:06}");
    let expires_at_instant = Instant::now() + Duration::from_secs(PIN_TTL_SECS);
    let expires_at_iso = (chrono::Utc::now() + chrono::Duration::seconds(PIN_TTL_SECS as i64))
        .to_rfc3339_opts(chrono::SecondsFormat::Secs, true);
    ActivePin {
        pin,
        expires_at_instant,
        expires_at_iso,
    }
}

pub fn render_qr_svg(payload: &str) -> String {
    match QrCode::new(payload.as_bytes()) {
        Ok(code) => code
            .render::<svg::Color>()
            .min_dimensions(220, 220)
            .quiet_zone(true)
            .dark_color(svg::Color("#111827"))
            .light_color(svg::Color("#FFFFFF"))
            .build(),
        Err(_) => String::new(),
    }
}

pub fn detect_lan_ips() -> Vec<String> {
    let mut out = Vec::new();
    if let Ok(IpAddr::V4(v4)) = local_ip_address::local_ip() {
        if !v4.is_loopback() {
            out.push(v4.to_string());
        }
    }
    if let Ok(ifaces) = local_ip_address::list_afinet_netifas() {
        for (_name, ip) in ifaces {
            if let IpAddr::V4(v4) = ip {
                let s = v4.to_string();
                if !v4.is_loopback() && !v4.is_link_local() && !out.contains(&s) {
                    out.push(s);
                }
            }
        }
    }
    if out.is_empty() {
        out.push("127.0.0.1".to_string());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn pairing_pin_rate_limit_and_token_auth() {
        let dir = tempfile::tempdir().unwrap();
        let state = AppState::new(dir.path().to_path_buf());
        let correct_pin = state.active_pin.read().await.pin.clone();

        // 5 invalid attempts trigger rate limit
        for _ in 0..MAX_PAIR_ATTEMPTS {
            let err = state.verify_pin("000000").await.unwrap_err();
            assert_eq!(err.0, 401);
        }
        let limited = state.verify_pin(&correct_pin).await.unwrap_err();
        assert_eq!(limited.0, 429);

        // Fresh state succeeds with valid PIN and issues revocable bearer token
        let dir2 = tempfile::tempdir().unwrap();
        let state2 = AppState::new(dir2.path().to_path_buf());
        let pin2 = state2.active_pin.read().await.pin.clone();
        assert!(state2.verify_pin(&pin2).await.is_ok());
        let dev = state2
            .register_paired_device(
                "ios-1".into(),
                "iPhone 16".into(),
                "iPhone".into(),
                "18.2".into(),
                Some("ios".into()),
            )
            .await;
        assert!(state2.validate_bearer_token(&dev.token).await.is_some());
        assert!(state2.validate_bearer_token("wrong").await.is_none());
        // PIN rotated after pairing
        assert_ne!(state2.active_pin.read().await.pin, pin2);
        // Unpair revokes token
        assert!(state2.unpair_device("ios-1").await);
        assert!(state2.validate_bearer_token(&dev.token).await.is_none());
    }

    #[test]
    fn progress_throttle_respects_interval_and_flushes_boundaries() {
        let mut throttle = ProgressThrottle::new(Duration::from_millis(100));
        let t0 = Instant::now();

        // 0% initial emission always passes
        assert!(throttle.should_emit("tx-1", "inProgress", 0, 1000, t0));
        // Rapid intermediate updates within 100ms are suppressed
        assert!(!throttle.should_emit("tx-1", "inProgress", 100, 1000, t0 + Duration::from_millis(20)));
        assert!(!throttle.should_emit("tx-1", "inProgress", 200, 1000, t0 + Duration::from_millis(80)));
        // Update at/after 100ms passes
        assert!(throttle.should_emit("tx-1", "inProgress", 300, 1000, t0 + Duration::from_millis(100)));
        // 100% completion bytes flush immediately even within throttle window
        assert!(throttle.should_emit("tx-1", "inProgress", 1000, 1000, t0 + Duration::from_millis(120)));
        // Terminal states always flush immediately and clear tracking
        assert!(throttle.should_emit("tx-1", "completed", 1000, 1000, t0 + Duration::from_millis(121)));
        // Next transfer with same ID starts fresh immediately
        assert!(throttle.should_emit("tx-1", "queued", 0, 500, t0 + Duration::from_millis(122)));
        // Status change flushes immediately
        assert!(throttle.should_emit("tx-1", "inProgress", 0, 500, t0 + Duration::from_millis(123)));
        // Failed status flushes immediately
        assert!(throttle.should_emit("tx-1", "failed", 10, 500, t0 + Duration::from_millis(124)));
    }
}
