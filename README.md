# TweetSaver


A native, zero-login Android application built with **Kotlin** and **Jetpack Compose (Material 3)** for downloading videos (up to 4K), GIFs, and original-resolution photos from X (formerly Twitter).

Tailored and optimized for modern Android devices including **OnePlus (OxygenOS 14/15, Android 14/15, API 34+)** using native Scoped Storage.

---

## Features

- **System Share Sheet Integration:** Share directly from the official X app via `Share -> Download with TweetSaver`.
- **Translucent Modal Bottom Sheet:** Sleek Material 3 overlay that appears without leaving your current feed.
- **Zero-Login Extraction Engine:**
  - Base-36 syndication token generator derived from Tweet IDs (ported from `react-tweet` / `x-video-download`).
  - Primary resolution through `cdn.syndication.twimg.com`.
  - Automatic fallback to FxTwitter API (`api.fxtwitter.com`).
  - Strict `*.twimg.com` host allowlist validation for security.
- **Concurrent File-Size Preflight:** Parallel HTTP `HEAD` calls display exact variant sizes (`4K • 42.1 MB`, `1080p • 15.8 MB`, `720p • 6.2 MB`).
- **Scoped Storage Saving:**
  - Saves directly to device gallery (`DCIM/TweetSaver`) via Android `MediaStore`.
  - Prioritizes H.264 streams and injects a silent AAC track into silent clips/GIFs with FastStart MP4 atom relocation for seamless **WhatsApp** and **Instagram** sharing.
- **Standalone Dashboard:**
  - Batch URL extraction: paste multiple tweet links at once.
  - Quick settings toggle: switch between instant 1-tap auto-save and quality picker mode.
  - Local history list with one-tap redownloads and clear history.

---

## Architecture & Tech Stack

- **Language:** Kotlin 2.0+
- **UI Framework:** Jetpack Compose with Material 3
- **Networking:** OkHttp 4.12+ (15s timeouts, IO dispatcher)
- **Serialization:** `kotlinx.serialization` (JSON)
- **Image Loading:** Coil Compose
- **Target SDKs:** `compileSdk = 35`, `targetSdk = 34`, `minSdk = 29`

---

## Building from Source

### Prerequisites
- JDK 17
- Android SDK (API 34/35)

### Build Debug APK
```bash
# Clone the repository
git clone https://github.com/<your-username>/tweetsaver.git
cd tweetsaver

# Build debug APK
./gradlew assembleDebug
```
The output APK will be generated at:
`app/build/outputs/apk/debug/app-debug.apk`

### Install directly to a connected device
```bash
./gradlew installDebug
```

---

## License
MIT License.
