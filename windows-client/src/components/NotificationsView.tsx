import { useMemo, useState } from "react";
import {
  Bell,
  BellOff,
  Check,
  RefreshCw,
  Send,
  Smartphone,
  X,
} from "lucide-react";
import type {
  ConnectedDeviceStatus,
  NotificationItem,
  NotificationReplyResult,
} from "../types/continuum";

interface NotificationsViewProps {
  notifications: NotificationItem[];
  connectedDevice: ConnectedDeviceStatus | null;
  lastReplyResult: NotificationReplyResult | null;
  onReply: (key: string, replyText: string) => Promise<void>;
  onDismiss: (key: string) => Promise<void>;
  onRefresh: () => Promise<void>;
}

function formatTime(ts: number): string {
  const diffSec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (diffSec < 30) return "Now";
  if (diffSec < 3600) return `${Math.floor(diffSec / 60)}m`;
  if (diffSec < 86400) return `${Math.floor(diffSec / 3600)}h`;
  return new Date(ts).toLocaleDateString();
}

export function NotificationsView({
  notifications,
  connectedDevice,
  lastReplyResult,
  onReply,
  onDismiss,
  onRefresh,
}: NotificationsViewProps) {
  const [selectedApp, setSelectedApp] = useState<string>("all");
  const [replyDrafts, setReplyDrafts] = useState<Record<string, string>>({});
  const [sendingKey, setSendingKey] = useState<string | null>(null);
  const [refreshing, setRefreshing] = useState(false);

  const isAndroid = connectedDevice?.platform === "android";
  const isStandardEdition = isAndroid && connectedDevice?.capabilities?.edition === "standard";
  const listenerReady = connectedDevice?.capabilities?.notifications ?? false;

  const apps = useMemo(() => {
    const map = new Map<string, { packageName: string; appName: string; count: number }>();
    for (const n of notifications) {
      const prev = map.get(n.packageName);
      if (prev) prev.count += 1;
      else map.set(n.packageName, { packageName: n.packageName, appName: n.appName, count: 1 });
    }
    return Array.from(map.values()).sort((a, b) => b.count - a.count);
  }, [notifications]);

  const filtered = useMemo(
    () =>
      selectedApp === "all"
        ? notifications
        : notifications.filter((n) => n.packageName === selectedApp),
    [notifications, selectedApp]
  );

  const handleSendReply = async (item: NotificationItem) => {
    const text = (replyDrafts[item.key] ?? "").trim();
    if (!text || sendingKey) return;
    setSendingKey(item.key);
    try {
      await onReply(item.key, text);
      setReplyDrafts((prev) => ({ ...prev, [item.key]: "" }));
    } finally {
      setSendingKey(null);
    }
  };

  const handleRefresh = async () => {
    setRefreshing(true);
    try {
      await onRefresh();
    } finally {
      setTimeout(() => setRefreshing(false), 350);
    }
  };

  return (
    <div className="flex flex-col gap-5">
      <header className="flex items-end justify-between gap-4">
        <div>
          <h2 className="font-display text-[30px] font-bold tracking-tight">Notifications</h2>
          <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
            Live Android alerts with inline RemoteInput reply (WhatsApp, Instagram, Telegram &amp; more)
          </p>
        </div>
        <button
          type="button"
          onClick={() => void handleRefresh()}
          disabled={!connectedDevice || !isAndroid || isStandardEdition}
          className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium hairline-border bg-[var(--continuum-card)] hover:opacity-90 disabled:opacity-45 transition cursor-pointer"
        >
          <RefreshCw className={`w-3.5 h-3.5 ${refreshing ? "animate-spin" : ""}`} />
          Sync Now
        </button>
      </header>

      {!connectedDevice ? (
        <div
          className="rounded-3xl p-8 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <div className="w-12 h-12 rounded-2xl bg-[#007AFF]/10 dark:bg-[#0A84FF]/15 text-[#007AFF] dark:text-[#0A84FF] flex items-center justify-center mb-1">
            <Smartphone className="w-6 h-6" />
          </div>
          <h3 className="text-[16px] font-semibold">No Android device connected</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-md">
            Pair your Android phone on the Overview screen to stream notifications and reply directly from Windows.
          </p>
        </div>
      ) : !isAndroid ? (
        <div
          className="rounded-3xl p-8 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <div className="w-12 h-12 rounded-2xl bg-[#FF9500]/12 text-[#FF9500] flex items-center justify-center mb-1">
            <BellOff className="w-6 h-6" />
          </div>
          <h3 className="text-[16px] font-semibold">Inline Notification Reply is Android-only</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-md">
            iOS restricts third-party apps from reading system notifications or invoking RemoteInput. Use Windows Bluetooth ANCS for iPhone alerts.
          </p>
        </div>
      ) : isStandardEdition ? (
        <div
          className="rounded-3xl p-8 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <div className="w-12 h-12 rounded-2xl bg-[#FF9500]/12 text-[#FF9500] flex items-center justify-center mb-1">
            <BellOff className="w-6 h-6" />
          </div>
          <h3 className="text-[16px] font-semibold">Notification Mirroring requires Full Edition</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-lg leading-relaxed">
            Your device is running <strong>Continuum-Android.apk</strong> (Standard Edition), which omits{" "}
            <code className="px-1 py-0.5 rounded bg-[var(--continuum-surface-muted)]">NotificationListenerService</code>, SMS, and Accessibility so Google Play Protect allows direct sideloading.
            Install <strong>Continuum-Android-FullSMS.apk</strong> via ADB to enable phone-to-PC notification mirroring and inline replies.
          </p>
        </div>
      ) : !listenerReady ? (
        <div
          className="rounded-2xl px-4 py-3.5 hairline-border flex items-center gap-3 text-[13px]"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <Bell className="w-4 h-4 text-[#FF9500] shrink-0" />
          <span>
            Enable <strong>Notification Access</strong> in the Continuum Android app under{" "}
            <strong>Connect → Phone Link Services</strong> to start streaming live alerts.
          </span>
        </div>
      ) : null}

      {apps.length > 0 && (
        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={() => setSelectedApp("all")}
            className={`px-3 py-1.5 rounded-full text-[12px] font-medium transition cursor-pointer ${
              selectedApp === "all"
                ? "bg-[#007AFF] dark:bg-[#0A84FF] text-white"
                : "hairline-border bg-[var(--continuum-card)] text-[var(--continuum-text-secondary)]"
            }`}
          >
            All ({notifications.length})
          </button>
          {apps.map((app) => (
            <button
              key={app.packageName}
              type="button"
              onClick={() => setSelectedApp(app.packageName)}
              className={`px-3 py-1.5 rounded-full text-[12px] font-medium transition cursor-pointer ${
                selectedApp === app.packageName
                  ? "bg-[#007AFF] dark:bg-[#0A84FF] text-white"
                  : "hairline-border bg-[var(--continuum-card)] text-[var(--continuum-text-secondary)]"
              }`}
            >
              {app.appName} ({app.count})
            </button>
          ))}
        </div>
      )}

      {filtered.length === 0 ? (
        isAndroid && listenerReady ? (
          <div
            className="rounded-3xl p-10 hairline-border text-center text-[var(--continuum-text-secondary)] text-[14px]"
            style={{ backgroundColor: "var(--continuum-card)" }}
          >
            All caught up — no active notifications on {connectedDevice.deviceName}.
          </div>
        ) : null
      ) : (
        <div className="flex flex-col gap-3">
          {filtered.map((item) => {
            const replyStatus = lastReplyResult?.key === item.key ? lastReplyResult : null;
            return (
              <article
                key={item.key}
                className="rounded-2xl p-4 hairline-border transition-all"
                style={{ backgroundColor: "var(--continuum-card)" }}
              >
                <div className="flex items-start gap-3">
                  {item.iconBase64 ? (
                    <img
                      src={`data:image/png;base64,${item.iconBase64}`}
                      alt={item.appName}
                      className="w-10 h-10 rounded-xl shrink-0 ring-1 ring-black/5 dark:ring-white/10"
                    />
                  ) : (
                    <div className="w-10 h-10 rounded-xl shrink-0 bg-[#007AFF]/12 dark:bg-[#0A84FF]/20 text-[#007AFF] dark:text-[#0A84FF] font-semibold text-[15px] flex items-center justify-center">
                      {item.appName.slice(0, 1).toUpperCase()}
                    </div>
                  )}

                  <div className="min-w-0 flex-1">
                    <div className="flex items-center justify-between gap-2">
                      <div className="flex items-center gap-2 min-w-0">
                        <span className="text-[12px] font-semibold text-[#007AFF] dark:text-[#0A84FF] truncate">
                          {item.appName}
                        </span>
                        {item.subText && (
                          <span className="text-[11px] text-[var(--continuum-text-secondary)] truncate">
                            · {item.subText}
                          </span>
                        )}
                      </div>
                      <div className="flex items-center gap-2 shrink-0">
                        <span className="text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
                          {formatTime(item.timestamp)}
                        </span>
                        <button
                          type="button"
                          onClick={() => void onDismiss(item.key)}
                          title="Dismiss notification on phone"
                          className="p-1 rounded-lg text-[var(--continuum-text-secondary)] hover:bg-black/5 dark:hover:bg-white/10 hover:text-[#FF3B30] transition cursor-pointer"
                        >
                          <X className="w-3.5 h-3.5" />
                        </button>
                      </div>
                    </div>

                    <h3 className="text-[14px] font-semibold mt-0.5 truncate">
                      {item.title || item.appName}
                    </h3>
                    {item.text && (
                      <p className="text-[13px] text-[var(--continuum-text-secondary)] mt-0.5 whitespace-pre-wrap break-words">
                        {item.text}
                      </p>
                    )}

                    {item.canReply && (
                      <div className="mt-3 flex items-center gap-2">
                        <input
                          type="text"
                          value={replyDrafts[item.key] ?? ""}
                          onChange={(e) =>
                            setReplyDrafts((prev) => ({ ...prev, [item.key]: e.target.value }))
                          }
                          onKeyDown={(e) => {
                            if (e.key === "Enter" && !e.shiftKey) {
                              e.preventDefault();
                              void handleSendReply(item);
                            }
                          }}
                          placeholder={`${item.replyLabel || "Reply"} to ${item.title || item.appName}…`}
                          className="flex-1 px-3.5 py-2 rounded-xl text-[13px] hairline-border bg-black/[0.03] dark:bg-white/[0.05] outline-none focus:ring-2 focus:ring-[#007AFF]/40"
                        />
                        <button
                          type="button"
                          disabled={sendingKey === item.key || !(replyDrafts[item.key] ?? "").trim()}
                          onClick={() => void handleSendReply(item)}
                          className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white disabled:opacity-40 transition cursor-pointer"
                        >
                          <Send className="w-3.5 h-3.5" />
                          Reply
                        </button>
                      </div>
                    )}

                    {replyStatus && (
                      <div
                        className={`mt-2 text-[11px] inline-flex items-center gap-1 ${
                          replyStatus.ok ? "text-[#34C759] dark:text-[#30D158]" : "text-[#FF3B30]"
                        }`}
                      >
                        {replyStatus.ok ? (
                          <>
                            <Check className="w-3 h-3" />
                            Reply delivered to {item.appName}
                          </>
                        ) : (
                          replyStatus.error || "Reply failed"
                        )}
                      </div>
                    )}
                  </div>
                </div>
              </article>
            );
          })}
        </div>
      )}
    </div>
  );
}
