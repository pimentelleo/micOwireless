# micOwireless Mobile (Android — Native Kotlin)

100% native Kotlin Android sender app for **micOwireless**, built with Material 3 XML Views, AGP 9.0.1, Gradle 9.1.0, and a standalone `StreamForegroundService` that owns audio capture (`AudioRecord` + AEC/NS/AGC), `mow2` framing, `ChaCha20-Poly1305` encryption, and UDP transmission.

## Requirements

- JDK 17+
- Android SDK (API 36)

## Local commands

```powershell
# Run unit tests + build debug APK
.\gradlew.bat testDebugUnitTest assembleDebug

# Build release APK (R8 minified & resource-shrunk)
.\gradlew.bat assembleRelease -PversionName=0.4.0 -PversionCode=400
```
