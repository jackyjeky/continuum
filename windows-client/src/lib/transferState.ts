import type { TransferRecord } from "../types/continuum.js";

export function isTerminalTransferStatus(status: TransferRecord["status"]): boolean {
  return status === "completed" || status === "failed" || status === "cancelled";
}

export function upsertTransferRecord(
  list: TransferRecord[],
  rec: TransferRecord
): TransferRecord[] {
  const idx = list.findIndex((t) => t.transferId === rec.transferId);
  if (idx === -1) {
    return [rec, ...list];
  }
  const next = list.slice();
  next[idx] = rec;
  return next;
}

export interface ProgressThrottler {
  shouldEmit(rec: TransferRecord): boolean;
  clear(transferId: string): void;
  reset(): void;
}

export function createProgressThrottler(
  minIntervalMs = 100,
  nowFn: () => number = () => Date.now()
): ProgressThrottler {
  const lastState = new Map<string, { at: number; status: TransferRecord["status"] }>();

  return {
    shouldEmit(rec: TransferRecord): boolean {
      if (isTerminalTransferStatus(rec.status)) {
        lastState.delete(rec.transferId);
        return true;
      }
      const now = nowFn();
      const prev = lastState.get(rec.transferId);
      const isCompleteBytes = rec.sizeBytes > 0 && rec.bytesTransferred >= rec.sizeBytes;
      const emit =
        !prev ||
        prev.status !== rec.status ||
        isCompleteBytes ||
        now - prev.at >= minIntervalMs;

      if (emit) {
        lastState.set(rec.transferId, { at: now, status: rec.status });
      }
      return emit;
    },
    clear(transferId: string): void {
      lastState.delete(transferId);
    },
    reset(): void {
      lastState.clear();
    },
  };
}
