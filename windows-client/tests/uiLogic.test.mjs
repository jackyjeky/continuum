import assert from "node:assert/strict";
import { test } from "node:test";
import {
  formatOsVersion,
  getPlatformLabels,
  resolvePeerPlatform,
} from "../dist-test/lib/platformLabels.js";
import {
  createProgressThrottler,
  isTerminalTransferStatus,
  upsertTransferRecord,
} from "../dist-test/lib/transferState.js";

function makeTransfer(overrides = {}) {
  return {
    transferId: "tx-1",
    fileName: "video.mp4",
    mimeType: "video/mp4",
    direction: "upload",
    sizeBytes: 1000,
    bytesTransferred: 0,
    speedBytesPerSec: 0,
    etaSeconds: null,
    status: "inProgress",
    isFolderArchive: false,
    localPath: null,
    error: null,
    createdAt: "2026-12-27T00:00:00Z",
    updatedAt: "2026-12-27T00:00:00Z",
    ...overrides,
  };
}

test("resolvePeerPlatform and getPlatformLabels handle android, ios, disconnected, and unknown", () => {
  assert.equal(resolvePeerPlatform({ platform: "Android" }), "android");
  assert.equal(resolvePeerPlatform({ platform: " ios " }), "ios");
  assert.equal(resolvePeerPlatform(null), "unknown");
  assert.equal(resolvePeerPlatform({ platform: "harmonyos" }), "unknown");

  const android = getPlatformLabels({ platform: "android" });
  assert.equal(android.shortLabel, "Android");
  assert.equal(android.uploadArrow, "Android → PC");
  assert.match(android.dropDescription, /Android Share/i);
  assert.doesNotMatch(android.dropDescription, /iOS Share Sheet/i);

  const ios = getPlatformLabels({ platform: "ios" });
  assert.equal(ios.shortLabel, "iPhone");
  assert.equal(ios.uploadArrow, "iPhone → PC");
  assert.match(ios.dropDescription, /iOS Share Sheet/i);

  const disconnected = getPlatformLabels(null);
  assert.equal(disconnected.shortLabel, "Phone");
  assert.equal(disconnected.uploadArrow, "Phone → PC");
  assert.equal(disconnected.downloadArrow, "PC → Phone");
});

test("formatOsVersion avoids prefixing Android with iOS", () => {
  assert.equal(formatOsVersion("android", "Android 15"), "Android 15");
  assert.equal(formatOsVersion("android", "15"), "Android 15");
  assert.equal(formatOsVersion("ios", "18.2"), "iOS 18.2");
  assert.equal(formatOsVersion("ios", "iOS 18.2"), "iOS 18.2");
  assert.equal(formatOsVersion(null, ""), "Mobile");
});

test("upsertTransferRecord prepends new entries and updates existing in place", () => {
  const first = makeTransfer({ transferId: "tx-1", bytesTransferred: 100 });
  const second = makeTransfer({ transferId: "tx-2", bytesTransferred: 200 });
  const list1 = upsertTransferRecord([], first);
  const list2 = upsertTransferRecord(list1, second);
  assert.deepEqual(
    list2.map((r) => r.transferId),
    ["tx-2", "tx-1"]
  );

  const updatedFirst = makeTransfer({ transferId: "tx-1", bytesTransferred: 500 });
  const list3 = upsertTransferRecord(list2, updatedFirst);
  assert.equal(list3.length, 2);
  assert.equal(list3[1].bytesTransferred, 500);
});

test("createProgressThrottler emits initial, >=100ms, 100%, and terminal states while suppressing bursts", () => {
  let now = 1000;
  const throttler = createProgressThrottler(100, () => now);

  assert.equal(isTerminalTransferStatus("completed"), true);
  assert.equal(isTerminalTransferStatus("failed"), true);
  assert.equal(isTerminalTransferStatus("cancelled"), true);
  assert.equal(isTerminalTransferStatus("inProgress"), false);

  // Initial 0% always emitted
  assert.equal(throttler.shouldEmit(makeTransfer({ bytesTransferred: 0 })), true);

  // Burst within 100ms suppressed
  now = 1040;
  assert.equal(throttler.shouldEmit(makeTransfer({ bytesTransferred: 250 })), false);
  now = 1099;
  assert.equal(throttler.shouldEmit(makeTransfer({ bytesTransferred: 400 })), false);

  // >= 100ms emitted
  now = 1100;
  assert.equal(throttler.shouldEmit(makeTransfer({ bytesTransferred: 500 })), true);

  // 100% byte completion flushes immediately even inside interval
  now = 1110;
  assert.equal(throttler.shouldEmit(makeTransfer({ bytesTransferred: 1000, sizeBytes: 1000 })), true);

  // Terminal states always flush immediately and clear tracking
  now = 1115;
  assert.equal(throttler.shouldEmit(makeTransfer({ status: "failed", bytesTransferred: 1000 })), true);

  // After clear, next update emits immediately even at same timestamp
  assert.equal(throttler.shouldEmit(makeTransfer({ transferId: "tx-1", status: "inProgress", bytesTransferred: 0 })), true);

  // Cancelled also flushes immediately
  assert.equal(throttler.shouldEmit(makeTransfer({ status: "cancelled", bytesTransferred: 0 })), true);

  // Completed also flushes immediately
  assert.equal(throttler.shouldEmit(makeTransfer({ status: "inProgress", bytesTransferred: 0 })), true);
  assert.equal(throttler.shouldEmit(makeTransfer({ status: "completed", bytesTransferred: 1000 })), true);
});
