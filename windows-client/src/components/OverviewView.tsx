import { useEffect, useState } from "react";
import { motion } from "framer-motion";
import {
  ArrowUpRight,
  CheckCircle2,
  Clipboard,
  ClipboardCopy,
  Copy,
  Image as ImageIcon,
  Link2,
  RefreshCw,
  Send,
  ShieldCheck,
  Smartphone,
  Wifi,
} from "lucide-react";
import type {
  ActivityItem,
  ClipboardPayload,
  ConnectedDeviceStatus,
  NavSection,
  PairingCodeInfo,
} from "../types/continuum";
import { formatRelativeTime } from "../lib/tauriBridge";

interface OverviewViewProps {
  pcName: string;
  connectedDevice: ConnectedDeviceStatus | null;
  pairing: PairingCodeInfo;
  mdnsActive: boolean;
  lastClipboard: ClipboardPayload | null;
  activities: ActivityItem[];
  onRefreshPin: () => Promise<void>;
  onPushClipboard: () => Promise<void>;
  onPullClipboard: () => Promise<void>;
  onSendUrl: (url: string) => Promise<void>;
  onNavigate: (section: NavSection) => void;
}

export function OverviewView({
  pcName,
  connectedDevice,
  pairing,
  mdnsActive,
  lastClipboard,
  activities,
  onRefreshPin,
  onPushClipboard,
  onPullClipboard,
  onSendUrl,
  onNavigate,
}: OverviewViewProps) {
  const [urlInput, setUrlInput] = useState("");
  const [refreshingPin, setRefreshingPin] = useState(false);
  const [urlFeedback, setUrlFeedback] = useState<{ ok: boolean; msg: string } | null>(null);
  const [clipFeedback, setClipFeedback] = useState<string | null>(null);
  const [copiedPin, setCopiedPin] = useState(false);
  const [secondsLeft, setSecondsLeft] = useState(300);

  useEffect(() => {
    const update = () => {
      const ms = new Date(pairing.expiresAt).getTime() - Date.now();
      setSecondsLeft(Math.max(0, Math.floor(ms / 1000)));
    };
    update();
    const id = window.setInterval(update, 1000);
    return () => window.clearInterval(id);
  }, [pairing.expiresAt]);

  const handleRefresh = async () => {
    setRefreshingPin(true);
    try {
      await onRefreshPin();
    } finally {
      setRefreshingPin(false);
    }
  };

  const handleCopyPin = async () => {
    try {
      await navigator.clipboard.writeText(pairing.pin);
      setCopiedPin(true);
      setTimeout(() => setCopiedPin(false), 1800);
    } catch {
      /* ignore */
    }
  };

  const handlePushClip = async () => {
    try {
      await onPushClipboard();
      setClipFeedback("Clipboard synced");
      setTimeout(() => setClipFeedback(null), 2200);
    } catch (e) {
      setClipFeedback(String(e));
      setTimeout(() => setClipFeedback(null), 3200);
    }
  };

  const handleUrlSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!urlInput.trim()) return;
    try {
      const normalized = /^https?:\/\//i.test(urlInput.trim())
        ? urlInput.trim()
        : `https://${urlInput.trim()}`;
      await onSendUrl(normalized);
      setUrlInput("");
      setUrlFeedback({ ok: true, msg: "Link handed off to iPhone" });
    } catch (err) {
      setUrlFeedback({ ok: false, msg: String(err) });
    }
    setTimeout(() => setUrlFeedback(null), 3000);
  };

  const formattedPin = `${pairing.pin.slice(0, 3)} ${pairing.pin.slice(3)}`;
  const mins = Math.floor(secondsLeft / 60);
  const secs = String(secondsLeft % 60).padStart(2, "0");

  return (
    <div className="space-y-6">
      <header className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h2 className="font-display text-[30px] font-bold tracking-tight text-[var(--continuum-text)]">
            Overview
          </h2>
          <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
            {pcName} · Local-first bridge with zero cloud accounts
          </p>
        </div>
        <div className="inline-flex items-center gap-2 px-3 py-1.5 rounded-full hairline-border text-[12px] font-medium bg-[var(--continuum-card)]">
          <ShieldCheck className="w-3.5 h-3.5 text-[#34C759] dark:text-[#30D158]" />
          <span>{mdnsActive ? "Bonjour active on LAN" : "Manual LAN pairing ready"}</span>
        </div>
      </header>

      {/* Pairing / Connected Hero Card */}
      <section className="apple-card rounded-3xl p-6">
        {connectedDevice ? (
          <div className="flex flex-col md:flex-row md:items-center justify-between gap-6">
            <div className="flex items-center gap-4">
              <div className="relative flex h-16 w-16 items-center justify-center rounded-2xl bg-[#34C759]/12 dark:bg-[#30D158]/16 text-[#34C759] dark:text-[#30D158]">
                <Smartphone className="w-8 h-8" strokeWidth={1.7} />
                <span className="absolute -bottom-1 -right-1 flex h-4 w-4 items-center justify-center rounded-full bg-[#34C759] dark:bg-[#30D158] ring-2 ring-white dark:ring-[#2C2C2E]">
                  <CheckCircle2 className="w-3 h-3 text-white" strokeWidth={2.5} />
                </span>
              </div>
              <div>
                <div className="text-[19px] font-semibold tracking-tight">
                  {connectedDevice.deviceName}
                </div>
                <div className="text-[13px] text-[var(--continuum-text-secondary)] mt-0.5 tabular-nums">
                  iOS {connectedDevice.iosVersion} · {connectedDevice.peerIp}
                  {connectedDevice.rttMs != null ? ` · ${connectedDevice.rttMs} ms RTT` : ""}
                </div>
                <div className="flex flex-wrap items-center gap-2 mt-2">
                  <span className="px-2.5 py-0.5 rounded-full text-[11px] font-medium bg-[#34C759]/12 dark:bg-[#30D158]/20 text-[#248A3D] dark:text-[#30D158]">
                    Connected over Wi-Fi
                  </span>
                  <span
                    className={`px-2.5 py-0.5 rounded-full text-[11px] font-medium ${
                      connectedDevice.mediaServerActive
                        ? "bg-[#007AFF]/12 dark:bg-[#0A84FF]/20 text-[#007AFF] dark:text-[#0A84FF]"
                        : "bg-[var(--continuum-surface-muted)] text-[var(--continuum-text-secondary)]"
                    }`}
                  >
                    {connectedDevice.mediaServerActive
                      ? "Photo Library live"
                      : "Open iOS app for Photos"}
                  </span>
                </div>
              </div>
            </div>

            <div className="flex flex-wrap items-center gap-2.5">
              <button
                type="button"
                onClick={() => onNavigate("photos")}
                className="px-4 py-2 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white hover:opacity-92 active:scale-[0.98] transition cursor-pointer"
              >
                Browse Photos
              </button>
              <button
                type="button"
                onClick={() => onNavigate("transfers")}
                className="px-4 py-2 rounded-xl text-[13px] font-medium hairline-border bg-[var(--continuum-surface-muted)] hover:opacity-85 active:scale-[0.98] transition cursor-pointer"
              >
                Send Files
              </button>
            </div>
          </div>
        ) : (
          <div className="grid grid-cols-1 md:grid-cols-[auto_1fr] gap-8 items-center">
            <div className="flex flex-col items-center">
              <div
                className="w-[184px] h-[184px] p-3 rounded-2xl bg-white shadow-inner hairline-border flex items-center justify-center [&>svg]:w-full [&>svg]:h-full"
                dangerouslySetInnerHTML={{ __html: pairing.qrSvg }}
                aria-label="Continuum pairing QR code"
              />
              <span className="text-[11px] text-[var(--continuum-text-secondary)] mt-2.5 tabular-nums">
                Scan in Continuum iOS app
              </span>
            </div>

            <div className="space-y-4">
              <div>
                <h3 className="font-display text-[20px] font-semibold tracking-tight">
                  Pair your iPhone
                </h3>
                <p className="text-[13px] text-[var(--continuum-text-secondary)] mt-1 max-w-lg leading-relaxed">
                  Keep both devices on the same Wi-Fi network. Open <strong>Continuum</strong> on your iPhone to auto-discover <span className="font-medium text-[var(--continuum-text)]">{pcName}</span> via Bonjour, then scan the QR code or enter the 6-digit PIN.
                </p>
              </div>

              <div className="flex flex-wrap items-center gap-3">
                <button
                  type="button"
                  onClick={handleCopyPin}
                  className="group flex items-center gap-3 px-4 py-2.5 rounded-2xl hairline-border bg-[var(--continuum-surface-muted)] hover:opacity-90 transition cursor-pointer"
                  title="Copy pairing PIN"
                >
                  <span className="font-display text-[26px] font-semibold tracking-[0.16em] tabular-nums text-[var(--continuum-text)]">
                    {formattedPin}
                  </span>
                  <Copy className="w-4 h-4 text-[var(--continuum-text-secondary)] group-hover:text-[#007AFF] transition-colors" />
                </button>
                <button
                  type="button"
                  onClick={handleRefresh}
                  disabled={refreshingPin}
                  className="inline-flex items-center gap-1.5 px-3.5 py-2.5 rounded-xl text-[13px] font-medium hairline-border bg-[var(--continuum-card)] hover:bg-[var(--continuum-surface-muted)] transition cursor-pointer disabled:opacity-50"
                >
                  <RefreshCw className={`w-3.5 h-3.5 ${refreshingPin ? "animate-spin" : ""}`} />
                  New PIN
                </button>
                <span className="text-[12px] text-[var(--continuum-text-secondary)] tabular-nums">
                  {copiedPin ? "Copied!" : `Expires in ${mins}:${secs}`}
                </span>
              </div>

              <div className="flex flex-wrap items-center gap-2 pt-1 text-[12px] text-[var(--continuum-text-secondary)]">
                <Wifi className="w-3.5 h-3.5 text-[#007AFF] dark:text-[#0A84FF]" />
                {pairing.hostIps.map((ip) => (
                  <code
                    key={ip}
                    className="px-2 py-0.5 rounded-md bg-[var(--continuum-surface-muted)] tabular-nums text-[var(--continuum-text)]"
                  >
                    {ip}:{pairing.port}
                  </code>
                ))}
              </div>
            </div>
          </div>
        )}
      </section>

      {/* Two-column Continuity Utilities */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-5">
        {/* Universal Clipboard Card */}
        <section className="apple-card rounded-3xl p-5 flex flex-col justify-between gap-4">
          <div>
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2.5">
                <div className="w-8 h-8 rounded-xl bg-[#007AFF]/10 dark:bg-[#0A84FF]/18 flex items-center justify-center text-[#007AFF] dark:text-[#0A84FF]">
                  <Clipboard className="w-4 h-4" />
                </div>
                <div>
                  <h3 className="text-[15px] font-semibold">Universal Clipboard</h3>
                  <p className="text-[11px] text-[var(--continuum-text-secondary)]">
                    Text &amp; full-res PNG sync
                  </p>
                </div>
              </div>
              {clipFeedback && (
                <motion.span
                  initial={{ opacity: 0, y: 4 }}
                  animate={{ opacity: 1, y: 0 }}
                  className="text-[11px] font-medium text-[#34C759] dark:text-[#30D158]"
                >
                  {clipFeedback}
                </motion.span>
              )}
            </div>

            <div className="mt-4 rounded-2xl p-3.5 hairline-border bg-[var(--continuum-surface-muted)] min-h-[78px] flex items-center">
              {lastClipboard ? (
                lastClipboard.kind === "image" && lastClipboard.imageBase64 ? (
                  <div className="flex items-center gap-3">
                    <img
                      src={`data:${lastClipboard.mimeType || "image/png"};base64,${lastClipboard.imageBase64}`}
                      alt="Synced clipboard preview"
                      className="w-14 h-14 object-cover rounded-xl hairline-border"
                    />
                    <div className="text-[12px]">
                      <div className="font-medium inline-flex items-center gap-1">
                        <ImageIcon className="w-3.5 h-3.5" /> PNG Image
                      </div>
                      <div className="text-[var(--continuum-text-secondary)] mt-0.5">
                        From {lastClipboard.sourceDevice || "Device"}
                      </div>
                    </div>
                  </div>
                ) : (
                  <div className="w-full">
                    <p className="text-[13px] line-clamp-2 break-words text-[var(--continuum-text)]">
                      {lastClipboard.text}
                    </p>
                    <p className="text-[11px] text-[var(--continuum-text-secondary)] mt-1">
                      From {lastClipboard.sourceDevice || "Device"}
                    </p>
                  </div>
                )
              ) : (
                <p className="text-[12px] text-[var(--continuum-text-secondary)]">
                  Copy text or an image on either device to sync instantly across Wi-Fi.
                </p>
              )}
            </div>
          </div>

          <div className="flex items-center gap-2.5">
            <button
              type="button"
              onClick={handlePushClip}
              className="flex-1 inline-flex items-center justify-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white hover:opacity-92 active:scale-[0.98] transition cursor-pointer"
            >
              <Send className="w-3.5 h-3.5" />
              Send PC Clipboard
            </button>
            <button
              type="button"
              onClick={() => void onPullClipboard()}
              className="inline-flex items-center justify-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium hairline-border bg-[var(--continuum-surface-muted)] hover:opacity-85 active:scale-[0.98] transition cursor-pointer"
            >
              <ClipboardCopy className="w-3.5 h-3.5" />
              Apply Last
            </button>
          </div>
        </section>

        {/* URL Handoff Card */}
        <section className="apple-card rounded-3xl p-5 flex flex-col justify-between gap-4">
          <div>
            <div className="flex items-center gap-2.5">
              <div className="w-8 h-8 rounded-xl bg-[#34C759]/12 dark:bg-[#30D158]/18 flex items-center justify-center text-[#34C759] dark:text-[#30D158]">
                <Link2 className="w-4 h-4" />
              </div>
              <div>
                <h3 className="text-[15px] font-semibold">URL Handoff</h3>
                <p className="text-[11px] text-[var(--continuum-text-secondary)]">
                  Works with Apple Shortcuts &amp; Share Sheet
                </p>
              </div>
            </div>
            <p className="text-[12px] text-[var(--continuum-text-secondary)] mt-4 leading-relaxed">
              Send any <code className="px-1 py-0.5 rounded bg-[var(--continuum-surface-muted)]">http://</code> or <code className="px-1 py-0.5 rounded bg-[var(--continuum-surface-muted)]">https://</code> link to open immediately on your iPhone, or trigger <strong>Open URL on Windows</strong> from iOS Shortcuts.
            </p>
          </div>

          <form onSubmit={handleUrlSubmit} className="space-y-2">
            <div className="flex items-center gap-2">
              <input
                type="text"
                value={urlInput}
                onChange={(e) => setUrlInput(e.target.value)}
                placeholder="https://apple.com"
                className="flex-1 px-3.5 py-2 rounded-xl text-[13px] hairline-border bg-[var(--continuum-surface-muted)] text-[var(--continuum-text)] placeholder:text-[var(--continuum-text-secondary)]/70 focus:outline-none focus:ring-2 focus:ring-[#007AFF]/40"
              />
              <button
                type="submit"
                className="inline-flex items-center gap-1.5 px-4 py-2 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white hover:opacity-92 active:scale-[0.98] transition cursor-pointer"
              >
                Open
                <ArrowUpRight className="w-3.5 h-3.5" />
              </button>
            </div>
            {urlFeedback && (
              <p
                className={`text-[11px] font-medium ${
                  urlFeedback.ok
                    ? "text-[#34C759] dark:text-[#30D158]"
                    : "text-[#FF3B30] dark:text-[#FF453A]"
                }`}
              >
                {urlFeedback.msg}
              </p>
            )}
          </form>
        </section>
      </div>

      {/* Recent Activity */}
      <section className="apple-card rounded-3xl overflow-hidden">
        <div className="px-5 py-3.5 hairline-border-b flex items-center justify-between">
          <h3 className="text-[14px] font-semibold">Recent Activity</h3>
          <span className="text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
            {activities.length} events
          </span>
        </div>
        {activities.length === 0 ? (
          <div className="px-5 py-8 text-center text-[13px] text-[var(--continuum-text-secondary)]">
            No activity yet. Pair your iPhone to start syncing over Wi-Fi.
          </div>
        ) : (
          <ul className="divide-y divide-[var(--continuum-border)] max-h-[260px] overflow-y-auto">
            {activities.slice(0, 12).map((act) => (
              <li key={act.id} className="px-5 py-3 flex items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[13px] font-medium text-[var(--continuum-text)] truncate">
                    {act.title}
                  </div>
                  <div className="text-[12px] text-[var(--continuum-text-secondary)] truncate">
                    {act.detail}
                  </div>
                </div>
                <span className="text-[11px] text-[var(--continuum-text-secondary)] shrink-0 tabular-nums">
                  {formatRelativeTime(act.timestamp)}
                </span>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}
