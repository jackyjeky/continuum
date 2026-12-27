import { useEffect, useRef, useState } from "react";
import {
  Check,
  CheckCheck,
  Copy,
  FileText,
  FolderOpen,
  MessageSquare,
  Paperclip,
  Send,
  Trash2,
} from "lucide-react";
import type { ChatMessage, ConnectedDeviceStatus } from "../types/continuum";
import { continuumApi, formatBytes } from "../lib/tauriBridge";

interface ChatViewProps {
  messages: ChatMessage[];
  connectedDevice: ConnectedDeviceStatus | null;
  isDragOver: boolean;
  onSend: (text: string, attachmentPaths?: string[]) => Promise<void>;
  onClear: () => Promise<void>;
}

const URL_REGEX = /(https?:\/\/[^\s]+)/g;

function LinkifiedText({ text, isOutgoing }: { text: string; isOutgoing: boolean }) {
  const parts = text.split(URL_REGEX);
  return (
    <span className="whitespace-pre-wrap break-words">
      {parts.map((part, idx) => {
        if (/^https?:\/\//i.test(part)) {
          return (
            <a
              key={idx}
              href={part}
              target="_blank"
              rel="noreferrer"
              className={`underline underline-offset-2 ${
                isOutgoing ? "text-white font-medium" : "text-[#007AFF] dark:text-[#0A84FF]"
              }`}
            >
              {part}
            </a>
          );
        }
        return <span key={idx}>{part}</span>;
      })}
    </span>
  );
}

export function ChatView({
  messages,
  connectedDevice,
  isDragOver,
  onSend,
  onClear,
}: ChatViewProps) {
  const [draft, setDraft] = useState("");
  const [sending, setSending] = useState(false);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const bottomRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: "smooth" });
  }, [messages.length]);

  const handleSubmit = async () => {
    const trimmed = draft.trim();
    if (!trimmed || sending) return;
    setSending(true);
    try {
      await onSend(trimmed, []);
      setDraft("");
    } finally {
      setSending(false);
    }
  };

  const handleAttach = async () => {
    const paths = await continuumApi.pickChatAttachments();
    if (!paths.length) return;
    setSending(true);
    try {
      await onSend(draft.trim(), paths);
      setDraft("");
    } finally {
      setSending(false);
    }
  };

  const handleCopy = async (id: string, text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedId(id);
      setTimeout(() => setCopiedId(null), 1600);
    } catch {
      /* ignore clipboard denial */
    }
  };

  const deviceLabel = connectedDevice
    ? `${connectedDevice.deviceName} · ${connectedDevice.platform === "android" ? "Android" : "iOS"}`
    : "Offline Scratchpad · Syncs on reconnect";

  return (
    <div className="flex flex-col h-[calc(100vh-56px)] max-h-[860px] gap-4">
      <header className="flex items-end justify-between gap-4 shrink-0">
        <div>
          <h2 className="font-display text-[30px] font-bold tracking-tight">Messages</h2>
          <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
            Quick Chat &amp; Notes · {deviceLabel}
          </p>
        </div>
        {messages.length > 0 && (
          <button
            type="button"
            onClick={() => void onClear()}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-[12px] font-medium hairline-border bg-[var(--continuum-card)] hover:bg-[#FF3B30]/10 hover:text-[#FF3B30] transition cursor-pointer"
          >
            <Trash2 className="w-3.5 h-3.5" />
            Clear
          </button>
        )}
      </header>

      {/* iMessage-style Bubble Thread */}
      <section
        className={`apple-card rounded-3xl flex-1 flex flex-col overflow-hidden transition-colors ${
          isDragOver ? "ring-2 ring-[#007AFF] bg-[#007AFF]/5" : ""
        }`}
      >
        <div className="flex-1 overflow-y-auto px-5 py-4 space-y-3">
          {messages.length === 0 ? (
            <div className="h-full flex flex-col items-center justify-center text-center px-6 py-12 text-[var(--continuum-text-secondary)]">
              <div className="w-14 h-14 rounded-2xl bg-[#007AFF]/10 dark:bg-[#0A84FF]/18 flex items-center justify-center text-[#007AFF] dark:text-[#0A84FF] mb-3">
                <MessageSquare className="w-7 h-7" strokeWidth={1.7} />
              </div>
              <h3 className="text-[16px] font-semibold text-[var(--continuum-text)]">
                Local Quick Chat
              </h3>
              <p className="text-[13px] mt-1 max-w-sm leading-relaxed">
                Send snippets, clickable links, photos, or files straight between Windows, iPhone, and Android over Wi-Fi. Drop any file here to attach it.
              </p>
            </div>
          ) : (
            messages.map((msg) => {
              const isOutgoing = msg.sender === "pc";
              const att = msg.attachment;
              const timeStr = new Date(msg.timestamp).toLocaleTimeString([], {
                hour: "2-digit",
                minute: "2-digit",
              });

              return (
                <div
                  key={msg.id}
                  className={`flex flex-col ${isOutgoing ? "items-end" : "items-start"}`}
                >
                  <div
                    className={`group relative max-w-[74%] rounded-[20px] px-4 py-2.5 text-[14px] leading-relaxed shadow-sm ${
                      isOutgoing
                        ? "bg-[#007AFF] dark:bg-[#0A84FF] text-white rounded-br-[6px]"
                        : "bg-[var(--continuum-surface-muted)] text-[var(--continuum-text)] hairline-border rounded-bl-[6px]"
                    }`}
                  >
                    {att && (
                      <div className={msg.text ? "mb-2" : ""}>
                        {att.thumbnailBase64 ? (
                          <img
                            src={`data:image/jpeg;base64,${att.thumbnailBase64}`}
                            alt={att.fileName}
                            className="rounded-xl max-h-[220px] w-auto object-cover mb-1.5 border border-white/15"
                          />
                        ) : null}
                        <div
                          className={`flex items-center gap-2.5 px-3 py-2 rounded-xl ${
                            isOutgoing
                              ? "bg-white/16 text-white"
                              : "bg-[var(--continuum-card)] hairline-border"
                          }`}
                        >
                          <FileText className="w-4 h-4 shrink-0 opacity-85" />
                          <div className="min-w-0 flex-1">
                            <div className="text-[12px] font-medium truncate">{att.fileName}</div>
                            <div className="text-[10px] opacity-75 tabular-nums">
                              {formatBytes(att.sizeBytes)}
                            </div>
                          </div>
                          {att.localPath && (
                            <button
                              type="button"
                              onClick={() => void continuumApi.revealInFolder(att.localPath!)}
                              className="p-1 rounded-lg hover:bg-black/15 cursor-pointer"
                              title="Show in folder"
                            >
                              <FolderOpen className="w-3.5 h-3.5" />
                            </button>
                          )}
                        </div>
                      </div>
                    )}

                    {msg.text && <LinkifiedText text={msg.text} isOutgoing={isOutgoing} />}
                  </div>

                  <div className="flex items-center gap-2 mt-1 px-1 text-[10px] text-[var(--continuum-text-secondary)] tabular-nums">
                    <span>{isOutgoing ? "PC" : msg.senderName}</span>
                    <span>·</span>
                    <span>{timeStr}</span>
                    {isOutgoing &&
                      (msg.delivered ? (
                        <CheckCheck className="w-3 h-3 text-[#007AFF] dark:text-[#0A84FF]" />
                      ) : (
                        <Check className="w-3 h-3 opacity-60" />
                      ))}
                    {msg.text && (
                      <button
                        type="button"
                        onClick={() => void handleCopy(msg.id, msg.text)}
                        className="inline-flex items-center gap-0.5 hover:text-[#007AFF] transition cursor-pointer"
                        title="Copy text"
                      >
                        <Copy className="w-2.5 h-2.5" />
                        {copiedId === msg.id ? "Copied" : "Copy"}
                      </button>
                    )}
                  </div>
                </div>
              );
            })
          )}
          <div ref={bottomRef} />
        </div>

        {/* Composer */}
        <div className="p-3.5 hairline-border-t bg-[var(--continuum-card)]/90 backdrop-blur-xl flex items-end gap-2">
          <button
            type="button"
            onClick={() => void handleAttach()}
            disabled={sending}
            className="p-2.5 rounded-xl hairline-border bg-[var(--continuum-surface-muted)] hover:bg-[#007AFF]/12 hover:text-[#007AFF] transition cursor-pointer disabled:opacity-50"
            title="Attach image or file"
          >
            <Paperclip className="w-4 h-4" />
          </button>

          <textarea
            rows={1}
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && !e.shiftKey) {
                e.preventDefault();
                void handleSubmit();
              }
            }}
            placeholder={
              isDragOver
                ? "Release to attach file…"
                : "Message or drop a file (Enter to send)…"
            }
            className="flex-1 resize-none max-h-28 px-3.5 py-2.5 rounded-2xl text-[13px] hairline-border bg-[var(--continuum-surface-muted)] text-[var(--continuum-text)] placeholder:text-[var(--continuum-text-secondary)]/70 focus:outline-none focus:ring-2 focus:ring-[#007AFF]/40"
          />

          <button
            type="button"
            onClick={() => void handleSubmit()}
            disabled={!draft.trim() || sending}
            className="p-2.5 rounded-full bg-[#007AFF] dark:bg-[#0A84FF] text-white hover:opacity-92 active:scale-95 transition cursor-pointer disabled:opacity-40"
            title="Send message"
          >
            <Send className="w-4 h-4" />
          </button>
        </div>
      </section>
    </div>
  );
}
