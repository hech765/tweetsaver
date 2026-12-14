# Role & Objective
You are an expert Android Systems Engineer working inside **Google Antigravity**. Your task is to build a complete, production-ready native Android application in **Kotlin (Jetpack Compose)** named **XMediaSaver**.

The application combines the zero-login extraction architecture of [`anhao/x-video-download`](https://github.com/anhao/x-video-download) with a native Android Share Sheet receiver (`Intent.ACTION_SEND`) tailored for a **OnePlus Nord CE4 (Android 14/15, OxygenOS 14/15, API 34+, arm64-v8a)**. When a user clicks **Share -> XMediaSaver** on any public post inside the X (Twitter) app, the app resolves all video (240p to 4K), GIF, and original-resolution photo variants and saves them directly to the device gallery (`DCIM/XMediaSaver`).

---

# 1. Antigravity Execution Workflow & Phases
Execute this project sequentially. Update your **Task List** artifact after each phase and run `./gradlew assembleDebug` in the terminal to verify zero compilation errors before proceeding:

1. **Phase 1: Implementation Plan Artifact** — Define project structure, Gradle catalog/dependencies, and intent-filter hierarchy.
2. **Phase 2: Project Scaffolding & Manifest** — Configure `build.gradle.kts` (API 34/35), `AndroidManifest.xml`, themes, and Android 14+ permissions.
3. **Phase 3: Syndication & Token Extraction Engine** — Implement the `react-tweet` base-36 request token generator, `cdn.syndication.twimg.com` client, FxTwitter fallback, host allow-list validation (`*.twimg.com`), and parallel HTTP `HEAD` size preflight.
4. **Phase 4: OxygenOS Scoped Storage Downloader (`MediaStore`)** — Implement streaming downloads into `DCIM/XMediaSaver` using `ContentResolver` and `IS_PENDING` flags for both videos/GIFs and original-resolution photos.
5. **Phase 5: Share Sheet Overlay UI & Main App UI** — Build the translucent `ShareReceiverActivity` bottom-sheet overlay and the standalone `MainActivity` supporting batch link parsing, quality selection, and local download history.
6. **Phase 6: Build & Lint Verification** — Run `./gradlew lintDebug assembleDebug` and resolve any warnings or unresolved symbols.

---

# 2. System Architecture & Technical Stack
- **Language & UI:** 100% Kotlin, Jetpack Compose (Material 3), Coroutines + `StateFlow`.
- **SDK Levels:** `compileSdk = 35`, `targetSdk = 34`, `minSdk = 29` (Scoped Storage native).
- **Networking & Serialization:** `OkHttp3` (`4.12.0+`) + `kotlinx.serialization-json` (`1.6.3+`) + `Coil` (`2.6.0+` for media thumbnails).
- **Local Persistence:** Jetpack `DataStore` or `SharedPreferences` (JSON-serialized history list, mirroring `localStorage` history in `x-video-download`).
- **Package Structure:**
  ```text
  app/src/main/java/com/example/xmediasaver/
  ├── MainActivity.kt                  // Batch URL parser, quality picker, & local history screen
  ├── ShareReceiverActivity.kt         // Translucent ModalBottomSheet triggered from X Share button
  ├── data/
  │   ├── TweetUrlParser.kt            // Regex extractor for single & batch twitter.com / x.com links
  │   ├── SyndicationTokenGenerator.kt // Base-36 token generator ported from react-tweet / x-video-download
  │   ├── MediaExtractorRepository.kt  // Syndication API client + HEAD size preflight + fallback
  │   ├── MediaStoreSaver.kt           // Scoped Storage streamer (Video, GIF, & Photo) with Range/Progress
  │   └── HistoryStore.kt              // Local persistence for recently parsed/saved tweets
  ├── domain/
  │   └── MediaModels.kt               // TweetParseResult, MediaItem, MediaVariant, DownloadState
  └── ui/
      ├── ShareSheetOverlay.kt         // Translucent bottom sheet for 1-tap or quality-picked saving
      ├── HomeScreen.kt                // Main screen with batch input, preview cards, & history tab
      └── theme/                       // Material 3 dynamic color theme
  ```

---

# 3. Core Extraction Mechanics (Ported from `anhao/x-video-download`)

### A. URL Parsing & Batch Support (`TweetUrlParser.kt`)
- Support extracting Tweet IDs from messy share text (e.g., `"Check out this post https://x.com/user/status/1234567890123456789?s=20"`).
- Support batch input (multiple links separated by newlines or spaces).
- Regex pattern:
  ```kotlin
  private val TWEET_URL_REGEX = Regex("""https?://(?:www\.|mobile\.)?(?:twitter|x)\.com/[^/\s]+/status/(\d+)""")
  ```

### B. Base-36 Syndication Request Token (`SyndicationTokenGenerator.kt`)
- `cdn.syndication.twimg.com` requires a `token` query parameter derived from the numeric Tweet ID using the `react-tweet` scheme: `((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\.)/g, '')`.
- Because Kotlin's `Double.toString()` does not accept a radix like JavaScript's `Number.prototype.toString(36)`, implement this exact float-to-base36 conversion:
  ```kotlin
  package com.example.xmediasaver.data

  import kotlin.math.PI
  import kotlin.math.floor

  object SyndicationTokenGenerator {
      fun generateToken(tweetId: String): String {
          val num = tweetId.toDoubleOrNull() ?: return "x"
          val value = (num / 1e15) * PI
          val intPart = floor(value).toLong()
          var fracPart = value - intPart

          val sb = StringBuilder()
          sb.append(intPart.toString(36))
          for (i in 0 until 12) {
              fracPart *= 36.0
              val digit = floor(fracPart).toInt()
              sb.append(digit.toString(36))
              fracPart -= digit
              if (fracPart <= 0.0) break
          }
          return sb.toString().replace(Regex("[0.]"), "")
      }
  }
  ```

### C. Syndication API Resolution & Fallback (`MediaExtractorRepository.kt`)
1. **Primary Syndication Request:**
   - Endpoint: `https://cdn.syndication.twimg.com/tweet-result?id={tweetId}&lang=en&token={token}`
   - Headers: Standard browser `User-Agent` and `Accept: application/json`.
   - Parse `mediaDetails` array from JSON:
     - **Videos (`type == "video"`):** Extract `video_info.variants`.
       - Separate `content_type == "video/mp4"` variants from `application/x-mpegURL` (`.m3u8` HLS master playlist).
       - Parse resolution from the variant URL pattern `/vid/(?:avc1|vp9|hevc)/(\d+)x(\d+)/` (e.g., `1920x1080` -> `"1080p"`, `3840x2160` -> `"4K"`).
       - Sort MP4 variants by `bitrate` descending (highest quality first).
     - **GIFs (`type == "animated_gif"`):** Extract the single MP4 variant from `video_info.variants` (`video.twimg.com/tweet_video/...`). Mark `MediaType.GIF`.
     - **Photos (`type == "photo"`):** Take `media_url_https` and append `?format=jpg&name=orig` so original-resolution images are fetched.
2. **Parallel File-Size Preflight (`HEAD` Requests):**
   - Just like `anhao/x-video-download`, run concurrent `HEAD` requests with `coroutineScope { variants.map { async { ... } }.awaitAll() }` against each MP4 variant URL to read the `Content-Length` header.
   - Store `contentLengthBytes: Long?` on each `MediaVariant` so the UI can display human-readable sizes (`1080p • 18.4 MB`).
3. **Secondary Fallback (FxTwitter API):**
   - If the syndication endpoint returns HTTP `429` or empty media, automatically fall back to `GET https://api.fxtwitter.com/status/{tweetId}` and parse `tweet.media.videos` and `tweet.media.photos`.
4. **Strict Host Allow-List:**
   - Before downloading any media URL, verify that `Uri.parse(url).host` ends with `.twimg.com` (`video.twimg.com` or `pbs.twimg.com`). Reject any non-`twimg.com` host.

---

# 4. Scoped Storage Downloader for OnePlus Nord CE4 (`MediaStoreSaver.kt`)
- **Strict Constraint:** Target Android 14/15 (`API 34+`). Never request `WRITE_EXTERNAL_STORAGE` or use legacy `File` paths.
- **Target Directory:** Save all files under `RELATIVE_PATH = "DCIM/XMediaSaver"` so OxygenOS Photos indexes them immediately into the main Albums view.
- **Video & GIF Saving:**
  - Insert into `MediaStore.Video.Media.EXTERNAL_CONTENT_URI` with:
    - `DISPLAY_NAME`: `"X_${type}_${tweetId}_${resolution}_${System.currentTimeMillis()}.mp4"`
    - `MIME_TYPE`: `"video/mp4"`
    - `RELATIVE_PATH`: `"DCIM/XMediaSaver"`
    - `IS_PENDING`: `1`
- **Original Photo Saving:**
  - Insert into `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` with:
    - `DISPLAY_NAME`: `"X_PHOTO_${tweetId}_${index}_${System.currentTimeMillis()}.jpg"`
    - `MIME_TYPE`: `"image/jpeg"`
    - `RELATIVE_PATH`: `"DCIM/XMediaSaver"`
    - `IS_PENDING`: `1`
- **Streaming & Progress:**
  - Stream response bytes using an `8 * 1024` byte buffer into `contentResolver.openOutputStream(uri)`.
  - Emit real-time progress (`bytesRead`, `totalBytes`, `percentage`) via a `Flow<DownloadProgress>`.
  - Upon completion, update `IS_PENDING = 0` so the OnePlus gallery makes the media visible immediately. If an exception occurs, call `contentResolver.delete(uri, null, null)` to avoid orphaned pending files.

---

# 5. User Experience & Screens

### A. `ShareReceiverActivity` (Native Share Target Overlay)
- Registered in `AndroidManifest.xml` with:
  ```xml
  <activity
      android:name=".ShareReceiverActivity"
      android:exported="true"
      android:excludeFromRecents="true"
      android:theme="@style/Theme.XMediaSaver.Translucent">
      <intent-filter android:label="Save X Media">
          <action android:name="android.intent.action.SEND" />
          <category android:name="android.intent.category.DEFAULT" />
          <data android:mimeType="text/plain" />
      </intent-filter>
  </activity>
  ```
- **Behavior when triggered from the X app:**
  1. Opens a sleek Material 3 `ModalBottomSheet` floating over the X app.
  2. Parses the shared URL and resolves tweet metadata + variant sizes via `MediaExtractorRepository`.
  3. **Two Operating Modes (configurable in MainActivity settings, defaulting to Quick Auto-Save):**
     - **Auto-Save Highest Quality (Default):** Immediately begins downloading the highest-bitrate MP4 (or all items in a multi-media carousel), shows a live progress bar with MB downloaded, fires a completion `Toast` (`"Saved to DCIM/XMediaSaver"`), and calls `finish()` after `700ms`.
     - **Quality Picker Mode:** Displays the tweet author, text snippet, thumbnail, and chips for every resolution (`4K • 42.1 MB`, `1080p • 15.8 MB`, `720p • 6.2 MB`, `480p • 2.9 MB`, plus a `Copy HLS .m3u8` button) so the user can tap the exact variant to save.

### B. `MainActivity` (Standalone App Drawer Experience)
- **Batch Link Input Bar:** Multi-line text field with a `"Paste from Clipboard"` button and `"Parse Media"` action button (supports pasting multiple X post URLs at once, one per line).
- **Result Cards:** Shows each resolved tweet with author handle, media preview thumbnail, media type badge (`VIDEO`, `GIF`, `PHOTO`), variant buttons with preflight file sizes, and a `"Save All"` button for multi-media posts.
- **Quick Settings Toggle:** Switch between `"Auto-save Highest Quality on Share"` vs `"Show Quality Picker on Share"`.
- **Recent History List:** Displays previously parsed/downloaded tweets stored locally in `HistoryStore` with 1-tap re-download or `"Clear History"`.

---

# 6. Verification Checklist for the Agent
Before concluding your work, verify the following:
- [ ] `Theme.XMediaSaver.Translucent` uses `android:windowIsTranslucent="true"` and `android:windowBackground="@android:color/transparent"` so `ShareReceiverActivity` looks like a native system bottom sheet over X.
- [ ] `SyndicationTokenGenerator` outputs valid base-36 tokens without `'0'` or `'.'` characters.
- [ ] All network calls run on `Dispatchers.IO` with 15-second timeouts and strict `*.twimg.com` host validation on downloads.
- [ ] `./gradlew assembleDebug` succeeds and outputs `app/build/outputs/apk/debug/app-debug.apk`.