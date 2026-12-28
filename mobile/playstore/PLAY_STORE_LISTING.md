# Google Play Console — Submission Kit (`micOwireless`)

Everything below is ready to copy-paste directly into [Google Play Console](https://play.google.com/console).

---

## 1. App Details & Store Settings

- **App Name (≤ 30 chars):** `micOwireless`
- **Package Name:** `dev.micowireless.micowireless_mobile`
- **App / Game:** App
- **Free / Paid:** Free
- **Category:** `Tools` (`Ferramentas`)
- **Tags (optional):** `Audio`, `Tools`, `Productivity`
- **Privacy Policy URL:** `https://github.com/pimentelleo/micOwireless/blob/main/PRIVACY_POLICY.md`
- **Website:** `https://github.com/pimentelleo/micOwireless`
- **Support URL / Issues:** `https://github.com/pimentelleo/micOwireless/issues`

---

## 2. Main Store Listing — Português (Brasil) (`pt-BR`)

### Nome do app (máx. 30 caracteres)
`micOwireless`

### Descrição curta (máx. 80 caracteres — 77 chars)
`Transforme seu Android em microfone sem fio criptografado para o PC Windows.`

### Descrição completa (máx. 4000 caracteres)
```text
Use o microfone do seu celular Android no seu computador Windows com baixa latência, criptografia ponta a ponta e visual Studio Pro Audio.

O micOwireless transmite o áudio do seu celular diretamente para o aplicativo complementar micOwireless Desktop no Windows pela sua rede local (Wi-Fi, Tethering USB ou Hotspot do celular) — sem nuvem, sem conta e sem anúncios.

Principais recursos:
• Áudio de baixa latência com codec Opus nativo (48 kHz, 32 a 128 kbps) e fallback PCM16.
• Criptografia ponta a ponta (ChaCha20-Poly1305) com pareamento rápido via QR Code.
• Computadores Pareados estilo WhatsApp: pareie uma vez e reconecte automaticamente em qualquer rede (Wi-Fi, Tethering USB ou Hotspot), sem precisar digitar IP.
• Suporte a múltiplos PCs com marcador de computador preferencial (★).
• VU meter LED de 20 segmentos em tempo real (-48 a 0 dB) e controle rápido de mudo.
• Seletor de microfone de entrada (microfone interno, headset com fio ou Bluetooth).
• Bloco de Configurações Rápidas (Quick Settings Tile) e notificação persistente com controles de Mudo e Parar.
• Pausa e retomada automática durante chamadas telefônicas.
• Tema Claro e Escuro + Português (Brasil) e Inglês.
• 100% local e privado: zero telemetria, zero anúncios e zero envio de áudio para servidores externos.

Requisito:
Instale o receptor gratuito micOwireless Desktop no seu PC Windows (disponível na Microsoft Store e no GitHub: github.com/pimentelleo/micOwireless).
```

### Notas da versão (`<pt-BR>`, máx. 500 caracteres)
```text
Lançamento oficial na Google Play com visual Studio Pro Audio (tema claro e escuro), VU meter LED de 20 segmentos, codec Opus criptografado, pareamento por QR Code com reconexão automática em Wi-Fi/Tethering/Hotspot, múltiplos computadores pareados e Quick Settings Tile.
```

---

## 3. Main Store Listing — English (United States) (`en-US`)

### App name (max 30 chars)
`micOwireless`

### Short description (max 80 chars — 74 chars)
`Turn your Android phone into an encrypted wireless microphone for Windows.`

### Full description (max 4000 chars)
```text
Use your Android phone's microphone directly on your Windows PC with ultra-low latency, end-to-end encryption, and a clean Studio Pro Audio interface.

micOwireless streams microphone audio directly to the companion micOwireless Desktop receiver on Windows over your local network (Wi-Fi, USB Tethering, or Mobile Hotspot) — with no cloud servers, no accounts, and no ads.

Key features:
• Low-latency native Opus audio (48 kHz, 32–128 kbps) with PCM16 fallback.
• End-to-end ChaCha20-Poly1305 encryption with instant QR code pairing.
• WhatsApp-style Paired Computers: pair once and reconnect automatically across Wi-Fi, USB Tethering, and Hotspot without typing IP addresses.
• Multi-PC support with a Preferred computer (★) toggle.
• Real-time 20-segment LED VU meter (-48 to 0 dB) and instant mute controls.
• Audio input picker supporting built-in microphones, wired headsets, and Bluetooth headsets.
• Quick Settings Tile and persistent notification with Mute and Stop controls.
• Automatic pause and resume during incoming or outgoing phone calls.
• Light and Dark Studio themes, with English and Portuguese (Brazil) localization.
• 100% local and private: zero telemetry, zero ads, and zero cloud uploads.

Requirement:
Install the free micOwireless Desktop receiver on your Windows PC (available on Microsoft Store and GitHub: github.com/pimentelleo/micOwireless).
```

### Release notes (`<en-US>`, max 500 chars)
```text
Initial Google Play release featuring the Studio Pro Audio UI (Dark & Light themes), 20-segment LED VU meter, encrypted Opus streaming, identity-based QR pairing with auto-reconnection across Wi-Fi/USB Tethering/Hotspot, multi-PC support, and Quick Settings Tile.
```

---

## 4. App Content & Policy Declarations (Copy-Paste)

### A. Data Safety (Segurança de Dados)
- **Does your app collect or share any of the required user data types?** → **No**
- **Reason:** Audio is streamed exclusively over the user's own local network (LAN UDP) directly to their Windows PC and is never collected, stored, or transmitted to the developer or any third-party server. No analytics, ads, crash reporting, or login SDKs exist in the app.

### B. Foreground Service Permission (`FOREGROUND_SERVICE_MICROPHONE`)
Google Play Console asks for:
1. **Use-case description (paste in English):**
```text
micOwireless turns the user's Android device into a live wireless microphone for their Windows PC (e.g., for calls, gaming, or streaming in OBS/Discord). Because users lock their phone screen or switch to other apps while speaking into the microphone, the app uses a user-initiated FOREGROUND_SERVICE_TYPE_MICROPHONE service with a persistent notification displaying live status plus Mute and Stop actions. Audio capture only starts when the user taps the microphone button or Quick Settings Tile and stops immediately when the user taps Stop.
```
2. **Required short video link (unlisted YouTube video, ~20–30 seconds):**
   Record your phone screen once and upload as **Unlisted** on YouTube:
   - `0:00–0:05`: Open `micOwireless` on your phone (paired with your PC).
   - `0:05–0:12`: Tap the big circular microphone button to go **ON AIR** — show the LED VU meter reacting to your voice.
   - `0:12–0:20`: Pull down the Android notification shade showing the persistent `micOwireless streaming` notification with **Mute** and **Stop** buttons, and switch to the home screen showing capture continues in background.
   - `0:20–0:25`: Tap **Stop** in the notification (or in the app) to show the foreground service stops immediately.

### C. Other App Content Forms
- **Ads:** No (`This app does not contain ads`)
- **Advertising ID:** No
- **App Access:** All functionality is available without special access / no login required. *(Note to reviewer: "No account is required. Users can inspect the Studio UI, microphone selector, QR pairing scanner, and settings immediately. To test live LAN audio reception, install the free companion micOwireless Desktop on Windows from github.com/pimentelleo/micOwireless.")*
- **Target Audience:** Select **13–15, 16–17, and 18 and over** (do **not** select under-13 unless you want Families Policy review).
- **Content Rating (IARC):** Utility / Tools → **No** to violence, gambling, user-generated content, location sharing, purchases → **Everyone / Livre / PEGI 3**.
- **News / Government / Financial / Health apps:** **No** to all.

---

## 5. Signing & Closed Testing Checklist

### Play App Signing vs Obtainium
- **Default (simplest):** Let Google Play manage the App Signing Key; our existing `ANDROID_KEYSTORE_*` keystore signs the `.aab` as your **Upload Key**. *(Note: Play Store installs and Obtainium APK installs will have different signatures and cannot update over each other without reinstalling.)*
- **Unified signature (optional, must be chosen BEFORE your first upload):** In Play Console → **App signing** before uploading your first `.aab`, select *"Export and upload a key from Java keystore"* using Google's `pepk.jar` with our existing keystore so Play Store and Obtainium share the exact same signing key.

### New Personal Account Requirement (12 Testers × 14 Days)
If your Play Console account is a **personal account**:
1. Create a **Closed testing** track (e.g., `Beta`) and upload `micOwireless-mobile-v0.11.2-playstore.aab`.
2. Add at least **12 testers** (recommend 15–18 for safety margin) via email list or Google Group and share the opt-in link.
3. Keep ≥ 12 testers opted in for **14 consecutive days**, then click **Apply for production access** in Play Console.

---

## 6. Included Visual Assets (`mobile/playstore/assets/`)

| File | Resolution | Play Console Slot |
| --- | --- | --- |
| `AppIcon-512x512.png` | `512×512` | App icon |
| `FeatureGraphic-1024x500.png` | `1024×500` | Feature graphic (mandatory) |
| `Screenshot-1-OnAir.png` | `1080×1920` | Phone screenshot 1 (Studio ON AIR) |
| `Screenshot-2-PairedPCs.png` | `1080×1920` | Phone screenshot 2 (Paired Computers) |
| `Screenshot-3-LightTheme.png` | `1080×1920` | Phone screenshot 3 (Light Studio Theme) |
| `Screenshot-4-Settings.png` | `1080×1920` | Phone screenshot 4 (Settings & Opus Codec) |
