import type { ConnectedDeviceStatus } from "../types/continuum.js";

export type PeerPlatform = "android" | "ios" | "unknown";

export interface PlatformLabels {
  platform: PeerPlatform;
  /** Short device noun: "Android", "iPhone", or "Phone" when disconnected/unknown. */
  shortLabel: string;
  /** Possessive/contextual noun: "your Android phone", "your iPhone", or "your phone". */
  devicePhrase: string;
  /** Platform OS label: "Android", "iOS", or "Mobile". */
  osLabel: string;
  /** Arrow label for mobile -> PC uploads. */
  uploadArrow: string;
  /** Arrow label for PC -> mobile downloads. */
  downloadArrow: string;
  /** Drop zone active prompt. */
  dropReleaseLabel: string;
  /** Drop zone helper text describing mobile share integration. */
  dropDescription: string;
  /** Photos backend hint. */
  photosSubtitle: string;
  /** Photos inactive empty-state title. */
  photosEmptyTitle: string;
  /** Photos inactive empty-state body. */
  photosEmptyBody: string;
  /** Label shown when Photo Library server isn't running yet. */
  photosBadgeInactive: string;
  /** Remote screen header when awaiting connection. */
  remoteAwaitingTitle: string;
  /** URL handoff description. */
  urlHandoffDescription: string;
  /** Discovery label in Settings. */
  discoveryHint: string;
}

export function resolvePeerPlatform(
  device?: { platform?: string | null } | null
): PeerPlatform {
  const raw = device?.platform?.trim().toLowerCase();
  if (raw === "android") return "android";
  if (raw === "ios") return "ios";
  return "unknown";
}

/** Formats OS version without duplicating prefixes like "iOS Android 15". */
export function formatOsVersion(
  platform: string | null | undefined,
  rawVersion: string
): string {
  const clean = (rawVersion || "").trim();
  const resolved = resolvePeerPlatform({ platform });
  if (!clean) {
    return resolved === "android" ? "Android" : resolved === "ios" ? "iOS" : "Mobile";
  }
  if (/^(android|ios)\b/i.test(clean)) {
    return clean;
  }
  if (resolved === "android") return `Android ${clean}`;
  if (resolved === "ios") return `iOS ${clean}`;
  return clean;
}

export function getPlatformLabels(
  device?: Pick<ConnectedDeviceStatus, "platform"> | null
): PlatformLabels {
  const platform = resolvePeerPlatform(device);
  if (platform === "android") {
    return {
      platform,
      shortLabel: "Android",
      devicePhrase: "your Android phone",
      osLabel: "Android",
      uploadArrow: "Android → PC",
      downloadArrow: "PC → Android",
      dropReleaseLabel: "Release to send to Android",
      dropDescription:
        "Folders are automatically archived to .zip for easy saving on Android. Use the Android Share menu from any app to send files straight to this PC.",
      photosSubtitle: "Direct MediaStore stream over LAN — Photos & Videos (no cloud)",
      photosEmptyTitle: "Open Continuum on your Android phone",
      photosEmptyBody:
        "Grant Photos & Videos access once in Continuum for Android to browse albums and download full-resolution Photos and Videos directly over Wi-Fi.",
      photosBadgeInactive: "Open Android app for Photos",
      remoteAwaitingTitle: "Awaiting Android Connection",
      urlHandoffDescription:
        "Send any http:// or https:// link to open immediately on your Android phone, or share any link to Continuum from Android.",
      discoveryHint: "Shown in Android and iPhone local discovery list",
    };
  }
  if (platform === "ios") {
    return {
      platform,
      shortLabel: "iPhone",
      devicePhrase: "your iPhone",
      osLabel: "iOS",
      uploadArrow: "iPhone → PC",
      downloadArrow: "PC → iPhone",
      dropReleaseLabel: "Release to send to iPhone",
      dropDescription:
        "Folders are automatically archived to .zip for single-tap saving on iPhone. Use the iOS Share Sheet Extension to push files from any iPhone app straight to this PC.",
      photosSubtitle: "Direct PhotoKit stream over LAN — Photos, Videos & Live Photos (no iCloud)",
      photosEmptyTitle: "Open Continuum on your iPhone",
      photosEmptyBody:
        "Due to iOS sandbox rules, direct Photo Library streaming runs while Continuum is open in the foreground on your iPhone. Grant Photo Library access once, and every album—including Videos and Live Photos—appears here instantly without iCloud.",
      photosBadgeInactive: "Open iOS app for Photos",
      remoteAwaitingTitle: "Awaiting iPhone Connection",
      urlHandoffDescription:
        "Send any http:// or https:// link to open immediately on your iPhone, or trigger Open URL on Windows from iOS Shortcuts.",
      discoveryHint: "Shown in Android and iPhone local discovery list",
    };
  }
  return {
    platform,
    shortLabel: "Phone",
    devicePhrase: "your phone",
    osLabel: "Mobile",
    uploadArrow: "Phone → PC",
    downloadArrow: "PC → Phone",
    dropReleaseLabel: "Release to send to phone",
    dropDescription:
      "Folders are automatically archived to .zip for single-tap saving on your phone. Use the Share menu on Android or the iOS Share Sheet Extension to send files straight to this PC.",
    photosSubtitle: "Direct Photo Library stream over LAN — Photos, Videos & Live Photos (no cloud)",
    photosEmptyTitle: "Open Continuum on your phone",
    photosEmptyBody:
      "Pair an Android phone or iPhone and grant Photo Library access once to browse albums and download full-resolution Photos, Videos, and Live Photos directly over Wi-Fi.",
    photosBadgeInactive: "Open mobile app for Photos",
    remoteAwaitingTitle: "Awaiting Phone Connection",
    urlHandoffDescription:
      "Send any http:// or https:// link to open immediately on your connected phone, or share a link to Continuum from Android or iOS Shortcuts.",
    discoveryHint: "Shown in Android and iPhone local discovery list",
  };
}
