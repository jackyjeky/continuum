import {
  Keyboard,
  Lock,
  MousePointer2,
  Play,
  ShieldAlert,
  SkipBack,
  SkipForward,
  Volume1,
  Volume2,
  VolumeX,
} from "lucide-react";
import type {
  AppSettings,
  ConnectedDeviceStatus,
  RemoteStats,
} from "../types/continuum";
import { getPlatformLabels } from "../lib/platformLabels";

interface RemoteViewProps {
  settings: AppSettings;
  connectedDevice: ConnectedDeviceStatus | null;
  remoteStats: RemoteStats;
  onUpdateSettings: (next: AppSettings) => Promise<void>;
  onTestMedia: (command: string) => Promise<void>;
}

function ToggleRow({
  title,
  description,
  checked,
  onChange,
  danger,
}: {
  title: string;
  description: string;
  checked: boolean;
  onChange: (next: boolean) => void;
  danger?: boolean;
}) {
  return (
    <div className="px-5 py-3.5 flex items-center justify-between gap-4">
      <div>
        <div className="text-[13px] font-medium flex items-center gap-1.5">
          {danger && <ShieldAlert className="w-3.5 h-3.5 text-[#FF9500]" />}
          {title}
        </div>
        <div className="text-[12px] text-[var(--continuum-text-secondary)] mt-0.5">
          {description}
        </div>
      </div>
      <button
        type="button"
        role="switch"
        aria-checked={checked}
        onClick={() => onChange(!checked)}
        className={`relative w-11 h-[26px] rounded-full transition-colors shrink-0 cursor-pointer ${
          checked
            ? danger
              ? "bg-[#FF9500]"
              : "bg-[#34C759] dark:bg-[#30D158]"
            : "bg-black/15 dark:bg-white/20"
        }`}
      >
        <span
          className={`absolute top-[2px] left-[2px] w-[22px] h-[22px] rounded-full bg-white shadow transition-transform ${
            checked ? "translate-x-[18px]" : "translate-x-0"
          }`}
        />
      </button>
    </div>
  );
}

export function RemoteView({
  settings,
  connectedDevice,
  remoteStats,
  onUpdateSettings,
  onTestMedia,
}: RemoteViewProps) {
  const labels = getPlatformLabels(connectedDevice);
  const mediaButtons = [
    { id: "previous", label: "Previous", icon: SkipBack },
    { id: "playPause", label: "Play / Pause", icon: Play },
    { id: "next", label: "Next", icon: SkipForward },
    { id: "volumeDown", label: "Vol −", icon: Volume1 },
    { id: "volumeUp", label: "Vol +", icon: Volume2 },
    { id: "mute", label: "Mute", icon: VolumeX },
  ];

  return (
    <div className="space-y-6">
      <header>
        <h2 className="font-display text-[30px] font-bold tracking-tight">Remote Control</h2>
        <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
          Low-latency {labels.shortLabel.toLowerCase()} trackpad, keyboard, media &amp; power controls via WebSocket
        </p>
      </header>

      {/* Live Telemetry Summary */}
      <section className="apple-card rounded-3xl p-5">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-3">
            <div className="w-11 h-11 rounded-2xl bg-[#007AFF]/10 dark:bg-[#0A84FF]/18 flex items-center justify-center text-[#007AFF] dark:text-[#0A84FF]">
              <MousePointer2 className="w-5 h-5" />
            </div>
            <div>
              <div className="text-[15px] font-semibold">
                {connectedDevice
                  ? `Ready for ${connectedDevice.deviceName}`
                  : labels.remoteAwaitingTitle}
              </div>
              <div className="text-[12px] text-[var(--continuum-text-secondary)]">
                {remoteStats.lastEvent
                  ? `Last event: ${remoteStats.lastEvent}`
                  : `Open the Remote tab on ${labels.devicePhrase} to steer this PC`}
              </div>
            </div>
          </div>

          <div className="flex items-center gap-5 text-center tabular-nums">
            <div>
              <div className="text-[18px] font-semibold">{remoteStats.cursorMoves}</div>
              <div className="text-[11px] text-[var(--continuum-text-secondary)]">Moves</div>
            </div>
            <div>
              <div className="text-[18px] font-semibold">{remoteStats.clicks}</div>
              <div className="text-[11px] text-[var(--continuum-text-secondary)]">Clicks</div>
            </div>
            <div>
              <div className="text-[18px] font-semibold">{remoteStats.keystrokes}</div>
              <div className="text-[11px] text-[var(--continuum-text-secondary)]">Keys</div>
            </div>
            <div>
              <div className="text-[18px] font-semibold">{remoteStats.mediaCommands}</div>
              <div className="text-[11px] text-[var(--continuum-text-secondary)]">Media</div>
            </div>
          </div>
        </div>
      </section>

      {/* Trackpad & Permissions Inset Group */}
      <section className="apple-card rounded-3xl overflow-hidden divide-y divide-[var(--continuum-border)]">
        <div className="px-5 py-4 space-y-2.5">
          <div className="flex items-center justify-between">
            <div>
              <div className="text-[13px] font-medium">Trackpad Sensitivity</div>
              <div className="text-[12px] text-[var(--continuum-text-secondary)]">
                Scales relative pointer movement received from {labels.devicePhrase}
              </div>
            </div>
            <span className="text-[13px] font-semibold tabular-nums text-[#007AFF] dark:text-[#0A84FF]">
              {settings.trackpadSensitivity.toFixed(1)}×
            </span>
          </div>
          <input
            type="range"
            min={0.5}
            max={3.5}
            step={0.1}
            value={settings.trackpadSensitivity}
            onChange={(e) =>
              void onUpdateSettings({
                ...settings,
                trackpadSensitivity: parseFloat(e.target.value),
              })
            }
            className="w-full accent-[#007AFF] dark:accent-[#0A84FF]"
          />
        </div>

        <ToggleRow
          title="Natural Scrolling"
          description="Matches phone touch & trackpad scroll direction"
          checked={settings.naturalScroll}
          onChange={(naturalScroll) => void onUpdateSettings({ ...settings, naturalScroll })}
        />
        <ToggleRow
          title="Allow Remote Keyboard"
          description={`Accept typed text and modifier shortcut keys from ${labels.devicePhrase}`}
          checked={settings.allowRemoteKeyboard}
          onChange={(allowRemoteKeyboard) =>
            void onUpdateSettings({ ...settings, allowRemoteKeyboard })
          }
        />
        <ToggleRow
          title="Allow Remote Media Controls"
          description="Accept playback and system volume commands via WebSocket and Shortcuts"
          checked={settings.allowRemoteMedia}
          onChange={(allowRemoteMedia) =>
            void onUpdateSettings({ ...settings, allowRemoteMedia })
          }
        />
        <ToggleRow
          title="Allow Remote Lock & Sleep"
          description={`Enables ${labels.devicePhrase} to lock or suspend this Windows PC (off by default for safety)`}
          checked={settings.allowRemotePower}
          danger
          onChange={(allowRemotePower) =>
            void onUpdateSettings({ ...settings, allowRemotePower })
          }
        />
      </section>

      {/* Media Test Strip */}
      <section className="apple-card rounded-3xl p-5 space-y-3">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2 text-[14px] font-semibold">
            <Keyboard className="w-4 h-4 text-[#007AFF] dark:text-[#0A84FF]" />
            Test Media Keys Locally
          </div>
          <span className="inline-flex items-center gap-1 text-[11px] text-[var(--continuum-text-secondary)]">
            <Lock className="w-3 h-3" />
            Power keys {settings.allowRemotePower ? "enabled" : "locked"}
          </span>
        </div>
        <div className="grid grid-cols-3 sm:grid-cols-6 gap-2.5">
          {mediaButtons.map((btn) => {
            const Icon = btn.icon;
            return (
              <button
                key={btn.id}
                type="button"
                onClick={() => void onTestMedia(btn.id)}
                className="flex flex-col items-center justify-center gap-1.5 py-3 px-2 rounded-2xl hairline-border bg-[var(--continuum-surface-muted)] hover:bg-[#007AFF]/12 hover:text-[#007AFF] dark:hover:text-[#0A84FF] active:scale-[0.97] transition cursor-pointer"
              >
                <Icon className="w-4 h-4" />
                <span className="text-[11px] font-medium">{btn.label}</span>
              </button>
            );
          })}
        </div>
      </section>
    </div>
  );
}
