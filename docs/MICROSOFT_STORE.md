# Microsoft Store (MSIX) Manual Packaging Guide

This repository deliberately keeps **two separate Windows distribution channels**:

| Channel | How it is built | Auto-updater | VB-CABLE & ADB |
| --- | --- | --- | --- |
| **GitHub Releases (public)** | Automated via `.github/workflows/release.yml` (`.exe`, `.msi`, portable `.zip`) | Enabled (`tauri-plugin-updater` + `latest.json`) | 1-click official download helpers |
| **Microsoft Store (MSIX)** | Built **manually locally** via `desktop/msstore/build-msix.ps1` (`--features ms-store`) | **Disabled** (Microsoft Store manages updates) | Opens official websites (`vb-audio.com`, `developer.android.com`) |

This ensures compliance with Microsoft Store policies (which forbid Store-distributed MSIX packages from downloading/executing external installers or self-updating outside the Store).

## Prerequisites

1. A Microsoft Partner Center developer account (individual or organization).
2. Reserved app name and identity details from Partner Center (**Product identity** page):
   - `Identity Name`
   - `Publisher` (`CN=...`)
   - `Publisher Display Name`
3. Windows 10/11 SDK installed (provides `makeappx.exe`).
4. Node.js 20+ and Rust (MSVC toolchain).

## Building the Store `.msix` locally

Run from PowerShell:

```powershell
cd desktop\msstore
.\build-msix.ps1 `
  -Version "0.8.0" `
  -IdentityName "YOUR.PARTNERCENTER.IDENTITY" `
  -Publisher "CN=YOUR-PUBLISHER-GUID" `
  -PublisherDisplayName "Your Display Name"
```

The unsigned package is written to `desktop\msstore\out\micOwireless-Desktop-<version>-msstore.msix`.

## Submitting to Partner Center

1. Upload the generated `.msix` to your app submission in Microsoft Partner Center.
2. Microsoft Store signs the MSIX package automatically during certification — **no separate EV or Authenticode certificate is required** for the Desktop app.
3. Because MSIX cannot bundle kernel-mode drivers, mention clearly in the Store listing that **VB-CABLE** is an optional third-party virtual audio driver downloaded separately from `vb-audio.com`.
