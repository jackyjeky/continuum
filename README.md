# Continuum

**Apple Continuity for iPhone, Android ↔ Windows — 100% Local-First, Open-Source, Zero Cloud.**

Continuum connects your iPhone, Android phone, and Windows PC over your local Wi-Fi network with an authentic **Apple Human Interface Guidelines (HIG)** aesthetic — no Microsoft Account, no iCloud detour, no telemetry, and no OEM lock-in.

- **[Phone Link Feature Parity Benchmark → `docs/BENCHMARK_PARITY.md`](docs/BENCHMARK_PARITY.md)**
- **[Local LAN Wire Protocol Specification → `docs/PROTOCOL.md`](docs/PROTOCOL.md)**

---

## Architecture Overview

```mermaid
flowchart LR
    subgraph iPhone["iPhone Companion (SwiftUI · iOS 16+)"]
        UI["Connect · Messages · Transfers · Remote · Settings"]
        PK["PhotoKit + NWListener Media Server"]
        SH["Share Sheet Extension"]
        AI["AppIntents / Apple Shortcuts"]
    end

    subgraph Android["Android Companion (Kotlin · Compose · API 26+)"]
        AUI["Connect · Messages · Transfers · Remote · Settings"]
        MS["MediaStore + Embedded HTTP Media Server"]
        ASH["ACTION_SEND / SEND_MULTIPLE Share Sheet"]
    end

    subgraph LAN["Local Wi-Fi Subnet (_continuum._tcp)"]
        MDNS["mDNS / Bonjour / NsdManager Discovery"]
        WS["Authenticated WebSocket + REST"]
        HTTP["Chunked Streams & Media Proxy"]
    end

    subgraph Windows["Windows Client (Tauri v2 · Rust + React)"]
        AX["Axum 0.8 Local Server & Tray"]
        CB["arboard Clipboard Sync"]
        EN["enigo Input / Media / Power"]
        FE["React 19 · Tailwind v4 · Framer Motion"]
    end

    UI <--> WS
    PK --> HTTP
    SH --> HTTP
    AI --> WS
    AUI <--> WS
    MS --> HTTP
    ASH --> HTTP
    MDNS --- AX
    WS <--> AX
    HTTP <--> AX
    AX --- CB
    AX --- EN
    AX <--> FE
```

---

## Features

### Group A — Included in Continuum (Surpassing iOS Phone Link & Cross-Platform)

| Capability | Highlights |
| :--- | :--- |
| **Zero-Config Discovery & Pairing** | Bonjour / mDNS / Android `NsdManager` (`_continuum._tcp`) auto-discovery + scannable QR code or 6-digit PIN handshake (5-min TTL, constant-time compare, 5-attempt rate limit). |
| **Quick Chat (Local Offline Messaging)** | iMessage-style **Messages** tab across Windows, iOS, and Android with clickable URLs, inline image/file attachments (reusing chunked transfer endpoints), delivery acks, history sync on connect, local persistence, and one-tap Copy / Save actions. |
| **Android Notification Sync & Inline Reply** | Live `NotificationListenerService` streaming with app filter pills, app icons, dismiss-on-phone, and `RemoteInput` replies for WhatsApp, Instagram, Telegram, and more directly from Windows **Notifications**. |
| **Android SMS Inbox & Sender** | Read & search `Telephony` conversations, receive live incoming texts via `BroadcastReceiver` + `ContentObserver`, and send single/multipart SMS via `SmsManager` from Windows **SMS**. |
| **Android Screen Mirroring & Remote Touch** | Live `MediaProjection` binary (`CMIR`) → local MJPEG stream in Windows **Mirror** with `AccessibilityService` click, long-press, drag/scroll-to-swipe, global nav actions (`Back`, `Home`, `Recents`, `Shade`, `Lock`), and focused text typing. |
| **24/7 Persistent Foreground Service** | `START_STICKY` Android service (`dataSync` + dynamic `mediaProjection` promotion) with `BOOT_COMPLETED` auto-restart keeps notifications, SMS, photos, and transfers online in the background. |
| **Direct Photo, Video & Live Photo Explorer** | Browse iOS Smart/User Albums (`PhotoKit`) or Android buckets (`MediaStore`) directly over LAN — **no 2,000-photo limit, no iCloud needed**, with inline Live Photo `.MOV` playback on iOS. |
| **AirDrop-Style File & Folder Transfer** | Bi-directional drag-and-drop canvas, automatic folder-to-`.zip` archiving, resumable **4 MiB chunked HTTP streaming** with SHA-256 verification, radial progress rings, live MB/s + ETA, plus native **iOS Share Sheet Extension** and **Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE`** share targets. |
| **Universal Clipboard & URL Handoff** | Two-way text & PNG image clipboard sync with echo suppression, plus `Open URL on Windows` via **iOS `AppIntents`** (Shortcuts / Action Button / Back Tap) and **Android Share Sheet**. |
| **PC Remote Trackpad, Keyboard & Media** | Low-latency WebSocket trackpad (1-finger move/tap, 2-finger right-click/scroll, drag lock, haptics), inline keyboard + modifier keys, Windows media/volume controls, and safety-gated Lock/Sleep controls. |
| **Live Device Telemetry** | Translucent macOS-style sidebar status pill showing dynamic `iOS` / `Android` device badge, battery %, charging state, Wi-Fi indicator, and ping/pong RTT latency. |

### Group B — iOS Sandbox Boundaries (Workarounds Documented)

Apple's iOS sandbox restricts third-party apps from remote touch injection, reading `sms.db`, running 24/7 background sockets, routing cellular HFP calls, or toggling Personal Hotspot. See [`docs/BENCHMARK_PARITY.md`](docs/BENCHMARK_PARITY.md#4-group-b--ios-sandbox-boundaries--closest-native-workarounds) for the full analysis and recommended native workarounds (e.g., **UxPlay** AirPlay receiver for view-only screen mirroring, native **Windows Bluetooth MAP/HFP** pairing for SMS/calls, and **Apple Shortcuts**).

---

## Repository Structure

```text
continuum/
├── docs/
│   ├── BENCHMARK_PARITY.md       # Microsoft Phone Link (Android vs iOS) benchmark & parity matrix
│   └── PROTOCOL.md               # v1.2 REST, WebSocket, Quick Chat, Notif, SMS, CMIR Mirror spec
├── windows-client/
│   ├── src/                      # React 19 + TypeScript + Tailwind v4 + Framer Motion (Apple HIG UI)
│   │                             # incl. NotificationsView, SmsView, MirrorView, ChatView
│   └── src-tauri/                # Tauri v2 + Rust (Axum 0.8, MJPEG stream, mdns-sd, enigo, arboard)
├── ios-app/
│   ├── project.yml               # XcodeGen manifest (Main App + Share Sheet Extension)
│   ├── Shared/                   # Protocol models, App Group store, BonjourBrowser, HTTP client
│   ├── Continuum/                # SwiftUI app (incl. ChatView), PhotoKit, NWListener, AppIntents
│   └── ContinuumShareExtension/  # Native iOS Share Sheet Extension
├── android-app/
│   ├── gradlew                   # Gradle 8.9 wrapper
│   └── app/                      # Kotlin + Jetpack Compose + Material 3 (NotificationListener,
│                                 # SmsRepository, MediaProjection, Accessibility, 24/7 FGS, MediaStore)
└── .github/workflows/
    └── build.yml                 # Builds Windows .exe/.msi + unsigned iOS .ipa + Android .apk
```

---

## Windows Installation & Local Development

### Pre-Built Installer
Download the latest `.exe` (NSIS) or `.msi` installer from **GitHub Releases** (or Actions artifacts on `main`).

### Build From Source
Prerequisites:
- **Node.js 22+** & `npm`
- **Rust stable** (`rustup`)
- On Windows: **WebView2 Runtime** & **MSVC Build Tools**
- On Linux dev/CI: `libwebkit2gtk-4.1-dev libappindicator3-dev librsvg2-dev patchelf libgtk-3-dev libsoup-3.0-dev`

```bash
cd windows-client
npm install
npm run typecheck
npm run build

# Run Rust backend unit & integration tests
cd src-tauri
cargo test

# Run desktop app in development or package Windows installers
cd ..
npx tauri dev
npx tauri build --bundles msi,nsis
```

---

## Android Installation & Local Build

Download **`Continuum-android.apk`** (and `Continuum-android.apk.sha256`) from **GitHub Releases** or the `continuum-android-apk` Actions artifact. The release APK is signed with a debug key so it can be sideloaded directly on Android 8.0+ (API 26–35) without Play Store setup.

### Build From Source
Prerequisites: **JDK 17+** and Android SDK (`platforms;android-35`, `build-tools;35.0.0`).

```bash
cd android-app
./gradlew testDebugUnitTest assembleRelease
# Output: app/build/outputs/apk/release/app-release.apk
```

### First-Launch Android Permissions Checklist
1. **Install Unknown Apps:** Allow your browser or Files app to install `Continuum-android.apk`.
2. **Photos & Videos (`READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO`):** Allow on the Connect tab so Windows `Photos` can browse Android albums directly over Wi-Fi.
3. **Camera:** Allow once when scanning the Windows QR pairing code.
4. **Share Sheet:** Share any file, photo, video, link, or text snippet from any Android app and choose **Continuum** to send straight to Windows.

---

## iOS Sideloading Guide (AltStore, SideStore & Sideloadly)

No Mac or paid Apple Developer account is required — GitHub Actions builds an unsigned **`Continuum-unsigned.ipa`** on `macos-15` automatically.

### Option A: SideStore (Recommended — On-Device Wi-Fi Refresh)
1. Download `Continuum-unsigned.ipa` from **GitHub Releases** (or the `continuum-ios-unsigned-ipa` Actions artifact).
2. Transfer the `.ipa` to your iPhone (Files app / iCloud Drive / LocalSend).
3. Open **SideStore** → **My Apps** → tap **`+`** → pick `Continuum-unsigned.ipa`.
4. Sign with your Apple ID. Free Apple IDs keep apps signed for **7 days** and allow **3 active sideloaded apps**; Continuum uses **2 App IDs** (Main App + Share Sheet Extension).
   > **Tip:** If your free Apple ID hits the 10 weekly App ID limit or AltStore/SideStore prompts about extensions, choose **Keep App Extensions** to enable the Share Sheet Extension (recommended) or remove it to use just 1 App ID.

### Option B: AltStore
1. Install **AltServer** on Windows with Apple's direct-download iTunes & iCloud installers.
2. Connect your iPhone and install **AltStore** via AltServer tray menu.
3. Import `Continuum-unsigned.ipa` in **AltStore → My Apps → `+`**. AltStore refreshes over Wi-Fi automatically when AltServer is running.

### Option C: Sideloadly (Windows USB/Wi-Fi)
1. Install **Sideloadly** along with official iTunes/iCloud.
2. Drag `Continuum-unsigned.ipa` into Sideloadly, enter your Apple ID, select your iPhone, and click **Start**.

### First-Launch iOS Permissions Checklist
1. **Developer Mode (iOS 16+):** `Settings → Privacy & Security → Developer Mode → On` (reboot once).
2. **Trust Developer Certificate:** `Settings → General → VPN & Device Management → [Your Apple ID] → Trust`.
3. **Local Network:** Tap **Allow** when prompted so Bonjour (`_continuum._tcp`) discovers your Windows PC.
4. **Photo Library:** Choose **Full Access** so Windows can browse all albums, Videos, and Live Photos directly over LAN.
5. **Camera:** Allow once if pairing via QR code scan.
6. **Apple Shortcuts (`AppIntents`):** Open the **Shortcuts** app → search **Continuum** to bind *Open URL on Windows*, *Send Clipboard to Windows*, or *Control Windows PC* to Back Tap, Action Button, or Share Sheet automations.

### Building iOS Locally on macOS
```bash
brew install xcodegen
cd ios-app
xcodegen generate
open Continuum.xcodeproj
```
Select your Personal Team in **Signing & Capabilities** for both `Continuum` and `ContinuumShareExtension`, customize the bundle identifier if needed, and run on your iPhone.

---

## Security & Privacy

- **100% Local Network:** Zero external servers, analytics, or cloud relays.
- **Authenticated Sessions:** 6-digit CSPRNG pairing PIN (5-minute TTL, constant-time compare, 5 attempts / 60s throttle) exchanged for a revocable 256-bit bearer token.
- **Hardened Endpoints:** Uploaded filenames are stripped of traversal segments and Windows reserved device names; URL handoffs accept only `http://` and `https://`; the Windows mobile media proxy connects exclusively to the currently authenticated paired phone peer IP and advertised `mediaPort`.
- **Safety Gates:** Remote Windows `Lock` and `Sleep` are **disabled by default** and require an explicit opt-in toggle in Desktop Settings.
- **Trusted Wi-Fi Notice:** Because sideloaded iOS apps cannot trust custom root CAs automatically, Continuum v1 uses plain LAN HTTP/WebSocket authenticated with bearer tokens. **Only use Continuum on trusted private home or studio Wi-Fi networks.**

---

## License

MIT License. See individual source headers for details.
