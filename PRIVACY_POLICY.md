# Privacy policy

## Core statement

This program will not transfer any information to other networked systems unless specifically requested by the user or the person installing or operating it.

## What the apps do

1. **Audio streaming (local only):** Streams microphone audio from the Android app to the Windows Desktop app over your local network (Wi-Fi, USB Tethering, or Android Wi-Fi Hotspot via UDP) only when the user starts streaming. Audio is optionally encrypted end-to-end with `ChaCha20-Poly1305` (supports `Opus` and `PCM16`).
2. **LAN discovery & heartbeat:** Sends local UDP discovery broadcasts and lightweight ping/pong heartbeats (using a random `host_id` and HMAC-SHA256 challenge-response proof) solely to reconnect your paired phone and PC across local networks and display round-trip latency.
3. **Camera permission (Android):** Used exclusively on-device to scan the pairing QR code displayed by micOwireless Desktop. No images or video frames are saved or transmitted.
4. **Bluetooth permission (Android):** Used solely to list and route audio from connected Bluetooth headsets/microphones when selected by the user.
5. **No telemetry or ads:** Neither app includes cloud telemetry, analytics, crash-tracking SDKs, advertising SDKs, or background uploads of microphone audio.

## External services

1. **Updates (GitHub Releases builds only):** The public GitHub Releases build of micOwireless Desktop checks `latest.json` on GitHub Releases to notify and install signed updates. (Manual Microsoft Store MSIX builds disable this self-updater and rely exclusively on the Microsoft Store.)
2. **Optional third-party components:** **VB-CABLE** (from `vb-audio.com`) is downloaded and installed only when explicitly requested by the user.
3. **Android updates:** Distributed via signed APK releases on GitHub Releases (compatible with Obtainium).

## Local storage

- Preferences (port, output device, network interface, persistent random PC `host_id`, paired computers list and preferred PC, pair code, theme, language, codec, and tuning settings) are stored locally on-device (`settings.json` / Android `SharedPreferences`).

## Data control

1. Users can stop streaming or mute the microphone at any time from either app, the Android persistent notification, the Quick Settings Tile, or the Windows system tray.
2. Users can uninstall both apps using standard platform uninstall flows.
