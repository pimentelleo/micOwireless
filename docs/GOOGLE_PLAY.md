# Google Play Store (AAB) Packaging & Submission Guide

This repository supports **two Android distribution channels** from the same Kotlin codebase:

| Channel | Format | How it is built |
| --- | --- | --- |
| **GitHub Releases / Obtainium** | Signed `.apk` (`assembleRelease`) | Automated on every release via `.github/workflows/release.yml` |
| **Google Play Store** | Signed `.aab` (`bundleRelease`) | Manual 1-click workflow `.github/workflows/playstore-aab.yml` |

Both channels reuse the same `ANDROID_KEYSTORE_*` signing secrets in GitHub Actions and keep `targetSdk = 36`, `minSdk = 28`, and R8 shrinking enabled.

## Building the signed Play Store `.aab`

### Option A: GitHub Actions (1 click, recommended)
1. Go to **Actions → Build Google Play AAB → Run workflow**.
2. Leave inputs blank to build the latest tag (or specify `version` and `version_code`).
3. Download the signed `micOwireless-mobile-v<version>-playstore.aab` artifact.

### Option B: Local Gradle build
With your release keystore configured via `ANDROID_KEYSTORE_*` env vars (or local `mobile/key.properties`):

```powershell
cd mobile
.\gradlew.bat --no-daemon bundleRelease -PversionName=0.11.2 -PversionCode=1102
```

Output: `mobile\app\build\outputs\bundle\release\app-release.aab`.

## Submitting to Google Play Console

See [`mobile/playstore/PLAY_STORE_LISTING.md`](../mobile/playstore/PLAY_STORE_LISTING.md) for the complete copy-paste submission kit:
- PT-BR and EN-US store listings (short/full descriptions, release notes)
- Data Safety and `FOREGROUND_SERVICE_MICROPHONE` declaration + 25-second video script
- Ready-to-upload `512×512` icon, `1024×500` Feature Graphic, and 4 `1080×1920` phone screenshots in `mobile/playstore/assets/`
