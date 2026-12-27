# E2E Validation Matrix (v0.9.0 RC → v1.0.0)

| Scenario | Method | Result |
| --- | --- | --- |
| Rust backend protocol parsing (PCM16 plain/encrypted & 60 ms stereo) | `cargo test` (`parse_plain_packet`, `parse_encrypted_packet`, `parse_large_60ms_stereo_packet`) | ✅ Pass |
| Opus encode/encrypt/decrypt/decode + PLC roundtrip | `cargo test` (`opus_roundtrip_encrypted_mow2_packet`) | ✅ Pass |
| HMAC-SHA256 discovery proof parity (Rust ↔ Kotlin) | `cargo test` (`discovery_proof_hmac_matches_known_vector`) + `Mow2ProtocolTest` | ✅ Pass |
| Identity-filtered discovery, preferred IP & bidirectional heartbeat RTT | `cargo test` (`discovery_responder_replies`, `discovery_responder_handles_ping_pong_and_rtt`) | ✅ Pass |
| Network interface resolution (`auto`, match, missing error) | `cargo test` (`resolve_interface_ipv4_handles_auto_and_missing`) | ✅ Pass |
| Jitter/loss/wraparound handling | `cargo test` (`jitter_buffer_*`) | ✅ Pass |
| Audio resampling & true stereo preservation | `cargo test` (`resampler_preserves_stereo_and_converts_rates`) | ✅ Pass |
| Virtual audio (VB-CABLE) & firewall classification + reason codes | `cargo test` (`classify_virtual_audio_devices_*`, `firewall_status_includes_reason_codes`) | ✅ Pass |
| Desktop settings persistence (`host_id`, `selected_interface`, defaults) | `cargo test` (`desktop_settings_roundtrip_and_defaults`) | ✅ Pass |
| Desktop `ms-store` feature compilation (no self-updater) | `cargo check --features ms-store` | ✅ Pass |
| Android unit tests (protocol, Opus framing, HMAC proof, QR identity, directed broadcast, mic labels, VU meter, discovery/ping) | `.\gradlew.bat testDebugUnitTest` | ✅ Pass |
| Physical phone ↔ Windows validation (v1.0.0 gate) | Manual device run below | ⏳ Pending operator run |

## Manual physical run checklist before tagging `v1.0.0`

1. **Auto-updater (GitHub build):** upgrade Desktop from `v0.8.0` → `v0.9.0` and confirm clean relaunch.
2. **Single-instance & Tray:** close window (`X` minimizes to tray), launch shortcut again, confirm existing window focuses without opening a second instance; test **Start with Windows**.
3. **QR Code Pairing with Identity:** scan Desktop QR code from Android (test both Light and Dark themes, PT-BR and EN) and verify the paired PC chip appears.
4. **Network Interface Selection (VPN scenario):** on Desktop, pick a specific `Interface [IP]` (e.g., Wi-Fi or Ethernet) while a VPN is active; verify receiver binds strictly to that IP, replies come from it, and audio arrives cleanly.
5. **Cross-Network Auto-Reconnect (Wi-Fi / USB Tethering / Hotspot):** after pairing once, switch between home Wi-Fi, **USB Tethering**, and **Android Wi-Fi Hotspot** (with firewall allowing Public profile) and verify Android rediscovers the paired PC and reconnects automatically without re-entering IP or re-scanning QR.
6. **Opus over UDP:** stream Opus (64 kbps default) into VB-CABLE and test in Discord / OBS / Meet; confirm clean pitch at 44.1 / 48 kHz, **VU meter**, **Mute** (Desktop, Tray, Android, Notification, Quick Settings Tile), and **Gain**.
7. **VB-CABLE Assistant:** test detection/auto-selection and verify the default-output warning + Sound Settings shortcut if Windows switches playback device.
8. **Background & Phone Call Resilience:** stream 15–30 min with screen off; place/receive a phone call to verify automatic pause/resume (`AudioFocus`); switch Bluetooth mic; close Desktop to verify "Desktop unreachable" alert and automatic reconnection when reopened.
