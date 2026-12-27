import { useState } from "react";
import { Folder, Monitor, Moon, Smartphone, Sun, Trash2 } from "lucide-react";
import type { AppSettings, PairedDevicePublic } from "../types/continuum";
import { formatRelativeTime } from "../lib/tauriBridge";
import { formatOsVersion } from "../lib/platformLabels";

interface SettingsViewProps {
  pcId: string;
  settings: AppSettings;
  serverPort: number;
  hostIps: string[];
  pairedDevices: PairedDevicePublic[];
  onUpdateSettings: (next: AppSettings) => Promise<void>;
  onPickFolder: () => Promise<void>;
  onUnpairDevice: (deviceId: string) => Promise<void>;
}

export function SettingsView({
  pcId,
  settings,
  serverPort,
  hostIps,
  pairedDevices,
  onUpdateSettings,
  onPickFolder,
  onUnpairDevice,
}: SettingsViewProps) {
  const [nameDraft, setNameDraft] = useState(settings.pcName);
  const [savedToast, setSavedToast] = useState(false);

  const commitName = async () => {
    const trimmed = nameDraft.trim();
    if (!trimmed || trimmed === settings.pcName) return;
    await onUpdateSettings({ ...settings, pcName: trimmed });
    setSavedToast(true);
    setTimeout(() => setSavedToast(false), 1800);
  };

  return (
    <div className="space-y-6">
      <header className="flex items-end justify-between">
        <div>
          <h2 className="font-display text-[30px] font-bold tracking-tight">Settings</h2>
          <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
            Appearance, network identity, storage, and paired devices
          </p>
        </div>
        {savedToast && (
          <span className="text-[12px] font-medium text-[#34C759] dark:text-[#30D158]">
            Saved
          </span>
        )}
      </header>

      {/* Appearance & Identity */}
      <section className="apple-card rounded-3xl overflow-hidden divide-y divide-[var(--continuum-border)]">
        <div className="px-5 py-4 flex flex-wrap items-center justify-between gap-3">
          <div>
            <div className="text-[13px] font-medium">Appearance</div>
            <div className="text-[12px] text-[var(--continuum-text-secondary)]">
              Follows macOS Sequoia Light / Dark palette
            </div>
          </div>
          <div className="inline-flex p-0.5 rounded-xl bg-[var(--continuum-surface-muted)] hairline-border">
            {(
              [
                ["system", "System", Monitor],
                ["light", "Light", Sun],
                ["dark", "Dark", Moon],
              ] as const
            ).map(([id, label, Icon]) => (
              <button
                key={id}
                type="button"
                onClick={() => void onUpdateSettings({ ...settings, theme: id })}
                className={`inline-flex items-center gap-1.5 px-3 py-1 rounded-[9px] text-[12px] font-medium transition cursor-pointer ${
                  settings.theme === id
                    ? "bg-[var(--continuum-card)] text-[var(--continuum-text)] shadow-sm"
                    : "text-[var(--continuum-text-secondary)] hover:text-[var(--continuum-text)]"
                }`}
              >
                <Icon className="w-3.5 h-3.5" />
                {label}
              </button>
            ))}
          </div>
        </div>

        <div className="px-5 py-4 flex flex-wrap items-center justify-between gap-3">
          <div>
            <div className="text-[13px] font-medium">PC Display Name</div>
            <div className="text-[12px] text-[var(--continuum-text-secondary)]">
              Shown in Android and iPhone local discovery list
            </div>
          </div>
          <div className="flex items-center gap-2">
            <input
              type="text"
              value={nameDraft}
              onChange={(e) => setNameDraft(e.target.value)}
              onBlur={() => void commitName()}
              onKeyDown={(e) => {
                if (e.key === "Enter") void commitName();
              }}
              className="w-48 px-3 py-1.5 rounded-xl text-[13px] hairline-border bg-[var(--continuum-surface-muted)] focus:outline-none focus:ring-2 focus:ring-[#007AFF]/40"
            />
          </div>
        </div>

        <div className="px-5 py-4 flex flex-wrap items-center justify-between gap-3">
          <div className="min-w-0">
            <div className="text-[13px] font-medium">Downloads Folder</div>
            <div className="text-[12px] text-[var(--continuum-text-secondary)] truncate max-w-md mt-0.5">
              {settings.downloadsDir}
            </div>
          </div>
          <button
            type="button"
            onClick={() => void onPickFolder()}
            className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-xl text-[12px] font-medium hairline-border bg-[var(--continuum-surface-muted)] hover:opacity-85 cursor-pointer"
          >
            <Folder className="w-3.5 h-3.5" />
            Change…
          </button>
        </div>
      </section>

      {/* Behavior Toggles */}
      <section className="apple-card rounded-3xl overflow-hidden divide-y divide-[var(--continuum-border)]">
        {[
          {
            key: "autoAcceptTransfers" as const,
            title: "Auto-Accept Incoming Transfers",
            desc: "Save files pushed from your paired phone straight into Downloads",
          },
          {
            key: "autoSyncClipboard" as const,
            title: "Automatic Clipboard Sync",
            desc: "Mirror PC clipboard changes to your connected phone in real time",
          },
          {
            key: "minimizeToTray" as const,
            title: "Minimize to System Tray on Close",
            desc: "Keep Continuum LAN server active in the background when closing the window",
          },
        ].map((item) => {
          const val = settings[item.key];
          return (
            <div key={item.key} className="px-5 py-3.5 flex items-center justify-between gap-4">
              <div>
                <div className="text-[13px] font-medium">{item.title}</div>
                <div className="text-[12px] text-[var(--continuum-text-secondary)] mt-0.5">
                  {item.desc}
                </div>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={val}
                onClick={() => void onUpdateSettings({ ...settings, [item.key]: !val })}
                className={`relative w-11 h-[26px] rounded-full transition-colors shrink-0 cursor-pointer ${
                  val ? "bg-[#34C759] dark:bg-[#30D158]" : "bg-black/15 dark:bg-white/20"
                }`}
              >
                <span
                  className={`absolute top-[2px] left-[2px] w-[22px] h-[22px] rounded-full bg-white shadow transition-transform ${
                    val ? "translate-x-[18px]" : "translate-x-0"
                  }`}
                />
              </button>
            </div>
          );
        })}
      </section>

      {/* Paired Devices */}
      <section className="apple-card rounded-3xl overflow-hidden">
        <div className="px-5 py-3.5 hairline-border-b flex items-center justify-between">
          <h3 className="text-[14px] font-semibold">Paired Devices</h3>
          <span className="text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
            {pairedDevices.length} paired
          </span>
        </div>
        {pairedDevices.length === 0 ? (
          <div className="px-5 py-8 text-center text-[13px] text-[var(--continuum-text-secondary)]">
            No phones paired yet. Scan the QR code on Overview to pair.
          </div>
        ) : (
          <ul className="divide-y divide-[var(--continuum-border)]">
            {pairedDevices.map((dev) => (
              <li key={dev.deviceId} className="px-5 py-3.5 flex items-center justify-between gap-4">
                <div className="flex items-center gap-3 min-w-0">
                  <div className="w-9 h-9 rounded-xl bg-[#007AFF]/10 dark:bg-[#0A84FF]/18 flex items-center justify-center text-[#007AFF] dark:text-[#0A84FF]">
                    <Smartphone className="w-4 h-4" />
                  </div>
                  <div className="min-w-0">
                    <div className="text-[13px] font-medium flex items-center gap-2">
                      <span className="truncate">{dev.deviceName}</span>
                      {dev.connected && (
                        <span className="w-1.5 h-1.5 rounded-full bg-[#34C759] dark:bg-[#30D158]" />
                      )}
                    </div>
                    <div className="text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
                      {formatOsVersion(dev.platform, dev.iosVersion)} · Last seen {formatRelativeTime(dev.lastSeenAt)}
                    </div>
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => void onUnpairDevice(dev.deviceId)}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-[12px] font-medium text-[#FF3B30] dark:text-[#FF453A] bg-[#FF3B30]/10 hover:bg-[#FF3B30]/16 cursor-pointer"
                >
                  <Trash2 className="w-3.5 h-3.5" />
                  Unpair
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>

      {/* About & Network Diagnostics */}
      <section className="apple-card rounded-3xl p-5 text-[12px] text-[var(--continuum-text-secondary)] space-y-1.5">
        <div className="flex items-center justify-between">
          <span className="font-medium text-[var(--continuum-text)]">Continuum Desktop</span>
          <span className="tabular-nums">v0.1.1 · Protocol v1</span>
        </div>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <span>LAN Addresses</span>
          <span className="tabular-nums text-[var(--continuum-text)]">
            {hostIps.map((ip) => `${ip}:${serverPort}`).join(" · ")}
          </span>
        </div>
        <div className="flex items-center justify-between">
          <span>PC Device ID</span>
          <code className="text-[11px]">{pcId}</code>
        </div>
        <p className="pt-2 text-[11px] leading-relaxed opacity-85">
          All data stays strictly inside your local network. Only pair on trusted private Wi-Fi networks.
        </p>
      </section>
    </div>
  );
}
