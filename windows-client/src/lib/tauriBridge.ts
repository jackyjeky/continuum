import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import type {
  ActivityItem,
  AlbumsResponse,
  AppSettings,
  AssetsPageResponse,
  BootstrapState,
  ChatMessage,
  ClipboardPayload,
  ConnectedDeviceStatus,
  DownloadedMediaResult,
  MirrorState,
  NotificationItem,
  NotificationReplyResult,
  PairedDevicePublic,
  PairingCodeInfo,
  PhotoAssetDTO,
  RemoteStats,
  SmsMessage,
  SmsSendResult,
  SmsThread,
  TransferRecord,
} from "../types/continuum";

export const isTauriRuntime = (): boolean =>
  typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;

const PREVIEW_QR_SVG = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 220 220" shape-rendering="crispEdges"><rect width="220" height="220" fill="#FFFFFF"/><path fill="#111827" d="M20,20 h60 v60 h-60 z M30,30 v40 h40 v-40 z M40,40 h20 v20 h-20 z M140,20 h60 v60 h-60 z M150,30 v40 h40 v-40 z M160,40 h20 v20 h-20 z M20,140 h60 v60 h-60 z M30,150 v40 h40 v-40 z M40,160 h20 v20 h-20 z M95,25 h10 v20 h-10 z M115,35 h10 v30 h-10 z M95,65 h20 v10 h-20 z M25,95 h30 v10 h-30 z M70,95 h25 v10 h-25 z M110,95 h35 v10 h-35 z M160,95 h35 v10 h-35 z M95,120 h15 v15 h-15 z M125,115 h20 v20 h-20 z M165,120 h30 v15 h-30 z M100,150 h25 v10 h-25 z M140,145 h15 v30 h-15 z M170,155 h25 v15 h-25 z M105,175 h15 v20 h-15 z M135,185 h35 v10 h-35 z M180,180 h15 v15 h-15 z"/></svg>`;

function buildPreviewBootstrap(): BootstrapState {
  const now = new Date().toISOString();
  return {
    pcId: "preview-pc-id",
    settings: {
      pcName: "Studio PC",
      port: 47474,
      downloadsDir: "C:\\Users\\Demo\\Downloads\\Continuum",
      theme: "system",
      autoAcceptTransfers: true,
      autoSyncClipboard: true,
      minimizeToTray: true,
      trackpadSensitivity: 1.5,
      naturalScroll: true,
      allowRemoteKeyboard: true,
      allowRemoteMedia: true,
      allowRemotePower: false,
    },
    serverPort: 47474,
    hostIps: ["192.168.1.42"],
    mdnsActive: true,
    localProxyToken: "preview-token",
    pairing: {
      pin: "482910",
      expiresAt: new Date(Date.now() + 5 * 60 * 1000).toISOString(),
      qrPayload: "continuum://pair?host=192.168.1.42&port=47474&pin=482910&name=Studio%20PC&id=preview-pc-id",
      qrSvg: PREVIEW_QR_SVG,
      hostIps: ["192.168.1.42"],
      port: 47474,
    },
    pairedDevices: [],
    connectedDevice: null,
    transfers: [],
    activities: [
      {
        id: "act-1",
        kind: "system",
        title: "Browser preview active",
        detail: "Launch inside Tauri v2 desktop window for live mDNS, clipboard, and input control.",
        timestamp: now,
      },
    ],
    lastClipboard: null,
    chatMessages: [
      {
        id: "welcome-1",
        sender: "mobile",
        senderName: "Mobile Companion",
        text: "Quick Chat is ready over local Wi-Fi — try pasting a URL like https://apple.com or dropping a file.",
        timestamp: Date.now() - 60000,
        delivered: true,
      },
    ],
    notifications: [],
    smsThreads: [],
    mirrorState: {
      active: false,
      width: 0,
      height: 0,
      fps: 0,
      touchControlReady: false,
      needsPermission: false,
      error: null,
    },
    remoteStats: {
      totalEvents: 0,
      cursorMoves: 0,
      clicks: 0,
      scrolls: 0,
      keystrokes: 0,
      mediaCommands: 0,
      powerCommands: 0,
      lastEvent: null,
      lastEventAt: null,
    },
  };
}

let previewState = buildPreviewBootstrap();

export const continuumApi = {
  async getBootstrapState(): Promise<BootstrapState> {
    if (!isTauriRuntime()) return structuredClone(previewState);
    return invoke<BootstrapState>("get_bootstrap_state");
  },

  async refreshPairingCode(): Promise<PairingCodeInfo> {
    if (!isTauriRuntime()) {
      const pin = String(Math.floor(100000 + Math.random() * 900000));
      previewState.pairing = {
        ...previewState.pairing,
        pin,
        expiresAt: new Date(Date.now() + 5 * 60 * 1000).toISOString(),
        qrPayload: `continuum://pair?host=192.168.1.42&port=47474&pin=${pin}&name=Studio%20PC&id=preview-pc-id`,
      };
      return structuredClone(previewState.pairing);
    }
    return invoke<PairingCodeInfo>("refresh_pairing_code");
  },

  async unpairDevice(deviceId: string): Promise<boolean> {
    if (!isTauriRuntime()) {
      previewState.pairedDevices = previewState.pairedDevices.filter((d) => d.deviceId !== deviceId);
      if (previewState.connectedDevice?.deviceId === deviceId) previewState.connectedDevice = null;
      return true;
    }
    return invoke<boolean>("unpair_device", { deviceId });
  },

  async updateSettings(settings: AppSettings): Promise<AppSettings> {
    if (!isTauriRuntime()) {
      previewState.settings = settings;
      return settings;
    }
    return invoke<AppSettings>("update_settings", { settings });
  },

  async pickDownloadFolder(): Promise<string | null> {
    if (!isTauriRuntime()) return null;
    return invoke<string | null>("pick_download_folder");
  },

  async getIosAlbums(): Promise<AlbumsResponse> {
    if (!isTauriRuntime()) {
      throw new Error("iPhone Photo Library server is inactive. Pair your iPhone via the desktop app.");
    }
    return invoke<AlbumsResponse>("get_ios_albums");
  },

  async getIosAssets(albumId: string, offset = 0, limit = 60): Promise<AssetsPageResponse> {
    if (!isTauriRuntime()) {
      throw new Error("iPhone Photo Library server is inactive.");
    }
    return invoke<AssetsPageResponse>("get_ios_assets", { albumId, offset, limit });
  },

  async downloadIosAsset(
    asset: PhotoAssetDTO,
    includeLivePhotoVideo: boolean
  ): Promise<DownloadedMediaResult> {
    if (!isTauriRuntime()) {
      throw new Error("Available inside Tauri desktop runtime.");
    }
    return invoke<DownloadedMediaResult>("download_ios_asset", { asset, includeLivePhotoVideo });
  },

  async downloadIosAssetsBatch(
    assets: PhotoAssetDTO[],
    includeLivePhotoVideo: boolean
  ): Promise<DownloadedMediaResult[]> {
    if (!isTauriRuntime()) {
      throw new Error("Available inside Tauri desktop runtime.");
    }
    return invoke<DownloadedMediaResult[]>("download_ios_assets_batch", {
      assets,
      includeLivePhotoVideo,
    });
  },

  async offerFilesToIphone(paths: string[]): Promise<TransferRecord[]> {
    if (!isTauriRuntime()) {
      const now = new Date().toISOString();
      const created: TransferRecord[] = paths.map((p, idx) => ({
        transferId: `prev-${Date.now()}-${idx}`,
        fileName: p.split(/[\\/]/).pop() || "file",
        mimeType: "application/octet-stream",
        direction: "download",
        sizeBytes: 1024 * 1024 * 4,
        bytesTransferred: 0,
        speedBytesPerSec: 0,
        etaSeconds: null,
        status: "queued",
        isFolderArchive: false,
        localPath: p,
        error: null,
        createdAt: now,
        updatedAt: now,
      }));
      previewState.transfers = [...created, ...previewState.transfers];
      return created;
    }
    return invoke<TransferRecord[]>("offer_files_to_iphone", { paths });
  },

  async pickAndSendFiles(): Promise<TransferRecord[]> {
    if (!isTauriRuntime()) return [];
    return invoke<TransferRecord[]>("pick_and_send_files");
  },

  async pickAndSendFolder(): Promise<TransferRecord[]> {
    if (!isTauriRuntime()) return [];
    return invoke<TransferRecord[]>("pick_and_send_folder");
  },

  async cancelTransfer(transferId: string): Promise<boolean> {
    if (!isTauriRuntime()) {
      previewState.transfers = previewState.transfers.map((t) =>
        t.transferId === transferId ? { ...t, status: "cancelled" } : t
      );
      return true;
    }
    return invoke<boolean>("cancel_transfer", { transferId });
  },

  async revealInFolder(path: string): Promise<void> {
    if (!isTauriRuntime()) return;
    return invoke<void>("reveal_in_folder", { path });
  },

  async pushClipboardToIphone(): Promise<ClipboardPayload> {
    if (!isTauriRuntime()) {
      const text = await navigator.clipboard.readText().catch(() => "Sample clipboard text from preview");
      const payload: ClipboardPayload = {
        kind: "text",
        text,
        mimeType: "text/plain",
        sourceDevice: previewState.settings.pcName,
        timestamp: Date.now(),
      };
      previewState.lastClipboard = payload;
      return payload;
    }
    return invoke<ClipboardPayload>("push_clipboard_to_iphone");
  },

  async pullClipboardFromIphone(): Promise<ClipboardPayload | null> {
    if (!isTauriRuntime()) return previewState.lastClipboard;
    return invoke<ClipboardPayload | null>("pull_clipboard_from_iphone");
  },

  async sendUrlToIphone(url: string): Promise<string> {
    if (!isTauriRuntime()) {
      const parsed = new URL(url.trim());
      if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
        throw new Error("Only http:// and https:// URLs are allowed.");
      }
      return parsed.toString();
    }
    return invoke<string>("send_url_to_iphone", { url });
  },

  async triggerLocalMediaTest(command: string): Promise<void> {
    if (!isTauriRuntime()) {
      previewState.remoteStats = {
        ...previewState.remoteStats,
        totalEvents: previewState.remoteStats.totalEvents + 1,
        mediaCommands: previewState.remoteStats.mediaCommands + 1,
        lastEvent: `Local test: ${command}`,
        lastEventAt: new Date().toISOString(),
      };
      return;
    }
    return invoke<void>("trigger_local_media_test", { command });
  },

  async getRemoteStats(): Promise<RemoteStats> {
    if (!isTauriRuntime()) return previewState.remoteStats;
    return invoke<RemoteStats>("get_remote_stats");
  },

  async getChatMessages(): Promise<ChatMessage[]> {
    if (!isTauriRuntime()) return structuredClone(previewState.chatMessages);
    return invoke<ChatMessage[]>("get_chat_messages");
  },

  async pickChatAttachments(): Promise<string[]> {
    if (!isTauriRuntime()) return [];
    return invoke<string[]>("pick_chat_attachments");
  },

  async sendChatMessage(text: string, attachmentPaths: string[] = []): Promise<ChatMessage[]> {
    if (!isTauriRuntime()) {
      const msg: ChatMessage = {
        id: `prev-chat-${Date.now()}`,
        sender: "pc",
        senderName: previewState.settings.pcName,
        text,
        timestamp: Date.now(),
        delivered: true,
      };
      previewState.chatMessages = [...previewState.chatMessages, msg];
      return [msg];
    }
    return invoke<ChatMessage[]>("send_chat_message", { text, attachmentPaths });
  },

  async clearChatHistory(): Promise<void> {
    if (!isTauriRuntime()) {
      previewState.chatMessages = [];
      return;
    }
    return invoke<void>("clear_chat_history");
  },

  async getNotifications(): Promise<NotificationItem[]> {
    if (!isTauriRuntime()) return structuredClone(previewState.notifications);
    return invoke<NotificationItem[]>("get_notifications");
  },

  async replyNotification(key: string, replyText: string): Promise<boolean> {
    if (!isTauriRuntime()) {
      throw new Error("Connect an Android device in the desktop app to reply to notifications.");
    }
    return invoke<boolean>("reply_notification", { key, replyText });
  },

  async dismissNotification(key: string): Promise<boolean> {
    if (!isTauriRuntime()) {
      previewState.notifications = previewState.notifications.filter((n) => n.key !== key);
      return true;
    }
    return invoke<boolean>("dismiss_notification", { key });
  },

  async requestNotificationsSync(): Promise<boolean> {
    if (!isTauriRuntime()) return false;
    return invoke<boolean>("request_notifications_sync");
  },

  async getSmsThreads(): Promise<SmsThread[]> {
    if (!isTauriRuntime()) return structuredClone(previewState.smsThreads);
    return invoke<SmsThread[]>("get_sms_threads");
  },

  async getSmsMessages(threadId: string): Promise<SmsMessage[]> {
    if (!isTauriRuntime()) return [];
    return invoke<SmsMessage[]>("get_sms_messages", { threadId });
  },

  async requestSmsThreads(): Promise<boolean> {
    if (!isTauriRuntime()) return false;
    return invoke<boolean>("request_sms_threads");
  },

  async requestSmsMessages(threadId: string): Promise<boolean> {
    if (!isTauriRuntime()) return false;
    return invoke<boolean>("request_sms_messages", { threadId });
  },

  async sendSms(address: string, body: string): Promise<string> {
    if (!isTauriRuntime()) {
      throw new Error("Connect an Android device in the desktop app to send SMS.");
    }
    return invoke<string>("send_sms", { address, body });
  },

  async getMirrorState(): Promise<MirrorState> {
    if (!isTauriRuntime()) return structuredClone(previewState.mirrorState);
    return invoke<MirrorState>("get_mirror_state");
  },

  async startScreenMirror(opts?: {
    maxWidth?: number;
    fps?: number;
    quality?: number;
  }): Promise<boolean> {
    if (!isTauriRuntime()) {
      throw new Error("Connect an Android device in the desktop app to mirror its screen.");
    }
    return invoke<boolean>("start_screen_mirror", {
      maxWidth: opts?.maxWidth ?? 540,
      fps: opts?.fps ?? 15,
      quality: opts?.quality ?? 65,
    });
  },

  async stopScreenMirror(): Promise<boolean> {
    if (!isTauriRuntime()) return false;
    return invoke<boolean>("stop_screen_mirror");
  },

  async sendMirrorTouch(params: {
    action: "tap" | "longPress" | "swipe";
    x: number;
    y: number;
    endX?: number;
    endY?: number;
    durationMs?: number;
  }): Promise<boolean> {
    if (!isTauriRuntime()) return false;
    return invoke<boolean>("send_mirror_touch", {
      action: params.action,
      x: params.x,
      y: params.y,
      endX: params.endX ?? null,
      endY: params.endY ?? null,
      durationMs: params.durationMs ?? null,
    });
  },

  async sendMirrorKey(action: string): Promise<boolean> {
    if (!isTauriRuntime()) return false;
    return invoke<boolean>("send_mirror_key", { action });
  },

  async sendMirrorText(text: string): Promise<boolean> {
    if (!isTauriRuntime()) return false;
    return invoke<boolean>("send_mirror_text", { text });
  },

  async subscribeEvents(handlers: {
    onDeviceStatus: (dev: ConnectedDeviceStatus | null) => void;
    onPairingUpdated: (info: PairingCodeInfo) => void;
    onPairedDevicesUpdated: (list: PairedDevicePublic[]) => void;
    onTransferUpdated: (rec: TransferRecord) => void;
    onClipboardUpdated: (payload: ClipboardPayload) => void;
    onChatMessage: (msg: ChatMessage) => void;
    onChatAck: (messageId: string) => void;
    onNotificationsUpdated: (items: NotificationItem[]) => void;
    onNotificationReplyResult: (res: NotificationReplyResult) => void;
    onSmsThreads: (threads: SmsThread[]) => void;
    onSmsMessages: (payload: { threadId: string; messages: SmsMessage[] }) => void;
    onSmsReceived: (msg: SmsMessage) => void;
    onSmsSendResult: (res: SmsSendResult) => void;
    onMirrorState: (state: MirrorState) => void;
    onActivity: (item: ActivityItem) => void;
    onSettingsUpdated: (settings: AppSettings) => void;
    onRemoteStats: (stats: RemoteStats) => void;
    onDragDrop?: (paths: string[]) => void;
    onDragEnter?: () => void;
    onDragLeave?: () => void;
  }): Promise<UnlistenFn[]> {
    if (!isTauriRuntime()) return [];
    const unlisteners = await Promise.all([
      listen<ConnectedDeviceStatus | null>("continuum://device-status", (e) =>
        handlers.onDeviceStatus(e.payload)
      ),
      listen<PairingCodeInfo>("continuum://pairing-updated", (e) =>
        handlers.onPairingUpdated(e.payload)
      ),
      listen<PairedDevicePublic[]>("continuum://paired-devices-updated", (e) =>
        handlers.onPairedDevicesUpdated(e.payload)
      ),
      listen<TransferRecord>("continuum://transfer-updated", (e) =>
        handlers.onTransferUpdated(e.payload)
      ),
      listen<ClipboardPayload>("continuum://clipboard-updated", (e) =>
        handlers.onClipboardUpdated(e.payload)
      ),
      listen<ChatMessage>("continuum://chat-message", (e) => handlers.onChatMessage(e.payload)),
      listen<{ messageId: string }>("continuum://chat-ack", (e) =>
        handlers.onChatAck(e.payload.messageId)
      ),
      listen<NotificationItem[]>("continuum://notifications-updated", (e) =>
        handlers.onNotificationsUpdated(e.payload)
      ),
      listen<NotificationReplyResult>("continuum://notification-reply-result", (e) =>
        handlers.onNotificationReplyResult(e.payload)
      ),
      listen<SmsThread[]>("continuum://sms-threads", (e) => handlers.onSmsThreads(e.payload)),
      listen<{ threadId: string; messages: SmsMessage[] }>("continuum://sms-messages", (e) =>
        handlers.onSmsMessages(e.payload)
      ),
      listen<SmsMessage>("continuum://sms-received", (e) => handlers.onSmsReceived(e.payload)),
      listen<SmsSendResult>("continuum://sms-send-result", (e) =>
        handlers.onSmsSendResult(e.payload)
      ),
      listen<MirrorState>("continuum://mirror-state", (e) => handlers.onMirrorState(e.payload)),
      listen<ActivityItem>("continuum://activity", (e) => handlers.onActivity(e.payload)),
      listen<AppSettings>("continuum://settings-updated", (e) =>
        handlers.onSettingsUpdated(e.payload)
      ),
      listen<RemoteStats>("continuum://remote-stats", (e) => handlers.onRemoteStats(e.payload)),
      listen<{ paths: string[] }>("tauri://drag-drop", (e) => {
        handlers.onDragLeave?.();
        if (e.payload?.paths?.length) {
          handlers.onDragDrop?.(e.payload.paths);
        }
      }),
      listen("tauri://drag-enter", () => handlers.onDragEnter?.()),
      listen("tauri://drag-leave", () => handlers.onDragLeave?.()),
    ]);
    return unlisteners;
  },
};

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "0 B";
  const units = ["B", "KB", "MB", "GB", "TB"];
  const idx = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
  const val = bytes / Math.pow(1024, idx);
  return `${val >= 100 ? val.toFixed(0) : val >= 10 ? val.toFixed(1) : val.toFixed(2)} ${units[idx]}`;
}

export function formatEta(seconds: number | null | undefined): string {
  if (seconds == null || !Number.isFinite(seconds) || seconds <= 0) return "—";
  if (seconds < 60) return `${Math.ceil(seconds)}s`;
  const m = Math.floor(seconds / 60);
  const s = Math.round(seconds % 60);
  return `${m}m ${s}s`;
}

export function formatRelativeTime(iso: string): string {
  const diff = Math.max(0, Math.floor((Date.now() - new Date(iso).getTime()) / 1000));
  if (diff < 10) return "Just now";
  if (diff < 60) return `${diff}s ago`;
  if (diff < 3600) return `${Math.floor(diff / 60)}m ago`;
  if (diff < 86400) return `${Math.floor(diff / 3600)}h ago`;
  return new Date(iso).toLocaleDateString();
}
