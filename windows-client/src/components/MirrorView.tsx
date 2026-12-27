import { type PointerEvent, type WheelEvent, useRef, useState } from "react";
import {
  ArrowLeft,
  Bell,
  Circle,
  Delete,
  CornerDownLeft,
  Hand,
  Home,
  Keyboard,
  Lock,
  Play,
  SlidersHorizontal,
  Smartphone,
  Square,
} from "lucide-react";
import type { ConnectedDeviceStatus, MirrorState } from "../types/continuum";

interface MirrorViewProps {
  connectedDevice: ConnectedDeviceStatus | null;
  mirrorState: MirrorState;
  serverPort: number;
  localProxyToken: string;
  onStart: (opts: { maxWidth: number; fps: number; quality: number }) => Promise<void>;
  onStop: () => Promise<void>;
  onTouch: (params: {
    action: "tap" | "longPress" | "swipe";
    x: number;
    y: number;
    endX?: number;
    endY?: number;
    durationMs?: number;
  }) => Promise<void>;
  onKey: (action: string) => Promise<void>;
  onText: (text: string) => Promise<void>;
}

const PRESETS = [
  { id: "smooth", label: "480p · 15fps", maxWidth: 480, fps: 15, quality: 58 },
  { id: "balanced", label: "540p · 15fps", maxWidth: 540, fps: 15, quality: 65 },
  { id: "crisp", label: "720p · 12fps", maxWidth: 720, fps: 12, quality: 72 },
];

export function MirrorView({
  connectedDevice,
  mirrorState,
  serverPort,
  localProxyToken,
  onStart,
  onStop,
  onTouch,
  onKey,
  onText,
}: MirrorViewProps) {
  const [presetId, setPresetId] = useState("balanced");
  const [streamNonce, setStreamNonce] = useState(1);
  const [typeText, setTypeText] = useState("");
  const [captureKeys, setCaptureKeys] = useState(false);
  const [ripple, setRipple] = useState<{ x: number; y: number; id: number } | null>(null);
  const dragRef = useRef<{ x: number; y: number; t: number } | null>(null);
  const imgRef = useRef<HTMLImageElement | null>(null);

  const isAndroid = connectedDevice?.platform === "android";
  const isStandardEdition = isAndroid && connectedDevice?.capabilities?.edition === "standard";
  const preset = PRESETS.find((p) => p.id === presetId) ?? PRESETS[1];
  const streamUrl = `http://127.0.0.1:${serverPort}/api/v1/mirror/stream?token=${encodeURIComponent(
    localProxyToken
  )}&n=${streamNonce}`;

  const toNormalized = (e: PointerEvent<HTMLImageElement> | WheelEvent<HTMLImageElement>) => {
    const el = imgRef.current;
    if (!el) return { x: 0.5, y: 0.5 };
    const rect = el.getBoundingClientRect();
    const x = Math.min(1, Math.max(0, (e.clientX - rect.left) / Math.max(1, rect.width)));
    const y = Math.min(1, Math.max(0, (e.clientY - rect.top) / Math.max(1, rect.height)));
    return { x, y };
  };

  const showRipple = (x: number, y: number) => {
    const id = Date.now();
    setRipple({ x, y, id });
    setTimeout(() => setRipple((cur) => (cur?.id === id ? null : cur)), 320);
  };

  const handlePointerDown = (e: PointerEvent<HTMLImageElement>) => {
    e.currentTarget.setPointerCapture(e.pointerId);
    const pt = toNormalized(e);
    dragRef.current = { x: pt.x, y: pt.y, t: Date.now() };
    showRipple(pt.x, pt.y);
  };

  const handlePointerUp = (e: PointerEvent<HTMLImageElement>) => {
    const start = dragRef.current;
    dragRef.current = null;
    if (!start) return;
    const end = toNormalized(e);
    const dist = Math.hypot(end.x - start.x, end.y - start.y);
    const elapsed = Date.now() - start.t;

    if (dist > 0.03) {
      void onTouch({
        action: "swipe",
        x: start.x,
        y: start.y,
        endX: end.x,
        endY: end.y,
        durationMs: Math.min(600, Math.max(120, elapsed)),
      });
    } else if (elapsed > 480) {
      void onTouch({ action: "longPress", x: start.x, y: start.y, durationMs: 600 });
    } else {
      void onTouch({ action: "tap", x: start.x, y: start.y });
    }
  };

  const handleWheel = (e: WheelEvent<HTMLImageElement>) => {
    if (!mirrorState.active) return;
    const pt = toNormalized(e);
    const dy = e.deltaY > 0 ? -0.18 : 0.18;
    const endY = Math.min(0.95, Math.max(0.05, pt.y + dy));
    void onTouch({
      action: "swipe",
      x: pt.x,
      y: pt.y,
      endX: pt.x,
      endY,
      durationMs: 180,
    });
  };

  const handleStart = async () => {
    setStreamNonce((n) => n + 1);
    await onStart({
      maxWidth: preset.maxWidth,
      fps: preset.fps,
      quality: preset.quality,
    });
  };

  const handleSendText = async () => {
    if (!typeText) return;
    await onText(typeText);
    setTypeText("");
  };

  return (
    <div
      className="flex flex-col gap-5 outline-none"
      tabIndex={0}
      onKeyDown={(e) => {
        if (!captureKeys || !mirrorState.active) return;
        if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) return;
        if (e.key === "Backspace") {
          e.preventDefault();
          void onKey("backspace");
        } else if (e.key === "Enter") {
          e.preventDefault();
          void onKey("enter");
        } else if (e.key === "Escape") {
          e.preventDefault();
          void onKey("back");
        } else if (e.key.length === 1 && !e.ctrlKey && !e.metaKey) {
          e.preventDefault();
          void onText(e.key);
        }
      }}
    >
      <header className="flex items-end justify-between gap-4">
        <div>
          <h2 className="font-display text-[30px] font-bold tracking-tight">Mirror</h2>
          <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
            Live Android screen streaming with Accessibility click, drag &amp; keyboard control
          </p>
        </div>

        <div className="flex items-center gap-2">
          <select
            value={presetId}
            onChange={(e) => setPresetId(e.target.value)}
            disabled={mirrorState.active}
            className="px-3 py-2 rounded-xl text-[12px] font-medium hairline-border bg-[var(--continuum-card)] outline-none"
          >
            {PRESETS.map((p) => (
              <option key={p.id} value={p.id}>
                {p.label}
              </option>
            ))}
          </select>

          {mirrorState.active ? (
            <button
              type="button"
              onClick={() => void onStop()}
              className="inline-flex items-center gap-1.5 px-4 py-2 rounded-xl text-[13px] font-medium bg-[#FF3B30] text-white transition cursor-pointer"
            >
              <Square className="w-3.5 h-3.5 fill-current" />
              Stop Mirror
            </button>
          ) : (
            <button
              type="button"
              disabled={!isAndroid || isStandardEdition}
              onClick={() => void handleStart()}
              className="inline-flex items-center gap-1.5 px-4 py-2 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white disabled:opacity-45 transition cursor-pointer"
            >
              <Play className="w-3.5 h-3.5 fill-current" />
              Start Mirror
            </button>
          )}
        </div>
      </header>

      {!connectedDevice ? (
        <div
          className="rounded-3xl p-10 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <Smartphone className="w-7 h-7 text-[#007AFF] dark:text-[#0A84FF] mb-1" />
          <h3 className="text-[16px] font-semibold">No Android device connected</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-md">
            Pair your Android phone to start MediaProjection screen mirroring and interactive remote touch control.
          </p>
        </div>
      ) : !isAndroid ? (
        <div
          className="rounded-3xl p-10 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <Hand className="w-7 h-7 text-[#FF9500] mb-1" />
          <h3 className="text-[16px] font-semibold">Interactive Mirroring is Android-only</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-md">
            iOS blocks third-party touch injection. For view-only iPhone mirroring on Windows, run an AirPlay receiver such as UxPlay.
          </p>
        </div>
      ) : isStandardEdition ? (
        <div
          className="rounded-3xl p-10 hairline-border text-center flex flex-col items-center gap-2"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <Hand className="w-7 h-7 text-[#FF9500] mb-1" />
          <h3 className="text-[16px] font-semibold">Screen Mirroring requires Full Edition</h3>
          <p className="text-[13px] text-[var(--continuum-text-secondary)] max-w-lg leading-relaxed">
            Your device is running <strong>Continuum-Android.apk</strong> (Standard Edition), which omits{" "}
            <code className="px-1 py-0.5 rounded bg-[var(--continuum-surface-muted)]">MediaProjection</code> foreground service and{" "}
            <code className="px-1 py-0.5 rounded bg-[var(--continuum-surface-muted)]">AccessibilityService</code> so Google Play Protect allows direct sideloading.
            Install <strong>Continuum-Android-FullSMS.apk</strong> via ADB to enable screen mirroring and remote touch control.
          </p>
        </div>
      ) : (
        <div className="grid grid-cols-[minmax(300px,420px)_1fr] gap-5 items-start">
          {/* Phone Screen Frame */}
          <div
            className="rounded-[34px] p-3 hairline-border shadow-xl flex flex-col items-center gap-3 mx-auto w-full"
            style={{ backgroundColor: "var(--continuum-card)" }}
          >
            <div className="w-20 h-1.5 rounded-full bg-black/15 dark:bg-white/15" />

            <div className="relative w-full min-h-[540px] rounded-[24px] overflow-hidden bg-black flex items-center justify-center select-none">
              {mirrorState.active ? (
                <>
                  <img
                    ref={imgRef}
                    src={streamUrl}
                    alt="Android live screen mirror"
                    draggable={false}
                    onPointerDown={handlePointerDown}
                    onPointerUp={handlePointerUp}
                    onWheel={handleWheel}
                    className="w-full h-auto max-h-[640px] object-contain cursor-crosshair touch-none"
                  />
                  {ripple && (
                    <span
                      className="pointer-events-none absolute w-8 h-8 -ml-4 -mt-4 rounded-full bg-[#0A84FF]/45 border border-white/80 animate-ping"
                      style={{ left: `${ripple.x * 100}%`, top: `${ripple.y * 100}%` }}
                    />
                  )}
                </>
              ) : (
                <div className="text-center px-6 text-white/75 flex flex-col items-center gap-2">
                  <Smartphone className="w-8 h-8 opacity-60" />
                  <p className="text-[14px] font-medium">
                    {mirrorState.needsPermission
                      ? "Approve Screen Capture on your Android phone…"
                      : "Screen mirror stopped"}
                  </p>
                  {mirrorState.error && (
                    <p className="text-[12px] text-[#FF453A]">{mirrorState.error}</p>
                  )}
                </div>
              )}
            </div>

            {/* Android Navigation Bar */}
            <div className="w-full flex items-center justify-around py-1">
              <button
                type="button"
                onClick={() => void onKey("back")}
                title="Back"
                className="p-2.5 rounded-xl hover:bg-black/5 dark:hover:bg-white/10 transition cursor-pointer"
              >
                <ArrowLeft className="w-4 h-4" />
              </button>
              <button
                type="button"
                onClick={() => void onKey("home")}
                title="Home"
                className="p-2.5 rounded-xl hover:bg-black/5 dark:hover:bg-white/10 transition cursor-pointer"
              >
                <Home className="w-4 h-4" />
              </button>
              <button
                type="button"
                onClick={() => void onKey("recents")}
                title="Recents"
                className="p-2.5 rounded-xl hover:bg-black/5 dark:hover:bg-white/10 transition cursor-pointer"
              >
                <Circle className="w-4 h-4" />
              </button>
            </div>
          </div>

          {/* Right Controls & Status Column */}
          <div className="flex flex-col gap-4">
            <div
              className="rounded-3xl p-5 hairline-border flex flex-col gap-3"
              style={{ backgroundColor: "var(--continuum-card)" }}
            >
              <h3 className="text-[15px] font-semibold">Stream &amp; Touch Status</h3>
              <div className="grid grid-cols-2 gap-3 text-[13px]">
                <div className="p-3 rounded-2xl bg-black/[0.03] dark:bg-white/[0.05]">
                  <span className="text-[11px] text-[var(--continuum-text-secondary)] block">
                    Video Stream
                  </span>
                  <span
                    className={`font-semibold ${
                      mirrorState.active
                        ? "text-[#34C759] dark:text-[#30D158]"
                        : "text-[var(--continuum-text-secondary)]"
                    }`}
                  >
                    {mirrorState.active
                      ? `Live · ${mirrorState.width}×${mirrorState.height}`
                      : mirrorState.needsPermission
                      ? "Awaiting prompt…"
                      : "Idle"}
                  </span>
                </div>
                <div className="p-3 rounded-2xl bg-black/[0.03] dark:bg-white/[0.05]">
                  <span className="text-[11px] text-[var(--continuum-text-secondary)] block">
                    Accessibility Touch
                  </span>
                  <span
                    className={`font-semibold ${
                      mirrorState.touchControlReady
                        ? "text-[#34C759] dark:text-[#30D158]"
                        : "text-[#FF9500]"
                    }`}
                  >
                    {mirrorState.touchControlReady ? "Ready" : "Enable on phone"}
                  </span>
                </div>
              </div>
              {!mirrorState.touchControlReady && (
                <p className="text-[12px] text-[var(--continuum-text-secondary)]">
                  To click, swipe, and type on your phone from Windows, enable{" "}
                  <strong>Continuum Touch Control</strong> in Android Accessibility settings.
                </p>
              )}
            </div>

            <div
              className="rounded-3xl p-5 hairline-border flex flex-col gap-3"
              style={{ backgroundColor: "var(--continuum-card)" }}
            >
              <div className="flex items-center justify-between">
                <h3 className="text-[15px] font-semibold">Keyboard Input</h3>
                <button
                  type="button"
                  onClick={() => setCaptureKeys((v) => !v)}
                  className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full text-[11px] font-medium transition cursor-pointer ${
                    captureKeys
                      ? "bg-[#007AFF] dark:bg-[#0A84FF] text-white"
                      : "hairline-border text-[var(--continuum-text-secondary)]"
                  }`}
                >
                  <Keyboard className="w-3 h-3" />
                  {captureKeys ? "Direct Keys On" : "Capture Keys"}
                </button>
              </div>
              <div className="flex items-center gap-2">
                <input
                  type="text"
                  value={typeText}
                  onChange={(e) => setTypeText(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") {
                      e.preventDefault();
                      void handleSendText();
                    }
                  }}
                  placeholder="Type text into focused Android field…"
                  className="flex-1 px-3.5 py-2 rounded-xl text-[13px] hairline-border bg-black/[0.03] dark:bg-white/[0.05] outline-none focus:ring-2 focus:ring-[#007AFF]/40"
                />
                <button
                  type="button"
                  disabled={!typeText}
                  onClick={() => void handleSendText()}
                  className="px-3.5 py-2 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white disabled:opacity-40 cursor-pointer"
                >
                  Type
                </button>
              </div>
              <div className="flex flex-wrap gap-2">
                <button
                  type="button"
                  onClick={() => void onKey("backspace")}
                  className="inline-flex items-center gap-1 px-3 py-1.5 rounded-xl text-[12px] hairline-border hover:bg-black/5 dark:hover:bg-white/10 cursor-pointer"
                >
                  <Delete className="w-3.5 h-3.5" /> Backspace
                </button>
                <button
                  type="button"
                  onClick={() => void onKey("enter")}
                  className="inline-flex items-center gap-1 px-3 py-1.5 rounded-xl text-[12px] hairline-border hover:bg-black/5 dark:hover:bg-white/10 cursor-pointer"
                >
                  <CornerDownLeft className="w-3.5 h-3.5" /> Enter
                </button>
                <button
                  type="button"
                  onClick={() => void onKey("notifications")}
                  className="inline-flex items-center gap-1 px-3 py-1.5 rounded-xl text-[12px] hairline-border hover:bg-black/5 dark:hover:bg-white/10 cursor-pointer"
                >
                  <Bell className="w-3.5 h-3.5" /> Shade
                </button>
                <button
                  type="button"
                  onClick={() => void onKey("quickSettings")}
                  className="inline-flex items-center gap-1 px-3 py-1.5 rounded-xl text-[12px] hairline-border hover:bg-black/5 dark:hover:bg-white/10 cursor-pointer"
                >
                  <SlidersHorizontal className="w-3.5 h-3.5" /> Quick Settings
                </button>
                <button
                  type="button"
                  onClick={() => void onKey("lockScreen")}
                  className="inline-flex items-center gap-1 px-3 py-1.5 rounded-xl text-[12px] hairline-border hover:bg-black/5 dark:hover:bg-white/10 cursor-pointer"
                >
                  <Lock className="w-3.5 h-3.5" /> Lock Screen
                </button>
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
