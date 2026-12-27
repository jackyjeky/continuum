export type NavSection =
  | "overview"
  | "notifications"
  | "sms"
  | "chat"
  | "mirror"
  | "photos"
  | "transfers"
  | "remote"
  | "settings";

export interface AndroidCapabilities {
  notifications: boolean;
  sms: boolean;
  screenMirror: boolean;
  remoteTouch: boolean;
  foregroundService: boolean;
  edition?: "standard" | "full" | string | null;
}

export interface NotificationItem {
  key: string;
  packageName: string;
  appName: string;
  title: string;
  text: string;
  subText?: string | null;
  timestamp: number;
  canReply: boolean;
  replyLabel?: string | null;
  iconBase64?: string | null;
  category?: string | null;
  isOngoing: boolean;
}

export interface NotificationReplyResult {
  key: string;
  ok: boolean;
  error?: string | null;
}

export interface SmsThread {
  threadId: string;
  address: string;
  contactName?: string | null;
  snippet: string;
  timestamp: number;
  unreadCount: number;
  messageCount: number;
}

export interface SmsMessage {
  id: string;
  threadId: string;
  address: string;
  contactName?: string | null;
  body: string;
  timestamp: number;
  direction: "incoming" | "outgoing" | string;
  status: string;
  read: boolean;
}

export interface SmsSendResult {
  requestId: string;
  address: string;
  ok: boolean;
  error?: string | null;
  message?: SmsMessage | null;
}

export interface MirrorState {
  active: boolean;
  width: number;
  height: number;
  fps: number;
  touchControlReady: boolean;
  needsPermission: boolean;
  error?: string | null;
}

export interface AppSettings {
  pcName: string;
  port: number;
  downloadsDir: string;
  theme: "system" | "light" | "dark";
  autoAcceptTransfers: boolean;
  autoSyncClipboard: boolean;
  minimizeToTray: boolean;
  trackpadSensitivity: number;
  naturalScroll: boolean;
  allowRemoteKeyboard: boolean;
  allowRemoteMedia: boolean;
  allowRemotePower: boolean;
}

export interface PairingCodeInfo {
  pin: string;
  expiresAt: string;
  qrPayload: string;
  qrSvg: string;
  hostIps: string[];
  port: number;
}

export interface PairedDevicePublic {
  deviceId: string;
  deviceName: string;
  deviceModel: string;
  iosVersion: string;
  platform?: string | null;
  pairedAt: string;
  lastSeenAt: string;
  connected: boolean;
}

export interface ConnectedDeviceStatus {
  deviceId: string;
  deviceName: string;
  deviceModel: string;
  iosVersion: string;
  platform?: string | null;
  batteryLevel: number;
  batteryState: string;
  mediaPort: number | null;
  mediaServerActive: boolean;
  rttMs: number | null;
  peerIp: string;
  connectedAt: string;
  capabilities?: AndroidCapabilities | null;
}

export interface TransferRecord {
  transferId: string;
  fileName: string;
  mimeType: string;
  direction: "upload" | "download";
  sizeBytes: number;
  bytesTransferred: number;
  speedBytesPerSec: number;
  etaSeconds: number | null;
  status: "queued" | "inProgress" | "completed" | "failed" | "cancelled";
  isFolderArchive: boolean;
  localPath: string | null;
  error: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface ClipboardPayload {
  kind: "text" | "image";
  text?: string | null;
  imageBase64?: string | null;
  mimeType?: string | null;
  sourceDevice?: string | null;
  timestamp?: number | null;
}

export interface ChatAttachment {
  transferId: string;
  fileName: string;
  mimeType: string;
  sizeBytes: number;
  downloadPath?: string | null;
  localPath?: string | null;
  thumbnailBase64?: string | null;
}

export interface ChatMessage {
  id: string;
  sender: "pc" | "mobile";
  senderName: string;
  text: string;
  timestamp: number;
  delivered: boolean;
  attachment?: ChatAttachment | null;
}

export interface ActivityItem {
  id: string;
  kind:
    | "pair"
    | "clipboard"
    | "url"
    | "transfer"
    | "photo"
    | "remote"
    | "system"
    | "chat"
    | "notification"
    | "sms"
    | "mirror";
  title: string;
  detail: string;
  timestamp: string;
}

export interface AlbumDTO {
  id: string;
  title: string;
  count: number;
  coverAssetId?: string | null;
  subtype: string;
}

export interface AlbumsResponse {
  albums: AlbumDTO[];
}

export interface PhotoAssetDTO {
  id: string;
  filename: string;
  mediaType: "photo" | "video";
  width: number;
  height: number;
  duration: number;
  createdAt: string;
  isFavorite: boolean;
  hasLivePhoto: boolean;
  fileSize: number;
}

export interface AssetsPageResponse {
  albumId: string;
  total: number;
  offset: number;
  limit: number;
  assets: PhotoAssetDTO[];
}

export interface DownloadedMediaResult {
  assetId: string;
  savedPaths: string[];
  transferIds: string[];
}

export interface RemoteStats {
  totalEvents: number;
  cursorMoves: number;
  clicks: number;
  scrolls: number;
  keystrokes: number;
  mediaCommands: number;
  powerCommands: number;
  lastEvent: string | null;
  lastEventAt: string | null;
}

export interface BootstrapState {
  pcId: string;
  settings: AppSettings;
  serverPort: number;
  hostIps: string[];
  mdnsActive: boolean;
  localProxyToken: string;
  pairing: PairingCodeInfo;
  pairedDevices: PairedDevicePublic[];
  connectedDevice: ConnectedDeviceStatus | null;
  transfers: TransferRecord[];
  activities: ActivityItem[];
  lastClipboard: ClipboardPayload | null;
  chatMessages: ChatMessage[];
  notifications: NotificationItem[];
  smsThreads: SmsThread[];
  mirrorState: MirrorState;
  remoteStats: RemoteStats;
}
