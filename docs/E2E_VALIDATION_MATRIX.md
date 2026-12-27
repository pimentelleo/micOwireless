# E2E Validation Matrix (v0.8.0 RC → v1.0.0)

| Scenario | Method | Result |
| --- | --- | --- |
| Rust backend protocol parsing (PCM16 plain/encrypted & 60 ms stereo) | `cargo test` (`parse_plain_packet`, `parse_encrypted_packet`, `parse_large_60ms_stereo_packet`) | ✅ Pass |
| Opus encode/encrypt/decrypt/decode + PLC roundtrip | `cargo test` (`opus_roundtrip_encrypted_mow2_packet`) | ✅ Pass |
| TCP USB framing (`wrap_tcp_frame` / `read_tcp_frame`) | `cargo test` (`tcp_frame_encoding_and_decoding`) + `Mow2ProtocolTest` | ✅ Pass |
| Discovery & bidirectional heartbeat RTT | `cargo test` (`discovery_responder_replies`, `discovery_responder_handles_ping_pong_and_rtt`) | ✅ Pass |
| Jitter/loss/wraparound handling | `cargo test` (`jitter_buffer_*`) | ✅ Pass |
| Audio resampling & true stereo preservation | `cargo test` (`resampler_preserves_stereo_and_converts_rates`) | ✅ Pass |
| Virtual audio (VB-CABLE) & firewall classification + reason codes | `cargo test` (`classify_virtual_audio_devices_*`, `firewall_status_includes_reason_code_and_adb_parser`) | ✅ Pass |
| Desktop settings persistence & defaults | `cargo test` (`desktop_settings_roundtrip_and_defaults`) | ✅ Pass |
| Desktop `ms-store` feature compilation (no self-updater) | `cargo check --features ms-store` | ✅ Pass |
| Android unit tests (protocol, Opus framing, QR parser, mic labels, VU meter, discovery/ping) | `.\gradlew.bat testDebugUnitTest` | ✅ Pass |
| Physical phone ↔ Windows validation (v1.0.0 gate) | Manual device run below | ⏳ Pending operator run |

## Manual physical run checklist before tagging `v1.0.0`

1. **Auto-updater (GitHub build):** upgrade Desktop from `v0.7.0` → `v0.8.0` and confirm clean relaunch.
2. **Single-instance & Tray:** close window (`X` minimizes to tray), launch shortcut again, confirm existing window focuses without opening a second instance; test **Start with Windows**.
3. **QR Code Pairing:** scan Desktop QR code from Android (test both Light and Dark themes, PT-BR and EN).
4. **Opus over Wi-Fi:** stream Opus (64 kbps default) into VB-CABLE and test in Discord / OBS / Meet; confirm clean pitch at 44.1 / 48 kHz, **VU meter**, **Mute** (Desktop, Tray, Android, Notification, Quick Settings Tile), and **Gain**.
5. **USB Cable Mode:** enable USB Debugging, click **Connect via USB (ADB)** on Desktop, switch Android to **USB (Cable)**, verify low-latency audio & ping readout. Also test USB Tethering fallback if desired.
6. **VB-CABLE Assistant:** test detection/auto-selection and verify the default-output warning + Sound Settings shortcut if Windows switches playback device.
7. **Background & Phone Call Resilience:** stream 15–30 min with screen off; place/receive a phone call to verify automatic pause/resume (`AudioFocus`); switch Bluetooth mic; close Desktop to verify "Desktop unreachable" alert and reconnection.
