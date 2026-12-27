# micOwireless

Open-source wireless microphone system inspired by WoMIC, featuring native Kotlin Android capture, Rust/Tauri Windows receiver, Opus/PCM16 codecs, identity-based QR pairing with multi-interface auto-discovery, Desktop network interface binding, and `ChaCha20-Poly1305` encryption.

<p align="left">
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.micowireless.micowireless_mobile%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fpimentelleo%2FmicOwireless%22%2C%22author%22%3A%22pimentelleo%22%2C%22name%22%3A%22MicOWireless%22%7D">
    <img src="https://img.shields.io/badge/Obtainium-Load%20App%20(1--Tap)-6A1B9A?style=for-the-badge&logo=android&logoColor=white" alt="Open and Install in Obtainium" />
  </a>
  <a href="https://github.com/pimentelleo/micOwireless/releases/latest">
    <img src="https://img.shields.io/badge/Android%20APK-Latest-2E7D32?style=for-the-badge&logo=android&logoColor=white" alt="Download Android APK" />
  </a>
  <a href="https://github.com/pimentelleo/micOwireless/releases/latest">
    <img src="https://img.shields.io/badge/Windows%20Desktop-Latest-0078D4?style=for-the-badge&logo=windows&logoColor=white" alt="Download Windows Desktop" />
  </a>
  <a href="https://github.com/pimentelleo/micOwireless/releases/latest">
    <img src="https://img.shields.io/badge/GitHub-Latest%20Release-24292F?style=for-the-badge&logo=github&logoColor=white" alt="Latest Release" />
  </a>
</p>

## Key features

- **Two apps working together:** Android (microphone sender, 100% native Kotlin) + Windows (audio receiver, Rust + Tauri v2 + React).
- **Opus & PCM16 codecs:** Low-bandwidth `Opus` (32 / 64 / 96 / 128 kbps) via native Android `MediaCodec` and pure-Rust `rusty-opus` decoder with PLC (automatic fallback to `PCM16` on Android 9).
- **Paired Computers (WhatsApp-style multi-PC):** Pair one or more PCs via QR Code (`host_id` + HMAC-SHA256 authenticated multi-interface discovery). No IP or Discover button on the home screen — Android automatically connects to whichever paired PC is online (across Wi-Fi, USB Tethering, or Android Wi-Fi Hotspot), and refuses to guess if 2+ paired PCs are online unless you picked a **Preferred (★)** computer.
- **Smart Quick Settings Tile:** 1-tap start/stop from the Android Quick Settings shade that automatically connects to the online (or preferred) paired computer.
- **Desktop Network Interface selection:** Pin the receiver to a specific interface (`Interface [IP]`) to bypass corporate full-tunnel VPNs, or leave on **Automatic**.
- **Hidden Manual Connection:** Manual IP/Port/Pair Code configuration is tucked away under Android **Advanced** and Desktop **Settings** for special cases (e.g. VPN/Tailscale or devices without a camera).
- **End-to-end encryption:** Optional `ChaCha20-Poly1305` AEAD using a persisted pairing code (or instant **QR Code pairing**).
- **Product polish:**
  - Persistent settings, single-instance guard, system tray, minimize-to-tray, and Windows autostart.
  - Real-time **VU meter**, **Mute** (Desktop, tray, Android UI, notification action, Quick Settings Tile), and **Gain** (`0%–200%`).
  - Automatic output resampling (`44.1 / 48 / 96 kHz`) and true **Stereo** passthrough.
  - Automatic virtual audio cable detection + 1-click **VB-CABLE** setup helper (credits VB-Audio donationware at [vb-cable.com](https://vb-audio.com/Cable/)).
  - Windows Firewall diagnostics with 1-click Admin rule helper.
  - **Auto / Light / Dark Mode** and **PT-BR / EN** localization on both apps.
  - Automatic **pause/resume on incoming phone calls** (`AudioFocus`) and resilient foreground service (`START_STICKY`, WakeLock, Wi-Fi Low-Latency lock).
  - Signed Desktop auto-updater (GitHub Releases builds) + separate manual Microsoft Store MSIX build mode (`--features ms-store`, see [docs/MICROSOFT_STORE.md](docs/MICROSOFT_STORE.md)).

## User quick start (Windows + Android together)

Download the latest release from [GitHub Releases](https://github.com/pimentelleo/micOwireless/releases):
- Windows installer: `.msi` or `.exe` (includes signed auto-updater)
- Windows portable: `.zip` (extract and run)
- Android APK: `.apk` (or use Obtainium below)
- Integrity checksums: `SHA256SUMS.txt`

### Obtainium (recommended for Android auto-updates)

- **Quick install:** [**Open & Install MicOWireless in Obtainium (1-tap)**](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.micowireless.micowireless_mobile%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fpimentelleo%2FmicOwireless%22%2C%22author%22%3A%22pimentelleo%22%2C%22name%22%3A%22MicOWireless%22%7D)

[![Get it on Obtainium](assets/badge-obtainium.png)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.micowireless.micowireless_mobile%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fpimentelleo%2FmicOwireless%22%2C%22author%22%3A%22pimentelleo%22%2C%22name%22%3A%22MicOWireless%22%7D)

- Optional certificate pinning (SHA-256 fingerprint):
  `A4:B4:06:6D:A3:39:AA:5E:A1:8F:2E:B7:C4:5F:1D:E8:75:1B:E8:A6:DB:37:96:F9:DD:C3:B7:FB:82:8B:79:4D`

### Virtual microphone (VB-CABLE)

To route phone audio into Discord, Meet, Zoom, Teams, or OBS without speaker feedback, Windows requires a virtual audio cable.
- On launch, **micOwireless Desktop** automatically detects existing virtual cables (`CABLE Input`, VoiceMeeter, etc.).
- If none is found, click **Install VB-CABLE (Admin)** inside the app (or download directly from [vb-cable.com](https://vb-audio.com/Cable/)). VB-CABLE is free donationware developed by **VB-Audio**.

### Pairing & streaming

1. On Desktop, optionally choose a **Network Interface** (`Interface [IP]`) if you use a corporate VPN or multiple adapters, then click **Start Receiver**.
2. Click **Show QR Code** on Desktop and tap **Pair PC (QR)** inside **Paired Computers** on Android. Repeat on any additional PCs you use (e.g. Home + Work).
3. Tap **Start Streaming** (or tap the **micOwireless Quick Settings Tile**). Android naturally finds your online paired PC across Wi-Fi, **USB Tethering**, or **Wi-Fi Hotspot** — and if multiple paired PCs are online at once, it connects only to the one you selected or marked as **Preferred (★)**.
4. In Discord / OBS / Meet, select **CABLE Output** (or your virtual cable output) as your microphone input.

## Repository layout & docs

- `mobile/` — Native Kotlin Android app (Material 3 DayNight XML, `StreamForegroundService`, `OpusAudioEncoder`, `DesktopDiscovery`, `QrScanActivity`, `StreamTileService`)
- `desktop/` — Tauri v2 app (Rust backend with `rusty-opus` + `cpal` + UDP + React/TypeScript UI)
- `desktop/msstore/` — Manual Microsoft Store MSIX packaging script (`--features ms-store`, no self-updater)
- `docs/RELEASE.md`, `docs/MICROSOFT_STORE.md`, `docs/E2E_VALIDATION_MATRIX.md`, `docs/SIGNPATH_READINESS.md`
- `PRIVACY_POLICY.md`, `CODE_SIGNING_POLICY.md`

## Protocol (`mow2` v2)

- 28-byte little-endian header: `"MOW2"`, version `2`, flags (`0x01` encrypted), `u16` payload len, `u32` seq, `u64` session ID, `u32` sample rate (`48000`), `u16` channels (`1`/`2`), `u16` payload format (`1` = PCM16, `2` = Opus).
- Optional AEAD encryption: `ChaCha20-Poly1305`, key = `SHA-256(pair_code.trim())`, 12-byte nonce = `session_id LE || seq LE`, AAD = 28-byte header.
- Transport & discovery: UDP audio on `port` (optionally bound to the chosen interface IP) + UDP discovery/heartbeat on `port + 1` with `host_id` matching and HMAC-SHA256 challenge-response proof (`mow2-discover-v1|<host_id>|<port>|<nonce>`).

## Development checks

```powershell
# Desktop frontend
cd desktop && npm install && npm run build

# Desktop Rust backend
cd desktop\src-tauri && cargo check && cargo test

# Android Kotlin
cd mobile && .\gradlew.bat testDebugUnitTest assembleDebug
```
