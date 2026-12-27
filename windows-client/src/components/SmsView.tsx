import { useEffect, useMemo, useRef, useState } from "react";
import {
  Check,
  MessageCircle,
  Plus,
  RefreshCw,
  Search,
  Send,
  Smartphone,
  X,
} from "lucide-react";
import type {
  ConnectedDeviceStatus,
  SmsMessage,
  SmsSendResult,
  SmsThread,
} from "../types/continuum";

interface SmsViewProps {
  threads: SmsThread[];
  messagesByThread: Record<string, SmsMessage[]>;
  connectedDevice: ConnectedDeviceStatus | null;
  lastSendResult: SmsSendResult | null;
  onRefreshThreads: () => Promise<void>;
  onLoadMessages: (threadId: string) => Promise<void>;
  onSendSms: (address: string, body: string) => Promise<void>;
}

function formatThreadTime(ts: number): string {
  const date = new Date(ts);
  const diff = Date.now() - ts;
  if (diff < 86400_000) {
    return date.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  }
  return date.toLocaleDateString([], { month: "short", day: "numeric" });
}

export function SmsView({
  threads,
  messagesByThread,
  connectedDevice,
  lastSendResult,
  onRefreshThreads,
  onLoadMessages,
  onSendSms,
}: SmsViewProps) {
  const [search, setSearch] = useState("");
  const [activeThreadId, setActiveThreadId] = useState<string | null>(null);
  const [draft, setDraft] = useState("");
  const [sending, setSending] = useState(false);
  const [showNew, setShowNew] = useState(false);
  const [newAddress, setNewAddress] = useState("");
  const [newBody, setNewBody] = useState("");
  const [refreshing, setRefreshing] = useState(false);
  const bottomRef = useRef<HTMLDivElement | null>(null);

  const isAndroid = connectedDevice?.platform === "android";
  const isStandardEdition = isAndroid && connectedDevice?.capabilities?.edition === "standard";
  const smsReady = connectedDevice?.capabilities?.sms ?? false;

  const filteredThreads = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return threads;
    return threads.filter(
      (t) =>
        (t.contactName ?? "").toLowerCase().includes(q) ||
        t.address.toLowerCase().includes(q) ||
        t.snippet.toLowerCase().includes(q)
    );
  }, [threads, search]);

  useEffect(() => {
    if (!activeThreadId && threads.length > 0) {
      const first = threads[0].threadId;
      setActiveThreadId(first);
      void onLoadMessages(first);
    }
  }, [activeThreadId, threads, onLoadMessages]);

  const activeThread = useMemo(
    () => threads.find((t) => t.threadId === activeThreadId) ?? null,
    [threads, activeThreadId]
  );

  const activeMessages = activeThreadId ? messagesByThread[activeThreadId] ?? [] : [];

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: "smooth" });
  }, [activeMessages.length, activeThreadId]);

  const handleSelectThread = (threadId: string) => {
    setShowNew(false);
    setActiveThreadId(threadId);
    void onLoadMessages(threadId);
  };

  const handleRefresh = async () => {
    setRefreshing(true);
    try {
      await onRefreshThreads();
    } finally {
      setTimeout(() => setRefreshing(false), 350);
    }
  };

  const handleSendReply = async () => {
    if (!activeThread || !draft.trim() || sending) return;
    setSending(true);
    try {
      await onSendSms(activeThread.address, draft.trim());
      setDraft("");
    } finally {
      setSending(false);
    }
  };

  const handleSendNew = async () => {
    if (!newAddress.trim() || !newBody.trim() || sending) return;
    setSending(true);
    try {
      await onSendSms(newAddress.trim(), newBody.trim());
      setNewAddress("");
      setNewBody("");
      setShowNew(false);
      await onRefreshThreads();
    } finally {
      setSending(false);
    }
  };

  return (
    <div className="flex flex-col h-[calc(100vh-56px)] max-h-[860px] gap-4">
      <header className="flex items-end justify-between gap-4 shrink-0">
        <div>
          <h2 className="font-display text-[30px] font-bold tracking-tight">SMS</h2>
          <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
            Read &amp; send Android text messages directly over Wi-Fi
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            disabled={!isAndroid || !smsReady}
            onClick={() => setShowNew((v) => !v)}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white disabled:opacity-45 transition cursor-pointer"
          >
            {showNew ? <X className="w-3.5 h-3.5" /> : <Plus className="w-3.5 h-3.5" />}
            New SMS
          </button>
          <button
            type="button"
            disabled={!isAndroid || isStandardEdition}
            onClick={() => void handleRefresh()}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium hairline-border bg-[var(--continuum-card)] disabled:opacity-45 transition cursor-pointer"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${refreshing ? "animate-spin" : ""}`} />
            Refresh
          </button>
        </div>
      </header>

      {!connectedDevice ? (
        <div
          className="rounded-3xl p-8 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <Smartphone className="w-7 h-7 text-[#007AFF] dark:text-[#0A84FF] mb-1" />
          <h3 className="text-[16px] font-semibold">No Android device connected</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-md">
            Connect your Android phone to browse SMS threads and send replies from your PC keyboard.
          </p>
        </div>
      ) : !isAndroid ? (
        <div
          className="rounded-3xl p-8 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <MessageCircle className="w-7 h-7 text-[#FF9500] mb-1" />
          <h3 className="text-[16px] font-semibold">Direct SMS Sync is Android-only</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-md">
            Apple blocks third-party iOS apps from accessing the SMS/iMessage database. Pair your iPhone via Windows Bluetooth MAP for basic SMS relay.
          </p>
        </div>
      ) : isStandardEdition ? (
        <div
          className="rounded-3xl p-8 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <MessageCircle className="w-7 h-7 text-[#FF9500] mb-1" />
          <h3 className="text-[16px] font-semibold">SMS Sync requires Full Edition</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-lg leading-relaxed">
            Your device is running <strong>Continuum-Android.apk</strong> (Standard Edition), which omits{" "}
            <code className="px-1 py-0.5 rounded bg-[var(--continuum-surface-muted)]">READ_SMS</code> /{" "}
            <code className="px-1 py-0.5 rounded bg-[var(--continuum-surface-muted)]">SEND_SMS</code> so Google Play Protect allows direct sideloading.
            Install <strong>Continuum-Android-FullSMS.apk</strong> via ADB for SMS inbox sync and replies.
          </p>
        </div>
      ) : (
        <>
          {!smsReady && (
            <div
              className="rounded-2xl px-4 py-3 hairline-border text-[13px] shrink-0"
              style={{ backgroundColor: "var(--continuum-card)" }}
            >
              Grant <strong>SMS</strong> (and optional <strong>Contacts</strong>) permission in the Continuum Android app under <strong>Connect → Phone Link Services</strong>.
            </div>
          )}

          {showNew && (
            <div
              className="rounded-2xl p-4 hairline-border flex flex-col gap-2.5 shrink-0"
              style={{ backgroundColor: "var(--continuum-card)" }}
            >
              <div className="flex items-center gap-2">
                <input
                  type="tel"
                  value={newAddress}
                  onChange={(e) => setNewAddress(e.target.value)}
                  placeholder="Phone number (e.g. +15551234567)"
                  className="w-64 px-3 py-2 rounded-xl text-[13px] hairline-border bg-black/[0.03] dark:bg-white/[0.05] outline-none focus:ring-2 focus:ring-[#007AFF]/40"
                />
                <input
                  type="text"
                  value={newBody}
                  onChange={(e) => setNewBody(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") {
                      e.preventDefault();
                      void handleSendNew();
                    }
                  }}
                  placeholder="Write your text message…"
                  className="flex-1 px-3 py-2 rounded-xl text-[13px] hairline-border bg-black/[0.03] dark:bg-white/[0.05] outline-none focus:ring-2 focus:ring-[#007AFF]/40"
                />
                <button
                  type="button"
                  disabled={sending || !newAddress.trim() || !newBody.trim()}
                  onClick={() => void handleSendNew()}
                  className="inline-flex items-center gap-1.5 px-4 py-2 rounded-xl text-[13px] font-medium bg-[#34C759] dark:bg-[#30D158] text-white disabled:opacity-40 cursor-pointer"
                >
                  <Send className="w-3.5 h-3.5" />
                  Send
                </button>
              </div>
            </div>
          )}

          <div
            className="flex-1 min-h-0 rounded-3xl hairline-border overflow-hidden grid grid-cols-[290px_1fr]"
            style={{ backgroundColor: "var(--continuum-card)" }}
          >
            {/* Left Thread List */}
            <aside className="flex flex-col min-h-0 hairline-border-r">
              <div className="p-3 hairline-border-b">
                <div className="flex items-center gap-2 px-3 py-1.5 rounded-xl bg-black/[0.04] dark:bg-white/[0.06]">
                  <Search className="w-3.5 h-3.5 text-[var(--continuum-text-secondary)]" />
                  <input
                    type="text"
                    value={search}
                    onChange={(e) => setSearch(e.target.value)}
                    placeholder="Search conversations"
                    className="w-full bg-transparent text-[13px] outline-none"
                  />
                </div>
              </div>
              <div className="flex-1 overflow-y-auto p-2 flex flex-col gap-1">
                {filteredThreads.length === 0 ? (
                  <p className="text-[12px] text-[var(--continuum-text-secondary)] text-center py-8 px-4">
                    No SMS conversations loaded yet.
                  </p>
                ) : (
                  filteredThreads.map((t) => {
                    const selected = t.threadId === activeThreadId;
                    return (
                      <button
                        key={t.threadId}
                        type="button"
                        onClick={() => handleSelectThread(t.threadId)}
                        className={`w-full text-left px-3 py-2.5 rounded-2xl transition cursor-pointer ${
                          selected
                            ? "bg-[#007AFF]/14 dark:bg-[#0A84FF]/25"
                            : "hover:bg-black/[0.03] dark:hover:bg-white/[0.04]"
                        }`}
                      >
                        <div className="flex items-center justify-between gap-2">
                          <span className="text-[13px] font-semibold truncate">
                            {t.contactName || t.address}
                          </span>
                          <span className="text-[10px] text-[var(--continuum-text-secondary)] tabular-nums shrink-0">
                            {formatThreadTime(t.timestamp)}
                          </span>
                        </div>
                        <div className="flex items-center justify-between gap-2 mt-0.5">
                          <p className="text-[12px] text-[var(--continuum-text-secondary)] truncate">
                            {t.snippet}
                          </p>
                          {t.unreadCount > 0 && (
                            <span className="px-1.5 py-0.5 text-[10px] font-semibold rounded-full bg-[#34C759] dark:bg-[#30D158] text-white tabular-nums shrink-0">
                              {t.unreadCount}
                            </span>
                          )}
                        </div>
                      </button>
                    );
                  })
                )}
              </div>
            </aside>

            {/* Right Conversation Pane */}
            <section className="flex flex-col min-h-0">
              {activeThread ? (
                <>
                  <div className="px-5 py-3.5 hairline-border-b flex items-center justify-between">
                    <div>
                      <h3 className="text-[15px] font-semibold">
                        {activeThread.contactName || activeThread.address}
                      </h3>
                      <p className="text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
                        {activeThread.address}
                      </p>
                    </div>
                    {lastSendResult && (
                      <span
                        className={`text-[11px] inline-flex items-center gap-1 ${
                          lastSendResult.ok
                            ? "text-[#34C759] dark:text-[#30D158]"
                            : "text-[#FF3B30]"
                        }`}
                      >
                        {lastSendResult.ok ? (
                          <>
                            <Check className="w-3 h-3" /> Sent
                          </>
                        ) : (
                          lastSendResult.error || "Send failed"
                        )}
                      </span>
                    )}
                  </div>

                  <div className="flex-1 overflow-y-auto px-5 py-4 flex flex-col gap-2.5">
                    {activeMessages.length === 0 ? (
                      <p className="text-[13px] text-[var(--continuum-text-secondary)] text-center my-auto">
                        Loading messages…
                      </p>
                    ) : (
                      activeMessages.map((msg) => {
                        const outgoing = msg.direction === "outgoing";
                        return (
                          <div
                            key={msg.id}
                            className={`flex ${outgoing ? "justify-end" : "justify-start"}`}
                          >
                            <div
                              className={`max-w-[75%] px-3.5 py-2 rounded-2xl text-[13px] leading-relaxed ${
                                outgoing
                                  ? "bg-[#34C759] dark:bg-[#30D158] text-white rounded-br-md"
                                  : "bg-[#E9E9EB] dark:bg-[#3A3A3C] text-[var(--continuum-text)] rounded-bl-md"
                              }`}
                            >
                              <p className="whitespace-pre-wrap break-words">{msg.body}</p>
                              <div
                                className={`text-[10px] mt-1 tabular-nums ${
                                  outgoing
                                    ? "text-white/80 text-right"
                                    : "text-[var(--continuum-text-secondary)]"
                                }`}
                              >
                                {formatThreadTime(msg.timestamp)}
                              </div>
                            </div>
                          </div>
                        );
                      })
                    )}
                    <div ref={bottomRef} />
                  </div>

                  <div className="p-3.5 hairline-border-t flex items-center gap-2">
                    <input
                      type="text"
                      value={draft}
                      onChange={(e) => setDraft(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === "Enter" && !e.shiftKey) {
                          e.preventDefault();
                          void handleSendReply();
                        }
                      }}
                      placeholder={`Text ${activeThread.contactName || activeThread.address}…`}
                      className="flex-1 px-4 py-2.5 rounded-2xl text-[13px] hairline-border bg-black/[0.03] dark:bg-white/[0.05] outline-none focus:ring-2 focus:ring-[#34C759]/40"
                    />
                    <button
                      type="button"
                      disabled={sending || !draft.trim()}
                      onClick={() => void handleSendReply()}
                      className="inline-flex items-center justify-center w-10 h-10 rounded-full bg-[#34C759] dark:bg-[#30D158] text-white disabled:opacity-40 transition cursor-pointer"
                    >
                      <Send className="w-4 h-4" />
                    </button>
                  </div>
                </>
              ) : (
                <div className="m-auto text-[13px] text-[var(--continuum-text-secondary)]">
                  Select a conversation or start a new SMS.
                </div>
              )}
            </section>
          </div>
        </>
      )}
    </div>
  );
}
