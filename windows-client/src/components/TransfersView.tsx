import { motion } from "framer-motion";
import {
  ArrowDownLeft,
  ArrowUpRight,
  CheckCircle2,
  FileArchive,
  FileUp,
  FolderOpen,
  FolderUp,
  UploadCloud,
  X,
  XCircle,
} from "lucide-react";
import type { TransferRecord } from "../types/continuum";
import { continuumApi, formatBytes, formatEta } from "../lib/tauriBridge";

interface TransfersViewProps {
  transfers: TransferRecord[];
  isDragOver: boolean;
  onSendFiles: () => Promise<void>;
  onSendFolder: () => Promise<void>;
  onCancelTransfer: (id: string) => Promise<void>;
}

function ProgressRing({ progress, status }: { progress: number; status: TransferRecord["status"] }) {
  const clamped = Math.max(0, Math.min(1, progress));
  const r = 18;
  const circ = 2 * Math.PI * r;
  const dashOffset = circ * (1 - clamped);
  const strokeColor =
    status === "completed"
      ? "#34C759"
      : status === "failed" || status === "cancelled"
      ? "#FF3B30"
      : "#007AFF";

  return (
    <div className="relative w-11 h-11 shrink-0 flex items-center justify-center">
      <svg className="w-11 h-11 -rotate-90" viewBox="0 0 44 44">
        <circle
          cx="22"
          cy="22"
          r={r}
          fill="none"
          stroke="currentColor"
          strokeWidth="3"
          className="text-[var(--continuum-surface-muted)]"
        />
        <circle
          cx="22"
          cy="22"
          r={r}
          fill="none"
          stroke={strokeColor}
          strokeWidth="3"
          strokeLinecap="round"
          strokeDasharray={circ}
          strokeDashoffset={dashOffset}
          className="transition-all duration-150"
        />
      </svg>
      {status === "completed" ? (
        <CheckCircle2 className="absolute w-4 h-4 text-[#34C759] dark:text-[#30D158]" />
      ) : status === "failed" || status === "cancelled" ? (
        <XCircle className="absolute w-4 h-4 text-[#FF3B30] dark:text-[#FF453A]" />
      ) : (
        <span className="absolute text-[10px] font-semibold tabular-nums text-[var(--continuum-text)]">
          {Math.round(clamped * 100)}%
        </span>
      )}
    </div>
  );
}

export function TransfersView({
  transfers,
  isDragOver,
  onSendFiles,
  onSendFolder,
  onCancelTransfer,
}: TransfersViewProps) {
  const active = transfers.filter((t) => t.status === "queued" || t.status === "inProgress");
  const history = transfers.filter((t) => t.status !== "queued" && t.status !== "inProgress");

  return (
    <div className="space-y-6">
      <header className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h2 className="font-display text-[30px] font-bold tracking-tight">Transfers</h2>
          <p className="text-[14px] text-[var(--continuum-text-secondary)] mt-0.5">
            Bi-directional AirDrop-style drops with auto-zipped folders &amp; chunked streaming
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => void onSendFiles()}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium bg-[#007AFF] dark:bg-[#0A84FF] text-white hover:opacity-92 active:scale-[0.98] transition cursor-pointer"
          >
            <FileUp className="w-4 h-4" />
            Send Files
          </button>
          <button
            type="button"
            onClick={() => void onSendFolder()}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-medium hairline-border bg-[var(--continuum-card)] hover:bg-[var(--continuum-surface-muted)] active:scale-[0.98] transition cursor-pointer"
          >
            <FolderUp className="w-4 h-4" />
            Send Folder
          </button>
        </div>
      </header>

      {/* AirDrop Drop Canvas */}
      <motion.section
        animate={{ scale: isDragOver ? 1.015 : 1 }}
        transition={{ type: "spring", stiffness: 400, damping: 28 }}
        className={`rounded-3xl p-10 text-center border-2 border-dashed transition-colors ${
          isDragOver
            ? "border-[#007AFF] bg-[#007AFF]/8 dark:bg-[#0A84FF]/14"
            : "border-[var(--continuum-border-strong)] bg-[var(--continuum-card)]/70 backdrop-blur-xl"
        }`}
      >
        <div
          className={`w-16 h-16 mx-auto rounded-full flex items-center justify-center transition-colors ${
            isDragOver
              ? "bg-[#007AFF] text-white"
              : "bg-[#007AFF]/10 dark:bg-[#0A84FF]/18 text-[#007AFF] dark:text-[#0A84FF]"
          }`}
        >
          <UploadCloud className="w-8 h-8" strokeWidth={1.65} />
        </div>
        <h3 className="font-display text-[18px] font-semibold mt-4">
          {isDragOver ? "Release to send to iPhone" : "Drop files or folders here"}
        </h3>
        <p className="text-[13px] text-[var(--continuum-text-secondary)] mt-1 max-w-md mx-auto">
          Folders are automatically archived to <code className="px-1 py-0.5 rounded bg-[var(--continuum-surface-muted)]">.zip</code> for single-tap saving on iPhone. Use the iOS Share Sheet Extension to push files from any iPhone app straight to this PC.
        </p>
      </motion.section>

      {/* Active Transfers */}
      {active.length > 0 && (
        <section className="apple-card rounded-3xl overflow-hidden">
          <div className="px-5 py-3.5 hairline-border-b flex items-center justify-between">
            <h3 className="text-[14px] font-semibold">Active Transfers</h3>
            <span className="text-[11px] font-medium text-[#007AFF] dark:text-[#0A84FF] tabular-nums">
              {active.length} in progress
            </span>
          </div>
          <ul className="divide-y divide-[var(--continuum-border)]">
            {active.map((t) => {
              const progress = t.sizeBytes > 0 ? t.bytesTransferred / t.sizeBytes : 0;
              return (
                <li key={t.transferId} className="px-5 py-3.5 flex items-center gap-4">
                  <ProgressRing progress={progress} status={t.status} />
                  <div className="min-w-0 flex-1">
                    <div className="flex items-center gap-2">
                      {t.isFolderArchive && (
                        <FileArchive className="w-3.5 h-3.5 text-[#007AFF] shrink-0" />
                      )}
                      <span className="text-[13px] font-medium truncate">{t.fileName}</span>
                    </div>
                    <div className="flex flex-wrap items-center gap-2.5 mt-0.5 text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
                      <span className="inline-flex items-center gap-0.5">
                        {t.direction === "upload" ? (
                          <ArrowDownLeft className="w-3 h-3 text-[#34C759]" />
                        ) : (
                          <ArrowUpRight className="w-3 h-3 text-[#007AFF]" />
                        )}
                        {t.direction === "upload" ? "iPhone → PC" : "PC → iPhone"}
                      </span>
                      <span>
                        {formatBytes(t.bytesTransferred)} / {formatBytes(t.sizeBytes)}
                      </span>
                      <span>
                        {t.speedBytesPerSec > 0 ? `${formatBytes(t.speedBytesPerSec)}/s` : "Waiting"}
                      </span>
                      {t.status === "inProgress" && <span>ETA {formatEta(t.etaSeconds)}</span>}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => void onCancelTransfer(t.transferId)}
                    className="p-1.5 rounded-full hover:bg-[var(--continuum-surface-muted)] text-[var(--continuum-text-secondary)] cursor-pointer"
                    title="Cancel transfer"
                  >
                    <X className="w-4 h-4" />
                  </button>
                </li>
              );
            })}
          </ul>
        </section>
      )}

      {/* History */}
      <section className="apple-card rounded-3xl overflow-hidden">
        <div className="px-5 py-3.5 hairline-border-b flex items-center justify-between">
          <h3 className="text-[14px] font-semibold">Transfer History</h3>
          <span className="text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
            {history.length} items
          </span>
        </div>
        {history.length === 0 ? (
          <div className="px-5 py-10 text-center text-[13px] text-[var(--continuum-text-secondary)]">
            Completed and cancelled transfers will appear here.
          </div>
        ) : (
          <ul className="divide-y divide-[var(--continuum-border)]">
            {history.map((t) => (
              <li key={t.transferId} className="px-5 py-3.5 flex items-center gap-4">
                <ProgressRing
                  progress={t.status === "completed" ? 1 : t.bytesTransferred / Math.max(t.sizeBytes, 1)}
                  status={t.status}
                />
                <div className="min-w-0 flex-1">
                  <div className="text-[13px] font-medium truncate">{t.fileName}</div>
                  <div className="flex flex-wrap items-center gap-2.5 mt-0.5 text-[11px] text-[var(--continuum-text-secondary)] tabular-nums">
                    <span>{t.direction === "upload" ? "iPhone → PC" : "PC → iPhone"}</span>
                    <span>{formatBytes(t.sizeBytes)}</span>
                    <span className="capitalize">{t.status}</span>
                    {t.error && (
                      <span className="text-[#FF3B30] dark:text-[#FF453A]">{t.error}</span>
                    )}
                  </div>
                </div>
                {t.localPath && t.status === "completed" && (
                  <button
                    type="button"
                    onClick={() => void continuumApi.revealInFolder(t.localPath!)}
                    className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-[12px] font-medium hairline-border bg-[var(--continuum-surface-muted)] hover:opacity-85 cursor-pointer"
                  >
                    <FolderOpen className="w-3.5 h-3.5" />
                    Show
                  </button>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}
