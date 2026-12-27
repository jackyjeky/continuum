# Continuum

**Apple Continuity for Windows, Android, and iPhone — 100% local-first, open-source, zero cloud.**

Connect your **Android phone** or **iPhone** to your **Windows PC** over local Wi-Fi with an authentic **Apple Human Interface Guidelines (HIG)** aesthetic — no Microsoft Account, no iCloud detour, no telemetry, and no OEM lock-in.

**[Download the latest release](https://github.com/jackyjeky/continuum/releases/latest)** · every release includes a unified `SHA256SUMS.txt` you can verify.

[![Build & Release Continuum](https://github.com/jackyjeky/continuum/actions/workflows/build.yml/badge.svg)](https://github.com/jackyjeky/continuum/actions/workflows/build.yml)
[![Latest release](https://img.shields.io/github/v/release/jackyjeky/continuum?label=release)](https://github.com/jackyjeky/continuum/releases)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)
![Windows](https://img.shields.io/badge/Windows-10%20%2F%2011%20x64-0078D6?logo=windows&logoColor=white)
![Android](https://img.shields.io/badge/Android-API%2026%2B-3DDC84?logo=android&logoColor=white)
![iOS](https://img.shields.io/badge/iOS-16%2B%20(AltStore%20%2F%20SideStore)-000000?logo=apple&logoColor=white)

---

## Why Continuum?

Microsoft Phone Link locks its best cross-device features behind Samsung/OEM partnerships or Microsoft Accounts on Android, and relies on Bluetooth + iCloud compromises on iOS. **Continuum** runs entirely on your local subnet with a single open wire protocol (`_continuum._tcp`): pair via QR code or 6-digit PIN and get native-feeling continuity across all three platforms.

### Core principles

- **100% local Wi-Fi.** Every packet stays inside your home or studio LAN — no cloud relay, no account, no analytics.
- **Original bytes.** Photos, Live Photos, videos, and folder archives transfer untouched without re-encoding.
- **Apple Continuity craft.** Translucent glass surfaces, hairline `0.5px` dividers, Light/Dark palettes, and `tabular-nums` telemetry across Windows, iOS, and Android.
- **Open & auditable.** Documented in [`docs/PROTOCOL.md`](docs/PROTOCOL.md) and benchmarked against Microsoft Phone Link in [`docs/BENCHMARK_PARITY.md`](docs/BENCHMARK_PARITY.md).

---

## Platform Feature Comparison

| Feature | Windows Desktop | Android Companion | iOS Companion *(no jailbreak)* |
| :--- | :---: | :---: | :---: |
| **Zero-Config Discovery & QR / PIN Pairing** | mDNS host + QR/PIN | `NsdManager` + CameraX QR | Bonjour + Camera QR |
| **Photo & Video Library Explorer** | Browse & batch save | `MediaStore` over LAN | `PhotoKit` + **Live Photo `.MOV`** |
| **AirDrop-Style File & Folder Transfer** | Drag & drop + 4 MiB chunks | `ACTION_SEND` / `SEND_MULTIPLE` | Share Sheet Extension |
| **Quick Chat (Offline LAN Notes & Attachments)** | iMessage-style tab | Compose thread | SwiftUI thread |
| **Universal Clipboard & URL Handoff** | Text + PNG (`arboard`) | 1-tap Send / Get + Share | 1-tap + **Apple Shortcuts** (`AppIntents`) |
| **PC Remote Trackpad, Keyboard & Media** | `enigo` + safety gates | Multi-touch haptic pad | Multi-touch haptic pad |
| **Notification Sync & Inline Reply** | Notifications panel | `NotificationListenerService` + `RemoteInput` | *Blocked by iOS sandbox* (use Bluetooth ANCS) |
| **SMS Inbox & Sender** | Two-pane SMS panel | `Telephony` + `SmsManager` | *Blocked by iOS sandbox* (use Bluetooth MAP) |
| **Live Screen Mirroring & Remote Touch** | Interactive MJPEG Mirror | `MediaProjection` + `AccessibilityService` | *Blocked by iOS sandbox* (use AirPlay / UxPlay) |
| **24/7 Background Persistence** | System tray daemon | `START_STICKY` FGS + Boot receiver | *Foreground socket only* (iOS suspends sockets) |

> See [`docs/BENCHMARK_PARITY.md`](docs/BENCHMARK_PARITY.md) for the full Microsoft Phone Link (Android vs iOS) side-by-side matrix and documented iOS workarounds.

---

## Quick-Start Installation

Download the artifacts from **[Releases → Latest](https://github.com/jackyjeky/continuum/releases/latest)**.

| Platform | Artifact | Requirements |
| :--- | :--- | :--- |
| **Windows** | `Continuum-Windows-x64.exe` *(NSIS)* or `Continuum-Windows-x64.msi` | Windows 10/11 (x64), WebView2 Runtime |
| **Android** | `Continuum-Android.apk` *(standard: photos, files, chat, clipboard, trackpad — no restricted permissions)* · `Continuum-Android-FullSMS.apk` *(adds SMS, notification sync/reply, screen mirroring + touch control — install via ADB)* | Android 8.0+ (API 26–35) |
| **iOS** | `Continuum-iOS-unsigned.ipa` | iOS 16+ via SideStore, AltStore, or Sideloadly |

**Verify downloads:**

```bash
# Linux / macOS / Git Bash
sha256sum -c SHA256SUMS.txt

# Windows PowerShell
Get-FileHash .\Continuum-Windows-x64.exe -Algorithm SHA256
```

### 1. Windows Setup
1. Run `Continuum-Windows-x64.exe` (recommended, per-user install) or `Continuum-Windows-x64.msi`.
2. Allow **Continuum** on **Private networks** when Windows Defender Firewall prompts.
3. Launch Continuum — a QR code and 6-digit PIN appear on the **Overview** screen.

### 2. Android Setup & Permissions
1. Install `Continuum-Android.apk` (allow *Install unknown apps* once in your browser or Files app).
2. Scan the QR code shown on Windows (or pick your PC under **Nearby Windows PCs**).
3. Open **Connect → Phone Link Services** and enable the capabilities you want:
   - **24/7 Background Service:** keeps the Wi-Fi link active after closing the app. Set Battery usage to **Unrestricted** in **Settings**.
   - **Notification Sync & Reply:** grant *Notification Access* to stream alerts and reply inline via `RemoteInput` (WhatsApp, Instagram, Telegram, etc.).
   - **SMS Inbox & Sender** *(FullSMS build only)*: Google Play Protect can block sideloaded apps that combine SMS permissions with notification/accessibility services, so the standard APK omits SMS, `NotificationListenerService`, and `AccessibilityService`. To get SMS, run `adb install Continuum-Android-FullSMS.apk` and grant *SMS* (and optional *Contacts*).
   - **Screen Mirroring & Remote Touch Control:** tap **Start** to approve `MediaProjection`, and enable *Continuum Touch Control* in Android **Accessibility** settings for clicks, swipes, navigation buttons, and typing.
   - **MediaStore Photo Bridge:** allow *Photos & Videos* so Windows **Photos** can browse Android albums directly over LAN.

### 3. iOS Sideloading (AltStore, SideStore & Sideloadly)
No Mac or paid Apple Developer account is required — GitHub Actions builds `Continuum-iOS-unsigned.ipa` automatically on `macos-15`.

- **SideStore (recommended — on-device Wi-Fi refresh):** Transfer `Continuum-iOS-unsigned.ipa` to your iPhone → open **SideStore → My Apps → `+`** → select the `.ipa` and sign with your Apple ID. Choose **Keep App Extensions** to enable the Share Sheet Extension (2 App IDs total; free Apple IDs refresh every 7 days).
- **AltStore:** Install **AltServer** on Windows with Apple's direct-download iTunes & iCloud, install AltStore, then import `Continuum-iOS-unsigned.ipa`.
- **Sideloadly:** Drag `Continuum-iOS-unsigned.ipa` into Sideloadly, enter your Apple ID, and click **Start**.

**First-launch iOS checklist:**
1. **Developer Mode (iOS 16+):** `Settings → Privacy & Security → Developer Mode → On` (reboot once).
2. **Trust certificate:** `Settings → General → VPN & Device Management → [Your Apple ID] → Trust`.
3. **Permissions:** Allow **Local Network**, **Photo Library (Full Access)**, and **Camera** (for QR pairing).
4. **Apple Shortcuts (`AppIntents`):** Bind *Open URL on Windows*, *Send Clipboard to Windows*, or *Control Windows PC* to Back Tap or the Action Button.

---

## FAQ & Troubleshooting

<details>
<summary>Why does Continuum use plain HTTP / WebSocket instead of HTTPS?</summary>

Continuum runs strictly on your local subnet with no public domain or certificate authority that sideloaded mobile apps can automatically trust. Pairing uses a 6-digit CSPRNG PIN (5-minute TTL, constant-time comparison, 5-attempt throttle) exchanged for a 256-bit bearer token, and uploaded filenames / handoff URLs are strictly validated. **Use Continuum only on trusted private home or studio Wi-Fi networks.**
</details>

<details>
<summary>My Android phone kills the background link on HyperOS / MIUI / One UI?</summary>

Open **Continuum → Settings → Battery Optimization → Unrestrict** (sets battery usage to *No restrictions*). On HyperOS/MIUI, also enable **Autostart** and lock Continuum in the Recents switcher so the `START_STICKY` foreground service stays alive.
</details>

<details>
<summary>Why aren't Notification Reply, SMS, and Remote Touch available on iOS?</summary>

Apple's iOS sandbox blocks third-party apps from reading system notifications, querying `sms.db`, injecting global touch events, or maintaining persistent background sockets without a jailbreak. Use Windows Bluetooth **ANCS/MAP** for basic iPhone alerts/SMS and an AirPlay receiver like **UxPlay** for view-only iPhone mirroring.
</details>

<details>
<summary>How do Android Screen Mirroring and Remote Touch work?</summary>

Android streams JPEG frames from `MediaProjection` using a compact 10-byte `CMIR` binary WebSocket header (`width`, `height`, `rotation` + JPEG payload). Windows serves those frames locally over `GET /api/v1/mirror/stream` (MJPEG, authenticated with a session-scoped token) and sends normalized `(0.0..1.0)` tap, long-press, swipe, nav, and text actions back to `ContinuumAccessibilityService`.
</details>

---

## Architecture

```mermaid
flowchart LR
    subgraph Android["Android Companion (Kotlin · Compose · API 26+)"]
        AUI["Connect · Messages · Transfers · Remote · Settings"]
        AFGS["24/7 FGS · Notif Reply · SMS · Mirror · Accessibility"]
        AMS["MediaStore + Embedded HTTP Media Server"]
    end

    subgraph iPhone["iPhone Companion (SwiftUI · iOS 16+)"]
        IUI["Connect · Messages · Transfers · Remote · Settings"]
        IPK["PhotoKit + NWListener Media Server"]
        ISH["Share Extension & AppIntents"]
    end

    subgraph LAN["Local Wi-Fi (_continuum._tcp)"]
        MDNS["mDNS / Bonjour / NsdManager"]
        WS["Authenticated JSON + Binary CMIR WebSocket"]
        HTTP["REST · 4 MiB Chunked Streams · Media Proxy"]
    end

    subgraph Windows["Windows Desktop (Tauri v2 · Rust + React)"]
        AX["Axum 0.8 Server · MJPEG Stream · Tray"]
        OS["arboard Clipboard · enigo Input/Media/Power"]
        UI["React 19 · Tailwind v4 · Framer Motion"]
    end

    AUI <--> WS
    AFGS <--> WS
    AMS --> HTTP
    IUI <--> WS
    IPK --> HTTP
    ISH --> HTTP
    MDNS --- AX
    WS <--> AX
    HTTP <--> AX
    AX --- OS
    AX <--> UI
```

- **[Local LAN Wire Protocol Specification → `docs/PROTOCOL.md`](docs/PROTOCOL.md)**
- **[Microsoft Phone Link Parity Benchmark → `docs/BENCHMARK_PARITY.md`](docs/BENCHMARK_PARITY.md)**

---

## Repository Structure

```text
continuum/
├── windows-client/
│   ├── src/                      # React 19 + TypeScript + Tailwind v4 + Framer Motion
│   └── src-tauri/                # Tauri v2 + Rust (Axum 0.8, mdns-sd, enigo, arboard, zip)
├── android-app/
│   ├── gradlew                   # Gradle 8.9 wrapper
│   └── app/                      # Kotlin + Compose + Material 3 (NotificationListener,
│                                 # SmsRepository, MediaProjection, Accessibility, 24/7 FGS)
├── ios-app/
│   ├── project.yml               # XcodeGen manifest (Main App + Share Sheet Extension)
│   ├── Shared/                   # Protocol models, App Group store, Bonjour, HTTP client
│   ├── Continuum/                # SwiftUI app, PhotoKit, NWListener, AppIntents
│   └── ContinuumShareExtension/  # Native iOS Share Sheet Extension
├── docs/
│   ├── BENCHMARK_PARITY.md       # Phone Link (Android vs iOS) benchmark & parity matrix
│   └── PROTOCOL.md               # v1.2 REST, WebSocket, Quick Chat, Notif, SMS & CMIR spec
├── .github/workflows/build.yml   # Multi-platform CI + GitHub Releases + SHA256SUMS.txt
├── LICENSE                       # MIT License
└── README.md
```

---

## Build from Source

### Windows Client (`windows-client/`)
Prerequisites: **Node.js 22+**, **Rust stable**, WebView2 Runtime & MSVC Build Tools on Windows (or `libwebkit2gtk-4.1-dev libappindicator3-dev librsvg2-dev patchelf libgtk-3-dev libsoup-3.0-dev` on Linux).

```bash
cd windows-client
npm ci
npm run typecheck
npm run build

# Rust backend checks & tests
cd src-tauri
cargo clippy --tests -- -D warnings
cargo test

# Dev server / installers
cd ..
npx tauri dev
npx tauri build --bundles msi,nsis
```

### Android Companion (`android-app/`)
Prerequisites: **JDK 17+** and Android SDK (`platforms;android-35`, `build-tools;35.0.0`).

```bash
cd android-app
./gradlew testStandardDebugUnitTest assembleStandardRelease assembleFullRelease
# Standard APK: app/build/outputs/apk/standard/release/app-standard-release.apk
# FullSMS APK:  app/build/outputs/apk/full/release/app-full-release.apk
# (tasks: assembleStandardRelease assembleFullRelease). Release builds are signed with the private key from GitHub Secrets (KEYSTORE_FILE/KEYSTORE_PASSWORD/KEY_ALIAS/KEY_PASSWORD env vars);
# local builds fall back to the debug key.
```

### iOS Companion (`ios-app/`)
Prerequisites: **macOS** with **Xcode 16+** and **XcodeGen** (`brew install xcodegen`).

```bash
cd ios-app
xcodegen generate
open Continuum.xcodeproj
```
Select your Personal Team in **Signing & Capabilities** for both `Continuum` and `ContinuumShareExtension`, adjust the bundle identifier if needed, and build/run on device.

---

## Security & Privacy

- **Zero external traffic:** No cloud endpoints, analytics, or crash telemetry.
- **Revocable pairing:** 6-digit CSPRNG PIN (5-min TTL, constant-time compare, 5-attempt / 60s throttle) exchanged for a 256-bit bearer token stored locally. Unpairing revokes the token and closes the WebSocket immediately.
- **Strict input guards:** Upload filenames strip traversal paths and reserved Windows names; URL handoff allows only `http://` and `https://`; remote Windows chat attachment paths are always resolved server-side from verified transfer records; mobile media proxy requests connect only to the currently authenticated paired device IP and advertised port.
- **Safety gates:** Remote Windows **Lock** and **Sleep** are disabled by default until explicitly enabled in Desktop Settings.

---

## License

[MIT](LICENSE) © 2026 jackyjeky
