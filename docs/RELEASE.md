# Release Guide

## Automated GitHub release (recommended)

Pushing to `main` triggers `.github/workflows/release.yml` to:

1. Calculate next SemVer and monotonic Android `build_number` (`major * 10000 + minor * 100 + patch`) from commit messages.
2. Run validation tests (`cargo test`, `./gradlew testDebugUnitTest`).
3. Sync the release version into desktop manifests (`package.json`, `tauri.conf.json`, `Cargo.toml`) and build Windows installers (`.msi` and NSIS `.exe`) plus portable Windows ZIP (`.zip`).
4. Build and sign Android release APK (`-PversionName` + `-PversionCode`) using the repository release keystore, then verify it is not signed with `Android Debug`.
5. Create tag `vX.Y.Z`.
6. Generate `SHA256SUMS.txt` for all release binaries and publish everything to the matching GitHub Release.

Windows bundles are generated with `webviewInstallMode = skip`, so the installer does not bundle WebView2. It expects the runtime to already exist on the target system.

SemVer rules:

- `BREAKING CHANGE` or `type(scope)!:` -> major
- `feat:` -> minor
- anything else -> patch

If a commit message includes `[skip release]`, the workflow skips creating a release for that push.

### Android release signing & Obtainium

Releases are signed with a persistent release keystore so Android and **Obtainium** can perform seamless in-place upgrades across versions. The release workflow **fails fast** if any required secret is missing.

Required GitHub Actions secrets:

1. `ANDROID_KEYSTORE_BASE64` - Base64 content of the PKCS12 `.jks` keystore.
2. `ANDROID_KEYSTORE_PASSWORD` - Keystore password.
3. `ANDROID_KEY_ALIAS` - Key alias (`micowireless`).
4. `ANDROID_KEY_PASSWORD` - Key password.

For local release builds, you can either export `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`, or create an untracked `mobile/key.properties` file with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`. Local builds without credentials fall back to the debug key unless `REQUIRE_RELEASE_SIGNING=true` is set.

Android release signing details:

- **Application ID**: `dev.micowireless.micowireless_mobile`
- **APK asset pattern**: `micOwireless-mobile-vX.Y.Z.apk` (universal APK)
- **`versionCode` formula**: `major * 10000 + minor * 100 + patch` (strictly monotonic per SemVer bump)
- **Certificate SHA-256 fingerprint**: `A4:B4:06:6D:A3:39:AA:5E:A1:8F:2E:B7:C4:5F:1D:E8:75:1B:E8:A6:DB:37:96:F9:DD:C3:B7:FB:82:8B:79:4D`
- **Release checksums**: `SHA256SUMS.txt` is attached to every GitHub Release for all `.msi`, `.exe`, `.zip`, and `.apk` assets.

> Keep an offline backup of the `.jks` keystore and passwords. Losing it prevents shipping in-place upgrades to existing Android/Obtainium installs.

#### Submitting to the crowdsourced Obtainium directory

The `README.md` Obtainium badge works immediately via `apps.obtainium.imranr.dev/redirect`. Once this repository meets the community directory criteria (`APP_CRITERIA.md` in `ImranR98/apps.obtainium.imranr.dev`), you can optionally open a PR there adding `dev.micowireless.micowireless_mobile.json` under `public/data/apps/` pointing to `https://github.com/pimentelleo/micOwireless` with `apkFilterRegEx: "micOwireless-mobile-.*\\.apk$"`.

### Desktop auto-updater (Tauri v2)

The Windows desktop app checks `https://github.com/pimentelleo/micOwireless/releases/latest/download/latest.json` on startup (and via the **Check for Updates** button) using `tauri-plugin-updater` and `tauri-plugin-process`.

Required GitHub Actions secrets:

1. `TAURI_SIGNING_PRIVATE_KEY` - Private key generated with `tauri signer generate`.
2. `TAURI_SIGNING_PRIVATE_KEY_PASSWORD` - Password for the private key.

Notes:

- The public key is embedded in `desktop/src-tauri/tauri.conf.json`.
- Installer builds (`.msi` / `.exe`) download, verify the updater signature, stop the active receiver if running, install passively, and restart automatically.
- Portable builds (detected via `PORTABLE.txt` beside the executable) show an **Open Release Page** button instead of running an installer.

### Windows code-signing (Defender/SmartScreen)

To reduce Windows Defender/SmartScreen install blocking, configure Authenticode signing in repository secrets:

1. `WINDOWS_CODESIGN_CERT_PFX_BASE64` - Base64 content of your `.pfx` certificate file.
2. `WINDOWS_CODESIGN_CERT_PASSWORD` - Password for the `.pfx`.
3. Optional repository variable: `WINDOWS_CODESIGN_TIMESTAMP_URL` (defaults to `http://timestamp.digicert.com`).

Notes:

- Prefer an EV code-signing certificate for faster SmartScreen reputation.
- Without these secrets, workflow still publishes Windows artifacts, but they remain unsigned and are more likely to be blocked/warned.

## Code signing policy

- [Code signing policy](../CODE_SIGNING_POLICY.md)
- [Privacy policy](../PRIVACY_POLICY.md)
- [SignPath readiness checklist](SIGNPATH_READINESS.md)

## Desktop release

```powershell
cd desktop
npm install
npm run tauri build
```

Generated artifacts are in:

- `desktop/src-tauri/target/release/bundle/`
- `desktop/src-tauri/target/release/bundle/portable/` (portable ZIP)

## Mobile release (native Android Kotlin)

```powershell
cd mobile
.\gradlew.bat assembleRelease -PversionName=0.4.0 -PversionCode=400
```

Generated artifact:

- `mobile/app/build/outputs/apk/release/app-release.apk`

## Release checklist

1. Run all validation commands from README.
2. Validate real-device desktop/mobile end-to-end stream.
3. Confirm discovery and encrypted pairing behavior.
4. Publish release notes with known limitations.
