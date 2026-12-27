import { useCallback, useEffect, useRef, useState } from "react";
import { AnimatePresence, motion } from "framer-motion";
import type {
  AppSettings,
  BootstrapState,
  ChatMessage,
  NavSection,
  NotificationReplyResult,
  SmsMessage,
  SmsSendResult,
  TransferRecord,
} from "./types/continuum";
import { continuumApi } from "./lib/tauriBridge";
import {
  createProgressThrottler,
  isTerminalTransferStatus,
  upsertTransferRecord,
} from "./lib/transferState";
import { Sidebar } from "./components/Sidebar";
import { OverviewView } from "./components/OverviewView";
import { NotificationsView } from "./components/NotificationsView";
import { SmsView } from "./components/SmsView";
import { ChatView } from "./components/ChatView";
import { MirrorView } from "./components/MirrorView";
import { PhotosView } from "./components/PhotosView";
import { TransfersView } from "./components/TransfersView";
import { RemoteView } from "./components/RemoteView";
import { SettingsView } from "./components/SettingsView";

export function App() {
  const [section, setSection] = useState<NavSection>("overview");
  const sectionRef = useRef<NavSection>("overview");
  const [state, setState] = useState<BootstrapState | null>(null);
  const [isDragOver, setIsDragOver] = useState(false);
  const [unreadChatCount, setUnreadChatCount] = useState(0);
  const [smsMessagesByThread, setSmsMessagesByThread] = useState<Record<string, SmsMessage[]>>({});
  const [lastReplyResult, setLastReplyResult] = useState<NotificationReplyResult | null>(null);
  const [lastSmsSendResult, setLastSmsSendResult] = useState<SmsSendResult | null>(null);
  const transferThrottlerRef = useRef(createProgressThrottler(100));
  const pendingTransferTimersRef = useRef<Map<string, number>>(new Map());
  const pendingTransferRecordsRef = useRef<Map<string, TransferRecord>>(new Map());

  useEffect(() => {
    sectionRef.current = section;
    if (section === "chat") {
      setUnreadChatCount(0);
    }
  }, [section]);

  // Initial bootstrap and Tauri event subscriptions
  useEffect(() => {
    let mounted = true;
    let unlisteners: Array<() => void> = [];
    const throttler = transferThrottlerRef.current;
    const timers = pendingTransferTimersRef.current;
    const pendingRecs = pendingTransferRecordsRef.current;

    const applyTransfer = (rec: TransferRecord) => {
      setState((prev) =>
        prev ? { ...prev, transfers: upsertTransferRecord(prev.transfers, rec) } : prev
      );
    };

    continuumApi.getBootstrapState().then((data) => {
      if (mounted) setState(data);
    });

    continuumApi
      .subscribeEvents({
        onDeviceStatus: (connectedDevice) => {
          setState((prev) =>
            prev
              ? {
                  ...prev,
                  connectedDevice,
                  pairedDevices: prev.pairedDevices.map((d) => ({
                    ...d,
                    connected: connectedDevice?.deviceId === d.deviceId,
                  })),
                }
              : prev
          );
        },
        onPairingUpdated: (pairing) => {
          setState((prev) => (prev ? { ...prev, pairing } : prev));
        },
        onPairedDevicesUpdated: (pairedDevices) => {
          setState((prev) => (prev ? { ...prev, pairedDevices } : prev));
        },
        onTransferUpdated: (rec: TransferRecord) => {
          const id = rec.transferId;
          if (throttler.shouldEmit(rec)) {
            const existingTimer = timers.get(id);
            if (existingTimer !== undefined) {
              window.clearTimeout(existingTimer);
              timers.delete(id);
            }
            pendingRecs.delete(id);
            applyTransfer(rec);
          } else if (!isTerminalTransferStatus(rec.status)) {
            pendingRecs.set(id, rec);
            if (!timers.has(id)) {
              const handle = window.setTimeout(() => {
                timers.delete(id);
                const latest = pendingRecs.get(id);
                pendingRecs.delete(id);
                if (mounted && latest) {
                  applyTransfer(latest);
                }
              }, 100);
              timers.set(id, handle);
            }
          }
        },
        onClipboardUpdated: (lastClipboard) => {
          setState((prev) => (prev ? { ...prev, lastClipboard } : prev));
        },
        onChatMessage: (msg: ChatMessage) => {
          setState((prev) => {
            if (!prev) return prev;
            const exists = prev.chatMessages.some((m) => m.id === msg.id);
            const chatMessages = exists
              ? prev.chatMessages.map((m) => (m.id === msg.id ? msg : m))
              : [...prev.chatMessages, msg].sort((a, b) => a.timestamp - b.timestamp);
            return { ...prev, chatMessages };
          });
          if (msg.sender === "mobile" && sectionRef.current !== "chat") {
            setUnreadChatCount((c) => c + 1);
          }
        },
        onChatAck: (messageId: string) => {
          setState((prev) =>
            prev
              ? {
                  ...prev,
                  chatMessages: prev.chatMessages.map((m) =>
                    m.id === messageId ? { ...m, delivered: true } : m
                  ),
                }
              : prev
          );
        },
        onNotificationsUpdated: (notifications) => {
          setState((prev) => (prev ? { ...prev, notifications } : prev));
        },
        onNotificationReplyResult: (res) => {
          setLastReplyResult(res);
          setTimeout(
            () => setLastReplyResult((cur) => (cur?.key === res.key ? null : cur)),
            4000
          );
        },
        onSmsThreads: (smsThreads) => {
          setState((prev) => (prev ? { ...prev, smsThreads } : prev));
        },
        onSmsMessages: ({ threadId, messages }) => {
          setSmsMessagesByThread((prev) => ({ ...prev, [threadId]: messages }));
        },
        onSmsReceived: () => {
          /* Threads/messages already synced by continuum://sms-threads & sms-messages */
        },
        onSmsSendResult: (res) => {
          setLastSmsSendResult(res);
          setTimeout(
            () => setLastSmsSendResult((cur) => (cur?.requestId === res.requestId ? null : cur)),
            4000
          );
        },
        onMirrorState: (mirrorState) => {
          setState((prev) => (prev ? { ...prev, mirrorState } : prev));
        },
        onActivity: (item) => {
          setState((prev) =>
            prev ? { ...prev, activities: [item, ...prev.activities].slice(0, 80) } : prev
          );
        },
        onSettingsUpdated: (settings) => {
          setState((prev) => (prev ? { ...prev, settings } : prev));
        },
        onRemoteStats: (remoteStats) => {
          setState((prev) => (prev ? { ...prev, remoteStats } : prev));
        },
        onDragEnter: () => setIsDragOver(true),
        onDragLeave: () => setIsDragOver(false),
        onDragDrop: (paths) => {
          if (sectionRef.current === "chat") {
            void continuumApi.sendChatMessage("", paths);
          } else {
            setSection("transfers");
            void continuumApi.offerFilesToIphone(paths);
          }
        },
      })
      .then((fns) => {
        if (mounted) unlisteners = fns;
        else fns.forEach((f) => f());
      });

    return () => {
      mounted = false;
      timers.forEach((handle) => window.clearTimeout(handle));
      timers.clear();
      pendingRecs.clear();
      unlisteners.forEach((fn) => fn());
    };
  }, []);

  // Apply Light / Dark / System theme class
  useEffect(() => {
    const theme = state?.settings.theme ?? "system";
    const root = document.documentElement;
    const mq = window.matchMedia("(prefers-color-scheme: dark)");
    const apply = () => {
      const dark = theme === "dark" || (theme === "system" && mq.matches);
      root.classList.toggle("dark", dark);
    };
    apply();
    mq.addEventListener("change", apply);
    return () => mq.removeEventListener("change", apply);
  }, [state?.settings.theme]);

  if (!state) {
    return (
      <div className="h-full w-full flex items-center justify-center bg-[var(--continuum-bg)] text-[var(--continuum-text-secondary)] text-[14px]">
        Starting Continuum…
      </div>
    );
  }

  const activeTransferCount = state.transfers.filter(
    (t) => t.status === "queued" || t.status === "inProgress"
  ).length;
  const smsUnreadCount = state.smsThreads.reduce((acc, t) => acc + (t.unreadCount || 0), 0);

  const handleUpdateSettings = async (next: AppSettings) => {
    const saved = await continuumApi.updateSettings(next);
    setState((prev) => (prev ? { ...prev, settings: saved } : prev));
  };

  const handlePickFolder = async () => {
    const folder = await continuumApi.pickDownloadFolder();
    if (folder) {
      await handleUpdateSettings({ ...state.settings, downloadsDir: folder });
    }
  };

  const handleRefreshPin = async () => {
    const pairing = await continuumApi.refreshPairingCode();
    setState((prev) => (prev ? { ...prev, pairing } : prev));
  };

  const handleUnpair = async (deviceId: string) => {
    await continuumApi.unpairDevice(deviceId);
    setState((prev) =>
      prev
        ? {
            ...prev,
            pairedDevices: prev.pairedDevices.filter((d) => d.deviceId !== deviceId),
            connectedDevice:
              prev.connectedDevice?.deviceId === deviceId ? null : prev.connectedDevice,
          }
        : prev
    );
  };

  const handlePushClip = async () => {
    const payload = await continuumApi.pushClipboardToIphone();
    setState((prev) => (prev ? { ...prev, lastClipboard: payload } : prev));
  };

  const handlePullClip = async () => {
    await continuumApi.pullClipboardFromIphone();
  };

  const handleSendUrl = async (url: string) => {
    await continuumApi.sendUrlToIphone(url);
  };

  const handleSendFiles = useCallback(async () => {
    await continuumApi.pickAndSendFiles();
  }, []);

  const handleSendFolder = useCallback(async () => {
    await continuumApi.pickAndSendFolder();
  }, []);

  const handleCancelTransfer = useCallback(async (id: string) => {
    await continuumApi.cancelTransfer(id);
  }, []);

  const handleSelectSection = useCallback((next: NavSection) => {
    setSection(next);
  }, []);

  const handleTestMedia = async (command: string) => {
    await continuumApi.triggerLocalMediaTest(command);
    const remoteStats = await continuumApi.getRemoteStats();
    setState((prev) => (prev ? { ...prev, remoteStats } : prev));
  };

  const handleSendChat = async (text: string, attachmentPaths: string[] = []) => {
    const created = await continuumApi.sendChatMessage(text, attachmentPaths);
    setState((prev) => {
      if (!prev) return prev;
      const merged = [...prev.chatMessages];
      for (const msg of created) {
        if (!merged.some((m) => m.id === msg.id)) {
          merged.push(msg);
        }
      }
      merged.sort((a, b) => a.timestamp - b.timestamp);
      return { ...prev, chatMessages: merged };
    });
  };

  const handleClearChat = async () => {
    await continuumApi.clearChatHistory();
    setState((prev) => (prev ? { ...prev, chatMessages: [] } : prev));
  };

  const handleReplyNotification = async (key: string, replyText: string) => {
    await continuumApi.replyNotification(key, replyText);
  };

  const handleDismissNotification = async (key: string) => {
    await continuumApi.dismissNotification(key);
    setState((prev) =>
      prev
        ? { ...prev, notifications: prev.notifications.filter((n) => n.key !== key) }
        : prev
    );
  };

  const handleRefreshNotifications = async () => {
    await continuumApi.requestNotificationsSync();
  };

  const handleRefreshSmsThreads = async () => {
    await continuumApi.requestSmsThreads();
  };

  const handleLoadSmsMessages = async (threadId: string) => {
    const cached = await continuumApi.getSmsMessages(threadId);
    if (cached.length > 0) {
      setSmsMessagesByThread((prev) => ({ ...prev, [threadId]: cached }));
    }
    await continuumApi.requestSmsMessages(threadId);
  };

  const handleSendSms = async (address: string, body: string) => {
    await continuumApi.sendSms(address, body);
  };

  const handleStartMirror = async (opts: { maxWidth: number; fps: number; quality: number }) => {
    await continuumApi.startScreenMirror(opts);
  };

  const handleStopMirror = async () => {
    await continuumApi.stopScreenMirror();
  };

  return (
    <div className="h-full w-full flex overflow-hidden bg-[var(--continuum-bg)] text-[var(--continuum-text)]">
      <Sidebar
        activeSection={section}
        onSelect={handleSelectSection}
        connectedDevice={state.connectedDevice}
        serverPort={state.serverPort}
        mdnsActive={state.mdnsActive}
        activeTransferCount={activeTransferCount}
        unreadChatCount={unreadChatCount}
        notificationCount={state.notifications.length}
        smsUnreadCount={smsUnreadCount}
        mirrorActive={state.mirrorState.active}
      />

      <main className="flex-1 h-full overflow-y-auto px-8 py-7">
        <div className="max-w-5xl mx-auto">
          <AnimatePresence mode="wait">
            <motion.div
              key={section}
              initial={{ opacity: 0, y: 10 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -6 }}
              transition={{ type: "spring", stiffness: 420, damping: 34 }}
            >
              {section === "overview" && (
                <OverviewView
                  pcName={state.settings.pcName}
                  connectedDevice={state.connectedDevice}
                  pairing={state.pairing}
                  mdnsActive={state.mdnsActive}
                  lastClipboard={state.lastClipboard}
                  activities={state.activities}
                  onRefreshPin={handleRefreshPin}
                  onPushClipboard={handlePushClip}
                  onPullClipboard={handlePullClip}
                  onSendUrl={handleSendUrl}
                  onNavigate={handleSelectSection}
                />
              )}
              {section === "notifications" && (
                <NotificationsView
                  notifications={state.notifications}
                  connectedDevice={state.connectedDevice}
                  lastReplyResult={lastReplyResult}
                  onReply={handleReplyNotification}
                  onDismiss={handleDismissNotification}
                  onRefresh={handleRefreshNotifications}
                />
              )}
              {section === "sms" && (
                <SmsView
                  threads={state.smsThreads}
                  messagesByThread={smsMessagesByThread}
                  connectedDevice={state.connectedDevice}
                  lastSendResult={lastSmsSendResult}
                  onRefreshThreads={handleRefreshSmsThreads}
                  onLoadMessages={handleLoadSmsMessages}
                  onSendSms={handleSendSms}
                />
              )}
              {section === "chat" && (
                <ChatView
                  messages={state.chatMessages}
                  connectedDevice={state.connectedDevice}
                  isDragOver={isDragOver}
                  onSend={handleSendChat}
                  onClear={handleClearChat}
                />
              )}
              {section === "mirror" && (
                <MirrorView
                  connectedDevice={state.connectedDevice}
                  mirrorState={state.mirrorState}
                  serverPort={state.serverPort}
                  localProxyToken={state.localProxyToken}
                  onStart={handleStartMirror}
                  onStop={handleStopMirror}
                  onTouch={(params) => continuumApi.sendMirrorTouch(params).then(() => undefined)}
                  onKey={(action) => continuumApi.sendMirrorKey(action).then(() => undefined)}
                  onText={(text) => continuumApi.sendMirrorText(text).then(() => undefined)}
                />
              )}
              {section === "photos" && (
                <PhotosView
                  connectedDevice={state.connectedDevice}
                  serverPort={state.serverPort}
                  localProxyToken={state.localProxyToken}
                />
              )}
              {section === "transfers" && (
                <TransfersView
                  transfers={state.transfers}
                  connectedDevice={state.connectedDevice}
                  isDragOver={isDragOver}
                  onSendFiles={handleSendFiles}
                  onSendFolder={handleSendFolder}
                  onCancelTransfer={handleCancelTransfer}
                />
              )}
              {section === "remote" && (
                <RemoteView
                  settings={state.settings}
                  connectedDevice={state.connectedDevice}
                  remoteStats={state.remoteStats}
                  onUpdateSettings={handleUpdateSettings}
                  onTestMedia={handleTestMedia}
                />
              )}
              {section === "settings" && (
                <SettingsView
                  pcId={state.pcId}
                  settings={state.settings}
                  serverPort={state.serverPort}
                  hostIps={state.hostIps}
                  pairedDevices={state.pairedDevices}
                  onUpdateSettings={handleUpdateSettings}
                  onPickFolder={handlePickFolder}
                  onUnpairDevice={handleUnpair}
                />
              )}
            </motion.div>
          </AnimatePresence>
        </div>
      </main>
    </div>
  );
}

export default App;
