# E2E Validation Matrix (v0.10.0 RC → v1.0.0)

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
| Android unit tests (protocol, Opus framing, HMAC proof, QR identity, multi-PC Paired Computers store & target resolver, directed broadcast, mic labels, VU meter, discovery/ping) | `.\gradlew.bat testDebugUnitTest` | ✅ Pass |
| Physical phone ↔ Windows validation (v1.0.0 gate) | Manual device run below | ⏳ Pending operator run |

## Manual physical run checklist before tagging `v1.0.0`

1. **Auto-updater (GitHub build):** upgrade Desktop from `v0.9.0` → `v0.10.0` and confirm clean relaunch.
2. **Single-instance & Tray:** close window (`X` minimizes to tray), launch shortcut again, confirm existing window focuses without opening a second instance; test **Start with Windows**.
3. **Paired Computers (Multi-PC) & QR Code:** pair 2 PCs via QR Code (Light/Dark, PT-BR/EN); verify natural Online/Offline status updates without a Discover button; confirm auto-connect when 1 PC is online, refusal when 2 PCs are online without a Preferred (★) PC, and instant connect when Preferred (★) is set.
4. **Quick Settings Tile:** toggle streaming directly from the Android Quick Settings shade and confirm it auto-connects to the online (or preferred) paired PC and shows the PC name on the tile.
5. **Hidden Manual Connection:** confirm manual IP/Port/Pair Code controls live only in Android **Advanced** and Desktop **Settings** (collapsed by default).
6. **Network Interface Selection (VPN scenario):** on Desktop, pick a specific `Interface [IP]` (e.g., Wi-Fi or Ethernet) while a VPN is active; verify receiver binds strictly to that IP, replies come from it, and audio arrives cleanly.
7. **Cross-Network Auto-Reconnect (Wi-Fi / USB Tethering / Hotspot):** switch between home Wi-Fi, **USB Tethering**, and **Android Wi-Fi Hotspot** and verify Android rediscovers the paired PC and reconnects automatically.
8. **Opus over UDP, VB-CABLE & Call Resilience:** stream Opus (64 kbps default) into VB-CABLE in Discord / OBS / Meet; verify VU meter, Mute, Gain, 15–30 min screen-off background run, and automatic pause/resume during a phone call (`AudioFocus`).
