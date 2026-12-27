import { motion } from "framer-motion";
import {
  ArrowLeftRight,
  Battery,
  BatteryCharging,
  BatteryLow,
  Bell,
  Compass,
  Image,
  MessageCircle,
  MessageSquare,
  MonitorSmartphone,
  MousePointer2,
  Settings,
  Smartphone,
  Wifi,
} from "lucide-react";
import type { ConnectedDeviceStatus, NavSection } from "../types/continuum";

interface SidebarProps {
  activeSection: NavSection;
  onSelect: (section: NavSection) => void;
  connectedDevice: ConnectedDeviceStatus | null;
  serverPort: number;
  mdnsActive: boolean;
  activeTransferCount: number;
  unreadChatCount: number;
  notificationCount: number;
  smsUnreadCount: number;
  mirrorActive: boolean;
}

const NAV_ITEMS: { id: NavSection; label: string; icon: typeof Compass }[] = [
  { id: "overview", label: "Overview", icon: Compass },
  { id: "notifications", label: "Notifications", icon: Bell },
  { id: "sms", label: "SMS", icon: MessageCircle },
  { id: "chat", label: "Messages", icon: MessageSquare },
  { id: "mirror", label: "Mirror", icon: MonitorSmartphone },
  { id: "photos", label: "Photos", icon: Image },
  { id: "transfers", label: "Transfers", icon: ArrowLeftRight },
  { id: "remote", label: "Remote", icon: MousePointer2 },
  { id: "settings", label: "Settings", icon: Settings },
];

function BatteryBadge({ level, state }: { level: number; state: string }) {
  if (level < 0) return null;
  const isCharging = state === "charging";
  const isLow = level <= 20 && !isCharging;
  const Icon = isCharging ? BatteryCharging : isLow ? BatteryLow : Battery;
  return (
    <span
      className={`inline-flex items-center gap-1 text-[11px] font-medium tabular-nums ${
        isCharging
          ? "text-[#30D158]"
          : isLow
          ? "text-[#FF3B30] dark:text-[#FF453A]"
          : "text-[var(--continuum-text-secondary)]"
      }`}
    >
      <Icon className="w-3.5 h-3.5" strokeWidth={1.8} />
      {level}%
    </span>
  );
}

export function Sidebar({
  activeSection,
  onSelect,
  connectedDevice,
  serverPort,
  mdnsActive,
  activeTransferCount,
  unreadChatCount,
  notificationCount,
  smsUnreadCount,
  mirrorActive,
}: SidebarProps) {
  return (
    <aside
      className="w-[252px] shrink-0 h-full flex flex-col justify-between backdrop-blur-2xl hairline-border-r select-none"
      style={{ backgroundColor: "var(--continuum-sidebar)" }}
    >
      <div className="p-4 flex flex-col gap-5">
        {/* Brand Header */}
        <div className="flex items-center gap-2.5 px-1.5 pt-1">
          <img
            src="/continuum-icon.png"
            alt="Continuum"
            className="w-8 h-8 rounded-[9px] shadow-sm ring-1 ring-black/5 dark:ring-white/10"
          />
          <div className="leading-tight">
            <h1 className="font-display text-[16px] font-semibold tracking-tight text-[var(--continuum-text)]">
              Continuum
            </h1>
            <p className="text-[11px] text-[var(--continuum-text-secondary)]">
              Local Continuity
            </p>
          </div>
        </div>

        {/* Device Status Pill */}
        <div
          className="rounded-2xl p-3 hairline-border transition-colors"
          style={{ backgroundColor: "var(--continuum-card)" }}
        >
          <div className="flex items-center gap-2.5">
            <div className="relative flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[#007AFF]/10 dark:bg-[#0A84FF]/15 text-[#007AFF] dark:text-[#0A84FF]">
              <Smartphone className="w-[18px] h-[18px]" strokeWidth={1.9} />
              <span
                className={`absolute -bottom-0.5 -right-0.5 w-2.5 h-2.5 rounded-full ring-2 ring-white dark:ring-[#2C2C2E] ${
                  connectedDevice
                    ? "bg-[#34C759] dark:bg-[#30D158]"
                    : "bg-[#8E8E93]/60"
                }`}
              />
            </div>
            <div className="min-w-0 flex-1">
              <div className="text-[13px] font-semibold truncate text-[var(--continuum-text)]">
                {connectedDevice ? connectedDevice.deviceName : "No Device Linked"}
              </div>
              <div className="flex items-center gap-2 mt-0.5">
                {connectedDevice ? (
                  <>
                    <BatteryBadge
                      level={connectedDevice.batteryLevel}
                      state={connectedDevice.batteryState}
                    />
                    <span className="inline-flex items-center gap-1 text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
                      <Wifi className="w-3 h-3 text-[#34C759] dark:text-[#30D158]" />
                      {connectedDevice.platform === "android" ? "Android" : "iOS"}
                      {connectedDevice.rttMs != null ? ` · ${connectedDevice.rttMs}ms` : ""}
                    </span>
                  </>
                ) : (
                  <span className="text-[11px] text-[var(--continuum-text-secondary)]">
                    Ready to pair
                  </span>
                )}
              </div>
            </div>
          </div>
        </div>

        {/* Navigation List */}
        <nav aria-label="Primary navigation" className="flex flex-col gap-1">
          {NAV_ITEMS.map((item) => {
            const Icon = item.icon;
            const active = activeSection === item.id;
            const badge =
              item.id === "transfers"
                ? activeTransferCount
                : item.id === "chat"
                ? unreadChatCount
                : item.id === "notifications"
                ? notificationCount
                : item.id === "sms"
                ? smsUnreadCount
                : 0;
            return (
              <button
                key={item.id}
                id={`nav-${item.id}`}
                type="button"
                onClick={() => onSelect(item.id)}
                className={`relative flex items-center gap-2.5 px-3 py-2 rounded-xl text-[13px] font-medium transition-colors cursor-pointer ${
                  active
                    ? "text-[#007AFF] dark:text-white"
                    : "text-[var(--continuum-text-secondary)] hover:text-[var(--continuum-text)]"
                }`}
              >
                {active && (
                  <motion.div
                    layoutId="sidebar-active-pill"
                    transition={{ type: "spring", stiffness: 460, damping: 36 }}
                    className="absolute inset-0 rounded-xl bg-[#007AFF]/12 dark:bg-[#0A84FF]/28"
                  />
                )}
                <Icon
                  className={`relative z-10 w-[16px] h-[16px] ${
                    active ? "text-[#007AFF] dark:text-[#0A84FF]" : ""
                  }`}
                  strokeWidth={active ? 2.1 : 1.75}
                />
                <span className="relative z-10 flex-1 text-left">{item.label}</span>
                {item.id === "mirror" && mirrorActive && (
                  <span className="relative z-10 w-2 h-2 rounded-full bg-[#34C759] dark:bg-[#30D158] animate-pulse" />
                )}
                {badge > 0 && (
                  <span className="relative z-10 px-1.5 py-0.5 text-[10px] font-semibold rounded-full bg-[#007AFF] dark:bg-[#0A84FF] text-white tabular-nums">
                    {badge}
                  </span>
                )}
              </button>
            );
          })}
        </nav>
      </div>

      {/* Footer Status */}
      <div className="p-4 hairline-border-t">
        <div className="flex items-center justify-between text-[11px] text-[var(--continuum-text-secondary)]">
          <span className="inline-flex items-center gap-1.5 font-medium truncate">
            <span
              className={`w-1.5 h-1.5 rounded-full ${
                mdnsActive ? "bg-[#34C759] dark:bg-[#30D158]" : "bg-[#FF9500]"
              }`}
            />
            _continuum._tcp
          </span>
          <span className="tabular-nums opacity-80">:{serverPort}</span>
        </div>
      </div>
    </aside>
  );
}
