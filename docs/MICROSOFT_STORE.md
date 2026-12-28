# Microsoft Store (MSIX) Packaging & Submission Guide

This repository deliberately keeps **two separate Windows distribution channels**:

| Channel | How it is built | Auto-updater | Startup | VB-CABLE |
| --- | --- | --- | --- | --- |
| **GitHub Releases (public)** | Automated via `.github/workflows/release.yml` (`.exe`, `.msi`, portable `.zip`) | Enabled (`tauri-plugin-updater` + `latest.json`) | `HKCU\Run` registry toggle | 1-click official download helper |
| **Microsoft Store (MSIX)** | Built via `desktop/msstore/build-msix.ps1` or manual workflow `.github/workflows/msstore-msix.yml` (`--features ms-store`) | **Disabled** (Microsoft Store manages updates) | Native MSIX `windows.startupTask` (Windows Settings) | Opens official website (`vb-audio.com`) |

This ensures full compliance with Microsoft Store policies (which forbid Store-distributed MSIX packages from downloading/executing external installers or self-updating outside the Store).

## Prerequisites

1. A [Microsoft Partner Center](https://partner.microsoft.com/dashboard) developer account (individual or organization).
2. Reserved app name (`micOwireless Desktop`) and the 3 identity values from Partner Center (**Product management → Product Identity**):
   - `Package/Identity/Name` (`IdentityName`)
   - `Package/Identity/Publisher` (`Publisher`, format `CN=...`)
   - `Package/Properties/PublisherDisplayName` (`PublisherDisplayName`)
3. For local packaging: Windows 10/11 SDK (`makeappx.exe`), Node.js 20+, and Rust (MSVC toolchain).

## Option A: Build the Store `.msix` locally

Run from PowerShell at the repo root:

```powershell
.\desktop\msstore\build-msix.ps1 `
  -Version "0.11.2" `
  -IdentityName "YOUR.PARTNERCENTER.IDENTITY" `
  -Publisher "CN=YOUR-PUBLISHER-GUID" `
  -PublisherDisplayName "Your Display Name"
```

- Automatically syncs `-Version` into the compiled binary and restores the git manifests afterward.
- Output: `desktop\msstore\out\micOwireless-Desktop-<version>-msstore.msix` (unsigned, ready for Partner Center — Microsoft signs it automatically during certification).
- Optional `-TestSign` switch creates a local self-signed dev cert for local sideload testing or Windows App Certification Kit (`appcert.exe`). Do **not** upload `-TestSign` builds to Partner Center.

## Option B: Build the Store `.msix` in GitHub Actions (1 click)

1. Optionally set 3 repository variables in GitHub (`Settings → Secrets and variables → Actions → Variables`):
   - `MSSTORE_IDENTITY_NAME`
   - `MSSTORE_PUBLISHER`
   - `MSSTORE_PUBLISHER_DISPLAY_NAME`
2. Go to **Actions → Build Microsoft Store MSIX → Run workflow** and download the `.msix` artifact.

## Submitting to Partner Center

See [`desktop/msstore/STORE_LISTING.md`](../desktop/msstore/STORE_LISTING.md) for the complete copy-paste submission kit:
- PT-BR and EN-US descriptions, features, keywords, and release notes
- Privacy Policy URL (`https://github.com/pimentelleo/micOwireless/blob/main/PRIVACY_POLICY.md`)
- `runFullTrust` certification justification notes
- Ready-to-upload PNG logos and `1920×1080` Desktop screenshots in `desktop/msstore/assets/`
