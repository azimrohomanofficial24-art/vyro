# VYRO — Android app (FIRST APK BUILT, verified 2026-12-04 09:01 UTC / 15:01 +06)

**Status: FIRST APK BUILT AND VERIFIED ON DISK.**
`app/build/outputs/apk/debug/app-debug.apk` — 81,468,256 bytes (~78 MB),
package `com.supaspeed.pro`, version 1.2.5 (versionCode 1), minSdk 26,
targetSdk 34. Verified with `aapt2 dump badging`: launchable
`MainActivity`, all permissions incl. `POST_NOTIFICATIONS` and
`FOREGROUND_SERVICE_DATA_SYNC`, embedded Python 3.11
(`libpython3.11.so`, all 4 ABIs) + yt-dlp packaged
(`assets/chaquopy/requirements-common.imy`, ~3 MB) + the yt-dlp bridge
(`assets/chaquopy/app.imy`). Build: `BUILD SUCCESSFUL in 7m 33s`
(`assembleDebug`, 47 tasks). **Not yet installed or run on a real phone —
download speed, playback and notifications are untested on device.**

- App name: VYRO
- Package: `com.supaspeed.pro`
- Language: Kotlin + Jetpack Compose + Material3 (intended)
- Design: clean light background `#F7F5FF`, white cards, pink-red accent `#E91E63`,
  premium real-app look, no ads anywhere
- GitHub: already connected as `azimrohomanofficial24-art` — **no git add / commit /
  push was done here; local files only**

## What IS in this directory (verified on disk)

All under `app/src/main/java/com/supaspeed/pro/`:

| File | Lines | What it does |
|---|---|---|
| `ui/components/Components.kt` | 331 | VideoCard, PremiumButton, SearchBar, FormatRow (M4A 48K / Opus 50K / M4A 128K / MP3 320K) |
| `ui/home/HomeScreen.kt` + `HomeViewModel.kt` | 189 + 120 | Search, paste-link, trending chips, feed (starts empty — no demo videos) |
| `ui/browser/BrowserScreen.kt` + `BrowserViewModel.kt` | 288 + 97 | Real WebView, site shortcuts (YouTube/Instagram/Facebook/TikTok/X/Dailymotion), cookies passed to downloads, floating download button on video URLs |
| `ui/downloads/DownloadsScreen.kt` (incl. FormatSheet) + `DownloadsViewModel.kt` | 406 + 255 | Watch Later, Saved Offline, active downloads (progress, MB/s, ETA, Pause/Resume/Cancel), format sheet 360p/720p/1080p/4K |
| `ui/downloads/WatchLaterRepository.kt` | 72 | DataStore-backed Watch Later list |
| `ui/profile/ProfileScreen.kt` | 154 | Direct & Secure Session, Supported Sites sign-in state from CookieManager |
| `ui/settings/SettingsScreen.kt` + `DownloadSettingsScreen.kt` + `SettingsViewModel.kt` | 452 + 272 + 45 | Settings v1.2.5 (Private Vault PIN as SHA-256 hash only, Theme, Status, Trash, Player, Notifications, Accounts, subtitles toggles, Check for updates reading real versionName); Download Settings (Best available, MP4, /Download/VYRO, max tasks Wi-Fi 4 / Mobile 2, speed limit Unlimited, mobile data ON) |
| `settings/SettingsRepository.kt` | 137 | DataStore Preferences for all settings above |
| `player/PlayerManager.kt` | 206 | Media3 ExoPlayer wrapper (speed 0.5–2x, quality, subtitles, loop, sleep timer, resume position) |
| `ui/player/PlayerScreen.kt` | 452 | Netflix-inspired in-app custom player: dark surface, Netflix red `#E50914`, minimal centred controls (big red play/pause, ±10s), prominent freely-scrubbable scrub bar with live frame preview + time bubble tracking the thumb, top bar with back + title/episode info, time remaining, speed/quality text chips, CC/PiP/background-audio/loop/sleep-timer/Fit-Fill, chapter chips, buffering spinner, double-tap ±10s, swipe brightness/volume |

Total: **33 Kotlin files, 5,984 lines** (verified with `wc -l` at 09:01 UTC
2026-12-04), plus `app/src/main/python/ytdlp_bridge.py`.

## What was added after the partial build (verified on disk)

- **Project scaffolding:** `settings.gradle.kts`, root `build.gradle.kts`
  (AGP 8.5.2, Kotlin 2.0.20, Chaquopy 15.0.1), `app/build.gradle.kts`
  (compileSdk/targetSdk 34, minSdk 26, versionName 1.2.5, Chaquopy Python 3.11
  with `pip install yt-dlp`), `gradle.properties`, `local.properties`,
  `app/src/main/AndroidManifest.xml`, `MainActivity.kt`, `SupaspeedApp.kt`,
  theme files (`Color.kt`, `Theme.kt`, `Type.kt`) and `res/` resources.
- **Download engine:** `data/download/ChunkedDownloader.kt` — parallel
  multi-chunk download over HTTP Range requests (up to 8 chunks for files
  >= 4 MB), true byte-range pause/resume from per-chunk progress kept on disk,
  real speed from a sliding 1-second window with ETA, no speed cap unless a
  limit is set; `data/ytdlp/YtDlpBridge.kt` + `ytdlp_bridge.py` (embedded
  Python via Chaquopy, same approach as VidFlix); `DownloadRepository.kt` +
  `DownloadDatabase.kt` (Room, persistent tasks); `DownloadService.kt`
  (foreground service) and `EngineDownloadQueue.kt`.
- **Notifications ON by default:** `DownloadNotifier.kt` — foreground-service
  progress notification with live MB/s, % and ETA, plus completion and failure
  notifications; `SettingsRepository.kt` defaults `notificationsEnabled` to
  `true` (line 34, fallback line 86).
- **Netflix-inspired player (updated 08:35 UTC, after the user's request):**
  `ui/player/PlayerScreen.kt` — dark surface, Netflix red `#E50914`, minimal
  centred controls, prominent freely-scrubbable scrub bar with a live frame
  preview + time bubble above the thumb, ±10s / ±30s, chapters, speed /
  quality / captions / PiP / background audio / loop / sleep timer.

## What is STILL missing — do not assume it exists

1. **No on-device test yet.** The APK builds and packages correctly, but it
   has not been installed on a phone. Real download speed, pause/resume,
   notifications, player behaviour and the yt-dlp path are all untested.
2. **No git repository here; no commit or push was made.** GitHub
   (`azimrohomanofficial24-art`) is only for storing/backing up the code, per
   the user's decision — the app is native Kotlin + Jetpack Compose, built
   with Gradle, not built via GitHub.
3. Chaquopy note (from `app/build.gradle.kts`): Chaquopy is free for
   open-source apps; a commercial licence is required for closed-source
   distribution.

## Environment verified in this run

- JDK: Temurin 17.0.21.1 at `/opt/jdk17`; Gradle 8.7 at `/opt/gradle-8.7`;
  Android SDK at `/home/hatch/Android/Sdk` (platform 34, build-tools 34.0.0).
  Build script: `~/workspace/.build-tmp/build.sh` (parses the rotating proxy
  credentials from env on every run; sets the IPv6-loopback + proxy JVM flags
  the Gradle daemon needs in this sandbox).
- Build fixes applied 2026-12-04 to get the first green build: hatch egress CA
  bundle (121 certs) imported into the JDK `cacerts` (Gradle could not reach
  `dl.google.com` before — PKIX failure); Chaquopy `python {}` block rewritten
  as `configure<ChaquopyExtension> { defaultConfig { version = "3.11"; pip {
  install("yt-dlp") } } }`; Compose Compiler Gradle plugin added (required by
  Kotlin 2.0); `ndk.abiFilters` added (required by Chaquopy); Media3 1.5.1 →
  1.4.1 (1.5.x needs compileSdk 35); SDK license file fixed (one hash was
  truncated) + local platform `package.xml` path corrected to
  `platforms;android-34`; `themes.xml` switched to AppCompat parents
  (Material3 *Views* themes are not in the Compose material3 library);
  10 Kotlin compile errors fixed (`setColor` Long→Int, `return@launch`,
  missing `clip` import, `matchParentSize`→`fillMaxSize` in Button content,
  RadioButton icon imports, `DefaultTrackSelector.Parameters`, Slider opt-in).
- Rebuild: `~/workspace/.build-tmp/build.sh assembleDebug` from
  `~/workspace/supaspeed-pro/`. First green build took 7m 33s; incremental
  rebuilds are much faster. APK lands at
  `app/build/outputs/apk/debug/app-debug.apk`.
- No git repository in `workspace/supaspeed-pro/`; no commit or push was made.

## Rules baked into the delivered UI code

- No ads anywhere.
- No OnlyFans download, no DRM circumvention, no paywall bypass.
  Supported sites in the UI are YouTube, Instagram, Facebook, TikTok,
  Twitter/X, and Dailymotion only. Download only content you own or are
  allowed to download.
- No demo/fake data: the home feed starts empty until the user searches or
  pastes a link. Buttons that have no handler are hidden, not dead.
- No passwords or tokens are collected or stored; sign-in happens on the
  official site in WebView and only session cookies are kept locally.

## Next steps (for the parent agent / user to approve)

1. Show the user the first build (the APK above) for review — he asked to
   see the first build first and to stop adding things until he has reviewed it.
2. Only then install on his phone and run a real download test (speed,
   pause/resume, notification) and report the measured result, not the
   engine's design.
3. Pushing to GitHub (`azimrohomanofficial24-art`) is a separate step the
   user must approve.
