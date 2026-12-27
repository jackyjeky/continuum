use serde::{Deserialize, Serialize};

pub const PROTOCOL_VERSION: u32 = 1;
pub const SERVICE_TYPE: &str = "_continuum._tcp.local.";
pub const DEFAULT_PORT: u16 = 47474;
pub const CHUNK_SIZE_BYTES: usize = 4 * 1024 * 1024; // 4 MiB

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ServerInfoResponse {
    pub pc_id: String,
    pub pc_name: String,
    pub protocol_version: u32,
    pub pairing_active: bool,
    pub os: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairVerifyRequest {
    pub pin: String,
    pub device_id: String,
    pub device_name: String,
    pub device_model: String,
    pub ios_version: String,
    #[serde(default)]
    pub platform: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairVerifyResponse {
    pub token: String,
    pub pc_id: String,
    pub pc_name: String,
    pub protocol_version: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairingCodeInfo {
    pub pin: String,
    pub expires_at: String,
    pub qr_payload: String,
    pub qr_svg: String,
    pub host_ips: Vec<String>,
    pub port: u16,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairedDevice {
    pub device_id: String,
    pub device_name: String,
    pub device_model: String,
    pub ios_version: String,
    #[serde(default)]
    pub platform: Option<String>,
    pub token: String,
    pub paired_at: String,
    pub last_seen_at: String,
}

/// Public view sent to frontend (never leaks raw bearer token unless explicitly needed for local proxy)
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairedDevicePublic {
    pub device_id: String,
    pub device_name: String,
    pub device_model: String,
    pub ios_version: String,
    #[serde(default)]
    pub platform: Option<String>,
    pub paired_at: String,
    pub last_seen_at: String,
    pub connected: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConnectedDeviceStatus {
    pub device_id: String,
    pub device_name: String,
    pub device_model: String,
    pub ios_version: String,
    #[serde(default)]
    pub platform: Option<String>,
    pub battery_level: i32,
    pub battery_state: String,
    pub media_port: Option<u16>,
    pub media_server_active: bool,
    pub rtt_ms: Option<u64>,
    pub peer_ip: String,
    pub connected_at: String,
    #[serde(default)]
    pub capabilities: Option<AndroidCapabilities>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppSettings {
    pub pc_name: String,
    pub port: u16,
    pub downloads_dir: String,
    pub theme: String, // "system" | "light" | "dark"
    pub auto_accept_transfers: bool,
    pub auto_sync_clipboard: bool,
    pub minimize_to_tray: bool,
    pub trackpad_sensitivity: f64,
    pub natural_scroll: bool,
    pub allow_remote_keyboard: bool,
    pub allow_remote_media: bool,
    pub allow_remote_power: bool,
}

impl Default for AppSettings {
    fn default() -> Self {
        let host = hostname::get()
            .ok()
            .and_then(|h| h.into_string().ok())
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| "Windows PC".to_string());
        let downloads_dir = dirs::download_dir()
            .unwrap_or_else(std::env::temp_dir)
            .join("Continuum")
            .to_string_lossy()
            .to_string();
        Self {
            pc_name: host,
            port: DEFAULT_PORT,
            downloads_dir,
            theme: "system".to_string(),
            auto_accept_transfers: true,
            auto_sync_clipboard: true,
            minimize_to_tray: true,
            trackpad_sensitivity: 1.5,
            natural_scroll: true,
            allow_remote_keyboard: true,
            allow_remote_media: true,
            allow_remote_power: false,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadInitRequest {
    pub transfer_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
    pub total_chunks: u32,
    #[serde(default)]
    pub sha256: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadInitResponse {
    pub transfer_id: String,
    pub chunk_size_bytes: usize,
    pub received_chunks: Vec<u32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadChunkResponse {
    pub transfer_id: String,
    pub index: u32,
    pub bytes_received: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct UploadCompleteRequest {
    #[serde(default)]
    pub sha256: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadCompleteResponse {
    pub transfer_id: String,
    pub saved_file_name: String,
    pub saved_path: String,
    pub size_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct UploadAbortRequest {
    #[serde(default)]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferRecord {
    pub transfer_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub direction: String, // "upload" (iPhone -> PC) | "download" (PC -> iPhone)
    pub size_bytes: u64,
    pub bytes_transferred: u64,
    pub speed_bytes_per_sec: f64,
    pub eta_seconds: Option<f64>,
    pub status: String, // "queued" | "inProgress" | "completed" | "failed" | "cancelled"
    pub is_folder_archive: bool,
    pub local_path: Option<String>,
    pub error: Option<String>,
    pub created_at: String,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ClipboardPayload {
    pub kind: String, // "text" | "image"
    #[serde(default)]
    pub text: Option<String>,
    #[serde(default)]
    pub image_base64: Option<String>,
    #[serde(default)]
    pub mime_type: Option<String>,
    #[serde(default)]
    pub source_device: Option<String>,
    #[serde(default)]
    pub timestamp: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HandoffUrlRequest {
    pub url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteActionRequest {
    pub action: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ActivityItem {
    pub id: String,
    pub kind: String, // "pair" | "clipboard" | "url" | "transfer" | "photo" | "remote" | "system"
    pub title: String,
    pub detail: String,
    pub timestamp: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AlbumDTO {
    pub id: String,
    pub title: String,
    pub count: usize,
    #[serde(default)]
    pub cover_asset_id: Option<String>,
    pub subtype: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AlbumsResponse {
    pub albums: Vec<AlbumDTO>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PhotoAssetDTO {
    pub id: String,
    pub filename: String,
    pub media_type: String, // "photo" | "video"
    pub width: u32,
    pub height: u32,
    pub duration: f64,
    pub created_at: String,
    pub is_favorite: bool,
    pub has_live_photo: bool,
    pub file_size: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AssetsPageResponse {
    pub album_id: String,
    pub total: usize,
    pub offset: usize,
    pub limit: usize,
    pub assets: Vec<PhotoAssetDTO>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteStats {
    pub total_events: u64,
    pub cursor_moves: u64,
    pub clicks: u64,
    pub scrolls: u64,
    pub keystrokes: u64,
    pub media_commands: u64,
    pub power_commands: u64,
    pub last_event: Option<String>,
    pub last_event_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatAttachment {
    pub transfer_id: String,
    pub file_name: String,
    pub mime_type: String,
    pub size_bytes: u64,
    #[serde(default)]
    pub download_path: Option<String>,
    #[serde(default)]
    pub local_path: Option<String>,
    #[serde(default)]
    pub thumbnail_base64: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatMessage {
    pub id: String,
    pub sender: String, // "pc" | "mobile"
    pub sender_name: String,
    pub text: String,
    pub timestamp: u64,
    #[serde(default)]
    pub delivered: bool,
    #[serde(default)]
    pub attachment: Option<ChatAttachment>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatMessagesResponse {
    pub messages: Vec<ChatMessage>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AndroidCapabilities {
    #[serde(default)]
    pub notifications: bool,
    #[serde(default)]
    pub sms: bool,
    #[serde(default)]
    pub screen_mirror: bool,
    #[serde(default)]
    pub remote_touch: bool,
    #[serde(default)]
    pub foreground_service: bool,
    #[serde(default)]
    pub edition: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NotificationItem {
    pub key: String,
    pub package_name: String,
    pub app_name: String,
    pub title: String,
    pub text: String,
    #[serde(default)]
    pub sub_text: Option<String>,
    pub timestamp: u64,
    #[serde(default)]
    pub can_reply: bool,
    #[serde(default)]
    pub reply_label: Option<String>,
    #[serde(default)]
    pub icon_base64: Option<String>,
    #[serde(default)]
    pub category: Option<String>,
    #[serde(default)]
    pub is_ongoing: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SmsThread {
    pub thread_id: String,
    pub address: String,
    #[serde(default)]
    pub contact_name: Option<String>,
    pub snippet: String,
    pub timestamp: u64,
    #[serde(default)]
    pub unread_count: u32,
    #[serde(default)]
    pub message_count: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SmsMessage {
    pub id: String,
    pub thread_id: String,
    pub address: String,
    #[serde(default)]
    pub contact_name: Option<String>,
    pub body: String,
    pub timestamp: u64,
    pub direction: String, // "incoming" | "outgoing"
    #[serde(default)]
    pub status: String, // "received" | "sending" | "sent" | "failed"
    #[serde(default)]
    pub read: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MirrorState {
    #[serde(default)]
    pub active: bool,
    #[serde(default)]
    pub width: u32,
    #[serde(default)]
    pub height: u32,
    #[serde(default)]
    pub fps: u32,
    #[serde(default)]
    pub touch_control_ready: bool,
    #[serde(default)]
    pub needs_permission: bool,
    #[serde(default)]
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BootstrapState {
    pub pc_id: String,
    pub settings: AppSettings,
    pub server_port: u16,
    pub host_ips: Vec<String>,
    pub mdns_active: bool,
    pub local_proxy_token: String,
    pub pairing: PairingCodeInfo,
    pub paired_devices: Vec<PairedDevicePublic>,
    pub connected_device: Option<ConnectedDeviceStatus>,
    pub transfers: Vec<TransferRecord>,
    pub activities: Vec<ActivityItem>,
    pub last_clipboard: Option<ClipboardPayload>,
    pub chat_messages: Vec<ChatMessage>,
    pub notifications: Vec<NotificationItem>,
    pub sms_threads: Vec<SmsThread>,
    pub mirror_state: MirrorState,
    pub remote_stats: RemoteStats,
}

/// WebSocket JSON envelope matching docs/PROTOCOL.md section 5.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum WsMessage {
    Ping {
        timestamp: u64,
    },
    Pong {
        timestamp: u64,
    },
    #[serde(rename_all = "camelCase")]
    DeviceHello {
        device_id: String,
        device_name: String,
        device_model: String,
        ios_version: String,
        #[serde(default)]
        platform: Option<String>,
        battery_level: i32,
        battery_state: String,
        #[serde(default)]
        media_port: Option<u16>,
        #[serde(default)]
        media_server_active: bool,
        #[serde(default)]
        capabilities: Option<AndroidCapabilities>,
    },
    #[serde(rename_all = "camelCase")]
    DeviceStatus {
        battery_level: i32,
        battery_state: String,
        #[serde(default)]
        media_port: Option<u16>,
        #[serde(default)]
        media_server_active: bool,
        #[serde(default)]
        capabilities: Option<AndroidCapabilities>,
    },
    #[serde(rename_all = "camelCase")]
    ClipboardSync {
        kind: String,
        #[serde(default)]
        text: Option<String>,
        #[serde(default)]
        image_base64: Option<String>,
        #[serde(default)]
        mime_type: Option<String>,
        timestamp: u64,
        source: String,
    },
    #[serde(rename_all = "camelCase")]
    OpenUrl {
        url: String,
    },
    #[serde(rename_all = "camelCase")]
    TransferOffer {
        transfer_id: String,
        file_name: String,
        mime_type: String,
        size_bytes: u64,
        is_folder_archive: bool,
        download_path: String,
    },
    #[serde(rename_all = "camelCase")]
    TransferProgress {
        transfer_id: String,
        direction: String,
        bytes_transferred: u64,
        total_bytes: u64,
        speed_bytes_per_sec: f64,
        status: String,
        #[serde(default)]
        error: Option<String>,
    },
    #[serde(rename_all = "camelCase")]
    RemoteMouseMove {
        dx: f64,
        dy: f64,
    },
    #[serde(rename_all = "camelCase")]
    RemoteMouseClick {
        button: String,
        action: String,
    },
    #[serde(rename_all = "camelCase")]
    RemoteScroll {
        dx: f64,
        dy: f64,
    },
    #[serde(rename_all = "camelCase")]
    RemoteKey {
        key: String,
        #[serde(default)]
        modifiers: Vec<String>,
        #[serde(default = "default_click_action")]
        action: String,
    },
    #[serde(rename_all = "camelCase")]
    RemoteText {
        text: String,
    },
    #[serde(rename_all = "camelCase")]
    RemoteMedia {
        command: String,
    },
    #[serde(rename_all = "camelCase")]
    RemotePower {
        command: String,
    },
    #[serde(rename_all = "camelCase")]
    ChatMessage {
        message: ChatMessage,
    },
    #[serde(rename_all = "camelCase")]
    ChatHistorySync {
        messages: Vec<ChatMessage>,
    },
    #[serde(rename_all = "camelCase")]
    ChatAck {
        message_id: String,
        delivered_at: u64,
    },
    #[serde(rename_all = "camelCase")]
    NotificationSync {
        notifications: Vec<NotificationItem>,
    },
    #[serde(rename_all = "camelCase")]
    NotificationPosted {
        notification: NotificationItem,
    },
    #[serde(rename_all = "camelCase")]
    NotificationRemoved {
        key: String,
    },
    #[serde(rename_all = "camelCase")]
    NotificationReply {
        key: String,
        reply_text: String,
    },
    #[serde(rename_all = "camelCase")]
    NotificationReplyResult {
        key: String,
        ok: bool,
        #[serde(default)]
        error: Option<String>,
    },
    #[serde(rename_all = "camelCase")]
    NotificationDismiss {
        key: String,
    },
    NotificationRequestSync,
    #[serde(rename_all = "camelCase")]
    SmsRequestThreads {
        #[serde(default)]
        limit: Option<u32>,
    },
    #[serde(rename_all = "camelCase")]
    SmsThreads {
        threads: Vec<SmsThread>,
    },
    #[serde(rename_all = "camelCase")]
    SmsRequestMessages {
        thread_id: String,
        #[serde(default)]
        limit: Option<u32>,
    },
    #[serde(rename_all = "camelCase")]
    SmsMessages {
        thread_id: String,
        messages: Vec<SmsMessage>,
    },
    #[serde(rename_all = "camelCase")]
    SmsSend {
        request_id: String,
        address: String,
        body: String,
    },
    #[serde(rename_all = "camelCase")]
    SmsSendResult {
        request_id: String,
        address: String,
        ok: bool,
        #[serde(default)]
        error: Option<String>,
        #[serde(default)]
        message: Option<SmsMessage>,
    },
    #[serde(rename_all = "camelCase")]
    SmsReceived {
        message: SmsMessage,
    },
    #[serde(rename_all = "camelCase")]
    MirrorStart {
        #[serde(default)]
        max_width: Option<u32>,
        #[serde(default)]
        fps: Option<u32>,
        #[serde(default)]
        quality: Option<u32>,
    },
    MirrorStop,
    #[serde(rename_all = "camelCase")]
    MirrorState {
        active: bool,
        #[serde(default)]
        width: u32,
        #[serde(default)]
        height: u32,
        #[serde(default)]
        fps: u32,
        #[serde(default)]
        touch_control_ready: bool,
        #[serde(default)]
        needs_permission: bool,
        #[serde(default)]
        error: Option<String>,
    },
    #[serde(rename_all = "camelCase")]
    MirrorTouch {
        action: String,
        x: f64,
        y: f64,
        #[serde(default)]
        end_x: Option<f64>,
        #[serde(default)]
        end_y: Option<f64>,
        #[serde(default)]
        duration_ms: Option<u64>,
    },
    #[serde(rename_all = "camelCase")]
    MirrorKey {
        action: String,
    },
    #[serde(rename_all = "camelCase")]
    MirrorText {
        text: String,
    },
}

fn default_click_action() -> String {
    "click".to_string()
}

pub fn now_iso() -> String {
    chrono::Utc::now().to_rfc3339_opts(chrono::SecondsFormat::Secs, true)
}

pub fn now_unix_ms() -> u64 {
    chrono::Utc::now().timestamp_millis().max(0) as u64
}

pub fn validate_handoff_url(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("URL cannot be empty".to_string());
    }
    let parsed = reqwest::Url::parse(trimmed).map_err(|e| format!("Invalid URL: {e}"))?;
    match parsed.scheme() {
        "http" | "https" => Ok(parsed.to_string()),
        other => Err(format!(
            "Unsupported URL scheme '{other}'. Only http and https are allowed."
        )),
    }
}

pub fn sanitize_filename(raw: &str) -> String {
    let normalized = raw.replace('\\', "/");
    let basename = normalized
        .rsplit('/')
        .next()
        .unwrap_or("file")
        .trim()
        .trim_matches('.');

    let mut clean: String = basename
        .chars()
        .map(|c| {
            if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*') || c.is_control() {
                '_'
            } else {
                c
            }
        })
        .collect();

    clean = clean.trim().trim_end_matches('.').to_string();
    if clean.is_empty() || clean == "." || clean == ".." {
        clean = "transfer.bin".to_string();
    }

    // Guard Windows reserved device filenames (CON, PRN, AUX, NUL, COM1-9, LPT1-9)
    let stem = clean.split('.').next().unwrap_or("").to_ascii_uppercase();
    let is_reserved = matches!(
        stem.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    );
    if is_reserved {
        clean = format!("_{clean}");
    }

    if clean.len() > 200 {
        let ext = clean
            .rfind('.')
            .map(|i| &clean[i..])
            .filter(|e| e.len() <= 16)
            .unwrap_or("");
        let keep = 200 - ext.len();
        let mut end = keep.min(clean.len());
        while end > 0 && !clean.is_char_boundary(end) {
            end -= 1;
        }
        let mut prefix = clean[..end].to_string();
        prefix.push_str(ext);
        clean = prefix;
    }

    clean
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitize_blocks_traversal_and_reserved() {
        assert_eq!(sanitize_filename("../../etc/passwd"), "passwd");
        assert_eq!(sanitize_filename("C:\\Windows\\System32\\cmd.exe"), "cmd.exe");
        assert_eq!(sanitize_filename("CON.txt"), "_CON.txt");
        assert_eq!(sanitize_filename(".."), "transfer.bin");
        assert_eq!(sanitize_filename("my:bad*photo?.heic"), "my_bad_photo_.heic");
    }

    #[test]
    fn sanitize_handles_unicode_spaces_and_long_multibyte_names() {
        assert_eq!(sanitize_filename("Foto Liburan Bali.jpg"), "Foto Liburan Bali.jpg");
        assert_eq!(sanitize_filename("folder/日本語ファイル 🚀.png"), "日本語ファイル 🚀.png");
        // >200 bytes of multi-byte UTF-8 characters must not panic and must preserve extension.
        let long_cjk = format!("{}.heic", "写真".repeat(60));
        let sanitized = sanitize_filename(&long_cjk);
        assert!(sanitized.len() <= 200);
        assert!(sanitized.ends_with(".heic"));
        assert!(std::str::from_utf8(sanitized.as_bytes()).is_ok());

        let long_emoji = format!("{}.mp4", "🎉".repeat(70));
        let sanitized_emoji = sanitize_filename(&long_emoji);
        assert!(sanitized_emoji.len() <= 200);
        assert!(sanitized_emoji.ends_with(".mp4"));
    }

    #[test]
    fn url_validation_restricts_schemes() {
        assert!(validate_handoff_url("https://apple.com/iphone").is_ok());
        assert!(validate_handoff_url("http://192.168.1.5:8080/test").is_ok());
        assert!(validate_handoff_url("file:///etc/passwd").is_err());
        assert!(validate_handoff_url("javascript:alert(1)").is_err());
        assert!(validate_handoff_url("cmd://open").is_err());
    }

    #[test]
    fn ws_message_serde_roundtrip() {
        let msg = WsMessage::DeviceHello {
            device_id: "dev-1".into(),
            device_name: "iPhone 16 Pro".into(),
            device_model: "iPhone".into(),
            ios_version: "18.2".into(),
            platform: Some("ios".into()),
            battery_level: 84,
            battery_state: "charging".into(),
            media_port: Some(50123),
            media_server_active: true,
            capabilities: Some(AndroidCapabilities {
                notifications: true,
                sms: true,
                screen_mirror: true,
                remote_touch: true,
                foreground_service: true,
                edition: Some("full".into()),
            }),
        };
        let json = serde_json::to_string(&msg).unwrap();
        assert!(json.contains("\"type\":\"deviceHello\""));
        assert!(json.contains("\"mediaPort\":50123"));
        assert!(json.contains("\"screenMirror\":true"));
        let decoded: WsMessage = serde_json::from_str(&json).unwrap();
        match decoded {
            WsMessage::DeviceHello {
                battery_level,
                platform,
                capabilities,
                ..
            } => {
                assert_eq!(battery_level, 84);
                assert_eq!(platform.as_deref(), Some("ios"));
                assert!(capabilities.unwrap().notifications);
            }
            _ => panic!("unexpected variant"),
        }

        let chat = WsMessage::ChatMessage {
            message: ChatMessage {
                id: "m-1".into(),
                sender: "mobile".into(),
                sender_name: "Pixel 9".into(),
                text: "Hello PC https://example.com".into(),
                timestamp: 1766830000000,
                delivered: false,
                attachment: Some(ChatAttachment {
                    transfer_id: "tx-9".into(),
                    file_name: "note.txt".into(),
                    mime_type: "text/plain".into(),
                    size_bytes: 12,
                    download_path: Some("/api/v1/transfers/tx-9/download".into()),
                    local_path: None,
                    thumbnail_base64: None,
                }),
            },
        };
        let chat_json = serde_json::to_string(&chat).unwrap();
        assert!(chat_json.contains("\"type\":\"chatMessage\""));
        assert!(chat_json.contains("\"transferId\":\"tx-9\""));
        let decoded_chat: WsMessage = serde_json::from_str(&chat_json).unwrap();
        match decoded_chat {
            WsMessage::ChatMessage { message } => assert_eq!(message.id, "m-1"),
            _ => panic!("unexpected chat variant"),
        }

        let ack = WsMessage::ChatAck {
            message_id: "m-1".into(),
            delivered_at: 1766830000100,
        };
        let ack_json = serde_json::to_string(&ack).unwrap();
        assert!(ack_json.contains("\"type\":\"chatAck\""));
        assert!(ack_json.contains("\"messageId\":\"m-1\""));

        let notif = WsMessage::NotificationPosted {
            notification: NotificationItem {
                key: "0|com.whatsapp|1|null|100".into(),
                package_name: "com.whatsapp".into(),
                app_name: "WhatsApp".into(),
                title: "Alex".into(),
                text: "On my way".into(),
                sub_text: Some("Messages".into()),
                timestamp: 1766830000200,
                can_reply: true,
                reply_label: Some("Reply".into()),
                icon_base64: None,
                category: Some("msg".into()),
                is_ongoing: false,
            },
        };
        let notif_json = serde_json::to_string(&notif).unwrap();
        assert!(notif_json.contains("\"type\":\"notificationPosted\""));
        assert!(notif_json.contains("\"canReply\":true"));
        let decoded_notif: WsMessage = serde_json::from_str(&notif_json).unwrap();
        assert!(matches!(decoded_notif, WsMessage::NotificationPosted { .. }));

        let sms = WsMessage::SmsSend {
            request_id: "req-1".into(),
            address: "+15551234567".into(),
            body: "Hello SMS".into(),
        };
        let sms_json = serde_json::to_string(&sms).unwrap();
        assert!(sms_json.contains("\"type\":\"smsSend\""));
        assert!(sms_json.contains("\"requestId\":\"req-1\""));
        let decoded_sms: WsMessage = serde_json::from_str(&sms_json).unwrap();
        assert!(matches!(decoded_sms, WsMessage::SmsSend { .. }));

        let touch = WsMessage::MirrorTouch {
            action: "swipe".into(),
            x: 0.5,
            y: 0.8,
            end_x: Some(0.5),
            end_y: Some(0.2),
            duration_ms: Some(250),
        };
        let touch_json = serde_json::to_string(&touch).unwrap();
        assert!(touch_json.contains("\"type\":\"mirrorTouch\""));
        assert!(touch_json.contains("\"endY\":0.2"));
        let decoded_touch: WsMessage = serde_json::from_str(&touch_json).unwrap();
        assert!(matches!(decoded_touch, WsMessage::MirrorTouch { .. }));

        let state_msg = WsMessage::MirrorState {
            active: true,
            width: 540,
            height: 1200,
            fps: 15,
            touch_control_ready: true,
            needs_permission: false,
            error: None,
        };
        let state_json = serde_json::to_string(&state_msg).unwrap();
        assert!(state_json.contains("\"touchControlReady\":true"));
        let decoded_state: WsMessage = serde_json::from_str(&state_json).unwrap();
        assert!(matches!(decoded_state, WsMessage::MirrorState { .. }));
    }
}
