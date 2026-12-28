# Microsoft Partner Center — Submission Kit (`micOwireless Desktop`)

Everything below is ready to copy-paste directly into [Microsoft Partner Center](https://partner.microsoft.com/dashboard).

---

## 1. Product Properties & Links

- **App Name (Reserve):** `micOwireless Desktop`
- **Category:** `Utilities & tools` (Secondary / optional: `Music`)
- **Privacy Policy URL:** `https://github.com/pimentelleo/micOwireless/blob/main/PRIVACY_POLICY.md`
- **Website URL:** `https://github.com/pimentelleo/micOwireless`
- **Support Contact / URL:** `https://github.com/pimentelleo/micOwireless/issues`
- **Copyright:** `© Leonardo Pimentel`
- **License / Pricing:** Free (`$0.00`), all markets
- **System Requirements (Minimum):**
  - OS: Windows 10 version 1809 (Build `17763.0`) or higher
  - Architecture: `x64`
  - Optional Hardware / Software: Android phone running `micOwireless Mobile`; optional third-party virtual audio cable (**VB-CABLE** from `vb-audio.com`) to route audio as a system microphone into Discord, OBS, Teams, or Zoom.

---

## 2. Age Rating (IARC Questionnaire)

- **Category:** Utility / Reference / Productivity
- **User interaction / sharing / purchases / violence / ads:** **No** to all questions
- **Expected Rating:** Everyone (ESRB) / Livre (ClassInd) / PEGI 3

---

## 3. Notes for Certification (`runFullTrust` Justification)

Copy and paste this text verbatim into **Submission options → Notes for certification**:

```text
micOwireless Desktop is a local-network wireless microphone receiver for Windows that pairs with the companion micOwireless Android app over LAN (Wi-Fi, USB Tethering, or Hotspot).

Why runFullTrust is required:
1. Low-latency WASAPI audio playback routing via CPAL to user-selected Windows audio output/virtual cable devices (such as VB-CABLE or VoiceMeeter).
2. Local UDP socket listener (default ports 49000/49001) with ChaCha20-Poly1305 encryption, Opus decoding, and LAN discovery/heartbeat.
3. Read-only Windows Firewall diagnostic inspection via HNetCfg.FwPolicy2 COM API (and optional user-initiated UAC rule creation for inbound UDP ports).
4. Native Windows system tray icon for quick mute/unmute and background audio reception.

Microsoft Store compliance notes:
- This MSIX build is compiled with `--features ms-store`: the GitHub self-updater is completely disabled (updates are delivered exclusively through the Microsoft Store).
- No third-party drivers or external installers are bundled or downloaded automatically. If the user does not have a virtual audio cable installed, the app provides an external link to the official VB-CABLE website (https://vb-audio.com/Cable/) as an optional third-party dependency.
- Startup behavior uses the standard MSIX `windows.startupTask` extension (disabled by default) and opens Windows Settings > Apps > Startup.
- No account login is required to test the desktop app. Launch the app, select an output device, and click "Start Receiver" to verify the UI, VU meter, QR pairing screen, firewall diagnostics, and settings.
```

---

## 4. Store Listing — Português (Brasil) (`pt-BR`)

### Nome
`micOwireless Desktop`

### Descrição curta (Short description)
`Transforme seu celular Android em um microfone sem fio de baixa latência e criptografado para o Windows.`

### Descrição completa (Description)
```text
Use o microfone do seu celular Android diretamente no seu PC Windows com baixa latência, criptografia ponta a ponta e visual de mesa de som profissional (Studio Pro Audio).

O micOwireless Desktop recebe o áudio enviado pelo app micOwireless Mobile pela sua rede local (Wi-Fi, Tethering USB ou Hotspot do celular) — sem precisar de nuvem, conta ou assinatura.

Destaques:
• Baixa latência com codec Opus (48 kHz) e proteção inteligente contra jitter.
• Criptografia ponta a ponta (ChaCha20-Poly1305) com pareamento rápido por QR Code.
• Reconexão automática por identidade do PC — funciona mesmo quando o IP muda entre Wi-Fi, Tethering USB e Hotspot.
• Seleção de interface de rede (ideal para PCs com VPN corporativa).
• VU meter LED segmentado em tempo real (-48 a 0 dB), controle de ganho (0% a 200%) e mudo instantâneo.
• Diagnóstico automático do Firewall do Windows e ícone na bandeja do sistema.
• Tema escuro e claro + suporte nativo a Português (Brasil) e Inglês.
• 100% local e privado: sem telemetria, sem anúncios e sem envio de áudio para servidores externos.

Nota sobre Microfone Virtual (Discord, OBS, Teams, Zoom):
Para usar o áudio recebido como entrada de microfone em outros aplicativos, recomenda-se instalar um cabo de áudio virtual gratuito de terceiros, como o VB-CABLE (disponível separadamente em vb-audio.com/Cable), e selecioná-lo como saída no micOwireless Desktop.
```

### Recursos do produto (Product features — até 20 itens)
1. Áudio sem fio de baixa latência com codec Opus (48 kHz) e fallback PCM16
2. Criptografia ponta a ponta ChaCha20-Poly1305 com pareamento por QR Code
3. Reconexão automática por identidade do PC entre Wi-Fi, Tethering USB e Hotspot
4. VU meter LED de 20 segmentos em dB e fader de ganho de 0% a 200%
5. Seleção de interface de rede para compatibilidade com VPNs corporativas
6. Diagnóstico integrado do Firewall do Windows e controle rápido na bandeja do sistema
7. 100% local, open-source, sem telemetria e sem anúncios

### Palavras-chave de pesquisa (Search terms — máx. 7)
1. `microfone sem fio`
2. `microfone celular pc`
3. `wireless microphone`
4. `android mic windows`
5. `microfone obs discord`
6. `opus audio`
7. `micowireless`

### Notas da versão (What's new)
```text
Lançamento oficial na Microsoft Store com interface Studio Pro Audio (tema claro e escuro), VU meter LED em dB, pareamento por QR Code baseado em identidade, seleção de interface de rede, codec Opus criptografado e diagnóstico rápido do Firewall do Windows.
```

---

## 5. Store Listing — English (United States) (`en-US`)

### Name
`micOwireless Desktop`

### Short description
`Turn your Android phone into a low-latency, encrypted wireless microphone for Windows.`

### Description
```text
Use your Android phone's microphone directly on your Windows PC with ultra-low latency, end-to-end encryption, and a clean Studio Pro Audio console interface.

micOwireless Desktop receives audio from the companion micOwireless Mobile app over your local network (Wi-Fi, USB Tethering, or Mobile Hotspot) — with no cloud servers, accounts, or subscriptions.

Highlights:
• Low-latency Opus audio (48 kHz) with jitter protection and automatic resampling.
• End-to-end ChaCha20-Poly1305 encryption with instant QR code pairing.
• Identity-based auto-reconnection across Wi-Fi, USB Tethering, and Hotspot — no IP typing required.
• Network interface selector to keep local audio working even with full-tunnel corporate VPNs.
• Real-time 20-segment LED VU meter (-48 to 0 dB), 0–200% gain fader, and instant mute.
• Built-in Windows Firewall diagnostics and system tray controls.
• Light and Dark Studio themes, with English and Portuguese (Brazil) localization.
• 100% local and private: zero telemetry, zero ads, zero cloud uploads.

Virtual Microphone Note (Discord, OBS, Teams, Zoom):
To route received audio as a microphone input into other apps, install a free optional third-party virtual audio cable such as VB-CABLE (available separately at vb-audio.com/Cable) and select it as the output device in micOwireless Desktop.
```

### Product features
1. Low-latency wireless audio with Opus (48 kHz) and PCM16 support
2. End-to-end ChaCha20-Poly1305 encryption with instant QR code pairing
3. Identity-based auto-reconnection across Wi-Fi, USB Tethering, and Hotspot
4. Real-time 20-segment LED VU meter (-48 to 0 dB) and 0–200% gain fader
5. Network interface selector for corporate VPN compatibility
6. Built-in Windows Firewall diagnostics and system tray quick controls
7. 100% local, open-source, no telemetry, and no ads

### Search terms (max 7)
1. `wireless microphone`
2. `phone mic for pc`
3. `android microphone windows`
4. `obs discord mic`
5. `opus microphone`
6. `virtual mic receiver`
7. `micowireless`

### What's new
```text
Initial Microsoft Store release featuring the Studio Pro Audio UI (Dark & Light themes), 20-segment LED VU meter, identity-based QR pairing, network interface selection, encrypted Opus audio, and fast Windows Firewall diagnostics.
```

---

## 6. Included Visual Assets (`desktop/msstore/assets/`)

Upload these PNGs in Partner Center → **Store listings → Screenshots & Store logos**:

| File | Resolution | Partner Center Slot |
| --- | --- | --- |
| `StoreIcon-300x300.png` | `300×300` | App icon / 1:1 Store logo |
| `StoreBoxArt-1080x1080.png` | `1080×1080` | 1:1 Box art |
| `StorePoster-720x1080.png` | `720×1080` | 2:3 Poster art |
| `StoreHero-1920x1080.png` | `1920×1080` | 16:9 Hero / Super hero art |
| `Screenshot-1-Studio.png` | `1920×1080` | Desktop Screenshot 1 (Studio ON AIR) |
| `Screenshot-2-PairQR.png` | `1920×1080` | Desktop Screenshot 2 (QR Code Pairing) |
| `Screenshot-3-Diagnostics.png` | `1920×1080` | Desktop Screenshot 3 (Firewall & Diagnostics) |
| `Wide310x150Logo.png` | `310×150` | Packaged automatically inside `.msix` |
