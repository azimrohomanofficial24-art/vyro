# VYRO Engine Audit — 2026-12-05

**Status:** Phase 1 audit complete. No source code was modified in this phase;
this report is the only file written. The rebuild (Phases 2–7) follows the
prioritised plan in §13.

**Scope audited:** the whole working copy at `~/workspace/vyro`
(repo `azimrohomanofficial24-art/vyro`, branch `main`, package
`com.supaspeed.pro`), file by file — Kotlin UI + engine, the Chaquopy Python
bridge, Gradle config, manifest, and `docs/BUGS-2026-12-04.md`.
Three audit passes (download engine; UI + launch/tap-crash path; extraction /
platforms / config / supporting systems) plus the coordinator's own full read
of the engine and UI core.

**Working-copy caveat:** `git log` HEAD is `9926536` (Round 6). Rounds 7–12
(builds #27–#38) exist only as uncommitted modifications in the working copy,
so line numbers below refer to the working copy as audited, not to any commit.
`docs/BUGS-2026-12-04.md` ends at Round 10 (~01:17, 2026-12-05) and does not
cover Rounds 11–12 / builds #37–#38 / the tap-crash.

**Build under audit:** #38, v1.2.8 (code 4), commit `729194b`, 67.5 MB,
sha256 `d2dd5e8fec9f133275620168c8d4eba5d69534b2ca5f4e46a11e25a539626801`,
run https://github.com/azimrohomanofficial24-art/vyro/actions/runs/47420174227.
Build #38 **opens but crashes on any tap** on the user's phone. Builds #25/#30
opened fine; the crash started with round-10 changes. The user has not yet
answered the diagnostic checks (crash-log existence, 60 s untouched, bottom-nav
only taps) — see §1 for the diagnostic matrix that must run before any crash
fix is trusted.

**Severity key:** P0 = corrupts data / loses downloads / crash. P1 = stuck or
broken behaviour, no data loss. P2 = real weakness, bounded impact.
P3 = hygiene / dead code / latent.

---

## 0. Project structure (verified)

| Layer | Files | Lines (approx) |
|---|---|---|
| Kotlin (app) | ~50 files | ~10,700 |
| Python bridge | `app/src/main/python/ytdlp_bridge.py` | 266 |
| UI | MainActivity, Home/Explore/Downloads/Library/Profile, Player, Browser, Settings, Vault, Trash, Watch Later, Notifications, Playlists | — |
| Engine | `data/download/` (Repository, ChunkedDownloader, MediaMerger, Database, Paths, Service, Notifier, EngineDownloadQueue, Models), `data/ytdlp/YtDlpBridge.kt`, `player/PlayerManager.kt` | ~1,900 |
| Config | `build.gradle.kts` (root + app), `gradle-wrapper.properties`, `AndroidManifest.xml` | — |

**Stack (exact, from config files):** AGP 8.5.2 / Kotlin 2.0.20 / KSP
2.0.20-1.0.24 / Gradle 8.7; **Chaquopy plugin 16.1.0** (the in-code comment
still says "Chaquopy 15" — stale); Python 3.11; `pip { install("yt-dlp") }`
**unpinned**; ffmpeg-kit-min 6.0.3 (`dev.ffmpegkit-maintained`, arm64-v8a +
x86_64 only); Media3 ExoPlayer 1.4.1; Room 2.6.1; DataStore 1.1.1; Coil 2.7.0;
OkHttp 4.12.0; Compose BOM 2024.09.00; `compileSdk=34`, `targetSdk=34`,
`minSdk=26`, `versionCode=4`, `versionName="1.2.8"`. `isMinifyEnabled=false`.

**How the engine works (verified):** yt-dlp runs in-process via Chaquopy
(`YtDlpBridge.kt` ↔ `ytdlp_bridge.py`, contract `search_json` /
`resolve_json` / `trending_json` / `version`). Resolved direct stream URLs
are downloaded by a chunked parallel Range downloader
(`ChunkedDownloader`, 1–8 chunks by size), persisted in Room
(`DownloadDatabase`, v2), merged with ffmpeg-kit stream-copy
(`MediaMerger`, explicit `-f` container, `.mkv` rule for Opus/WebM), and
registered with the media scanner (`MediaStoreScanner`) so files appear in
Gallery/Downloads. Playback is ExoPlayer with a `MergingMediaSource`
(video + audio). Direct YouTube URLs expire after hours; a re-resolve-on-retry
exists in code — **but see P0-4: it is unreachable (dead branch)**.

---

## 1. Launch / tap-crash path — build #38 (highest priority)

Build #38 opens (home renders: top bar, search, clipboard banner, chips,
skeleton placeholders, bottom nav) but closes on any tap. The user never
answered: (a) does `Downloads/VYRO/crash-log.txt` exist in the Files app?
(b) does it close after 60 s untouched? (c) do Downloads/Library/Profile
taps (no Python) also crash? **These three checks decide the fix — run them
on the phone before trusting any crash repair.** Ranked hypotheses:

### H1 — CRITICAL, most likely: native Chaquopy/Python crash on the first yt-dlp call — leaves NO Java crash log
Every Python-touching tap funnels into `YtDlpBridge.ensurePythonStarted()`
(`YtDlpBridge.kt:20-35`) → `Python.start(AndroidPlatform(...))` →
`getModule("ytdlp_bridge")`, which imports `yt_dlp`. A segfault /
`UnsatisfiedLinkError` at native load, or a Python-import failure, kills the
whole process silently. `SupaspeedApp`'s handler (`SupaspeedApp.kt:32-73`)
catches **Java** uncaught exceptions only — a native crash never reaches it,
so `crash-log.txt` is never written. That matches the symptom exactly.
Supporting evidence:
- The crash started in round 10, when Python use at startup expanded
  (trending auto-load + cache + warm-up); round 11 removed only the warm-up,
  but `HomeScreen` still starts Python at launch via `loadTrending()`.
- The home screen renders the **skeleton** (`HomeScreen.kt:262`) — no
  trending cache exists. If trending had ever succeeded since round 10,
  `saveTrendingCache()` would have written a cache and the grid would appear
  instantly instead of the skeleton. Trending has plausibly never completed
  on this phone.
- Precedent in-repo: the arm64-only build #35 "CRASHES on launch… opens then
  closes immediately" and was fixed only by reverting to all 4 ABIs.
  Native/ABI fragility on this device is already proven once.
- **Sub-hypothesis H1b (unpinned yt-dlp float):** `pip install("yt-dlp")`
  fetches the latest yt-dlp on every CI build. Build #30 and build #38 were
  built on different days and may embed different yt-dlp releases; a release
  that breaks the bridge contract (or Chaquopy's Python 3.11) would make the
  first `import yt_dlp` fail. Check the CI build log for the installed
  yt-dlp version — if #30 and #38 differ, this is the prime suspect.

### H2 — CRITICAL (diagnostic confound, not a code bug): the crash may not be tap-caused at all
`HomeScreen.kt:145-150` `LaunchedEffect(Unit)` calls `viewModel.loadTrending()`
the moment Home appears → `bridge.trending()` → `ensurePythonStarted()` on
`Dispatchers.IO`. `trending_json()` tries 3 targets × 15 s socket timeout. If
Python segfaults 2–30 s after launch, **any tap in that window looks like the
tap killed the app**. The 60 s untouched test separates H1/H2 from everything
below. Also `MainActivity.kt:143` `kickQueue()` in `onCreate` resumes queued
downloads at launch — a queued task re-resolves via Python in the background.

### H3 — HIGH: no unguarded Java throw exists on the main tap paths, so a Java crash is unlikely — the crash log is the decisive test
Every tap path was traced (card → Details, chips/search, bottom nav,
clipboard banner, download → FormatSheet → enqueue, browser FAB). All Python
calls are `runCatching`-wrapped; all NavHost routes exist; `navigateTab`
is pure navigation. If the crash were Java, `SupaspeedApp.kt:69`
(`File(filesDir, "crash-log.txt").writeText(log)`, inside `runCatching`,
filesDir always writable) would have written a log even if the MediaStore
insert failed. **Therefore: if no `crash-log.txt` exists after a tap-crash,
the crash is native (H1) or a system kill — not Java. If a log DOES exist,
it names the Java cause and H1 is wrong.**

### H4 — MEDIUM: bottom-nav taps are the control experiment
Bottom-nav taps (`MainActivity.kt:359-368`) touch **no Python, no ViewModel
factory, no clipboard, no player**: pure `navController.navigate()` + Room
`tasks` flow. Downloads/Library/Profile screens contain no `YtDlpBridge` /
`resolveUrl` call. If Downloads/Library/Profile taps **also** crash instantly,
H1 is excluded and the cause is in the shared shell (Scaffold/NavHost,
`VyroConfirmSheet`, or a process already dying from H2). If only
Home-card/chip/clipboard/download taps crash, H1 is confirmed. The user
report ("any tap") does not yet distinguish these.

### H5 — LOW (ruled out as the any-tap cause; kept as latent bugs)
- Round-12 explicit `HomeViewModel` factory (`HomeScreen.kt:128-135`) is
  functionally equivalent to the default `SavedStateViewModelFactory`, which
  already handles `AndroidViewModel`. The factory ignores `modelClass` and
  unchecked-casts, and does `applicationContext as Application` — safe in
  practice. **Same for `ExploreScreen.kt:75` bare `viewModel()` — valid for
  `AndroidViewModel`. The coordinator's earlier suspicion that the bare
  `viewModel()` call is the tap-crash cause is WITHDRAWN after this trace.**
- Conditional `rememberInfiniteTransition` in `BigVideoCard`
  (`HomeScreen.kt:407-417`) — real Compose violation, but only triggers when
  `isRendering` flips, i.e. during a merge; the user has no successful
  downloads, so it cannot explain an any-tap crash.
- `video!!` in `VideoDetailsScreen.kt:102-103,143` — guarded by `video != null`
  branches; no path sets `video` back to null.
- `VideoDetailsScreen` id mismatch: Home sets `id = webpageUrl`, Details sets
  `id = info.id` — same video, different ids (progress-map mismatch, LOW).
- Details `takeIf` miss: if Nav decodes the `url` argument differently from
  the stored `videoUrl`, `initialVideo = null` → a redundant Python resolve
  on card tap.

### H6 — HIGH (genuine Java crash hole, launch- and tap-time): unchecked `getItemAt(0)`
- `HomeScreen.kt:147` (in `LaunchedEffect(Unit)` — launch-time):
  `clipboard?.primaryClip?.getItemAt(0)` with **no `itemCount > 0` check**.
  A non-null empty `ClipData` throws `IndexOutOfBoundsException` (Java →
  would be logged, unlike H1).
- `ExploreScreen.kt:103` (paste click — tap-time): same unchecked
  `getItemAt(0)?.text`. The only unguarded Java throw found on a tap path.
- Also `HomeScreen.kt:293` / `ExploreScreen.kt:175`: `LazyColumn items(...,
  key = { it.id })` with `id = webpageUrl`; the **cache path assigns `cached`
  with no `distinctBy`** and a blank `webpageUrl` yields duplicate `""` keys
  → Compose `IllegalStateException` on duplicate keys (MEDIUM/LOW in
  practice — `_summary` rebuilds the URL from the 11-char id and `_is_video`
  filters the rest).

### Crash-log gaps (HIGH, diagnostic)
`SupaspeedApp.kt:32-73`: the log hardcodes `"app: 1.2.8 (code 4)"`, records no
Python state, no last-action breadcrumb, and nothing for native deaths. A
native crash is therefore indistinguishable from "no crash" without the 60 s
test. Fix in rebuild: write the `filesDir` copy first (the reliable one), add
last-bridge-method + `pythonStarted` flag + last-tap breadcrumb, stop
hardcoding the version string.

### Diagnostic matrix (run on the phone, record which outcome occurred)
1. Check `Downloads/VYRO/crash-log.txt` in the Files app (and the
   app-private files dir): present = Java crash (read it); absent = native /
   system kill.
2. Leave the app untouched for 60 s after launch: closes untouched ⇒
   launch/Python-start crash, not tap.
3. Tap only bottom-nav Downloads → Library → Profile: crash there ⇒ shared
   shell; no crash there ⇒ Python path confirmed.
4. One chip tap (e.g. Shorts): crash ⇒ Python search path.
**Do not ship the next round until this matrix is run and recorded — the fix
depends entirely on it.**

---

## 2. Extraction — `YtDlpBridge.kt` + `ytdlp_bridge.py`

### 2.1 Architecture
Kotlin: singleton-ish Chaquopy start (`ensurePythonStarted`, mutex +
double-checked flag, `Python.start` on `Dispatchers.IO`). Blocking Python
calls — cancelling the coroutine does **not** interrupt an in-flight
`extract_info`. `search()` → `search_json`; `trending()` → `trending_json`;
`resolveUrl()` → `resolve_json`; `extractFormats()` is a verbatim alias of
`resolveUrl` (dead duplication). Python: `search_json()` flat-first
(`ytsearch10:`, 15 s timeout, 1 retry) with fallback to the search-results
page; `trending_json()` flat, 3 targets in order, capped at 20;
`resolve_json()` full `extract_info` via `_extract()` (2 attempts); playlist
→ **silently takes the first entry**; formats filtered by `_format()` (drops
`mhtml` storyboards, drops formats with no URL; `filesize = filesize or
filesize_approx or -1`).

### 2.2 P0 — No URL validation / normalisation / SSRF guard anywhere
Zero validation before `extract_info`, in either layer. The only "check" is
`HomeViewModel.looksLikeUrl()` (`startsWith("http://"|"https://"|"www.")`) —
a routing heuristic, not validation. `BrowserViewModel.navigateTo()` accepts
any `http(s)://` string or prepends `https://` to anything containing `.`.
Verified locally (VM, yt-dlp 2026.11.23 — see §12): a loopback URL
`http://127.0.0.1:8080/video.mp4` was **actually fetched by yt-dlp**
("Connection refused" from the generic extractor — it attempted the
connection). Nothing rejects RFC-1918 / loopback / link-local hosts,
non-standard ports, or `file://` (yt-dlp itself rejects `file://`, but the app
never checks). On a phone this is low-severity in practice (no cloud metadata
endpoint), but it is an unguarded fetch of an attacker-influenced URL from the
user's LAN. The deep-link intent filter (`VIEW` + `https`, **no host, no path,
no `autoVerify`**) accepts any `https://` link and flows straight to
`resolveUrl`. Playlist URLs silently collapse to the first video with no
telling the user. Malformed URLs give only a generic error.

### 2.3 P0 — Error mapping is mostly dead code; every failure looks identical
`friendlyError()` (`YtDlpBridge.kt:47-72`) maps only 4 patterns: DNS, timeout,
`"Search failed"`, `"Could not open this video"`. Everything else → generic
`"Something went wrong. Check your connection and tap Retry."` Worse, the
Python side **collapses every resolve error to `"Could not open this video"`**
and every search error to `"Search failed"`, so the DNS/timeout branches are
**unreachable for `resolveUrl`** — the user gets the same line for "no
network" and "video is private". Trending's `"Could not load trending videos"`
matches **no** branch at all → generic. Unmapped: private/deleted/age-gated/
login-required video, geo-block, copyright/terms takedown, HTTP 403/429
(rate-limit / bot-check), `Unsupported URL`, extractor broken after a YouTube
change, `Video unavailable`, no formats, Python start failure,
`ModuleNotFoundError`, JSON parse failure, SSL/TLS failure. **Users cannot
distinguish a retryable network failure from a permanent video failure.**

### 2.4 P1 — Retry / timeout design: worst case is minutes, not seconds
- Search/trending: Python 2 targets × (15 s timeout × retries) × Kotlin 1
  retry ≈ up to ~60–120 s of spinning before the friendly error.
- Resolve: `_extract` 2 attempts × yt-dlp `retries=2` × 30 s socket timeout,
  **then** Kotlin `callJsonWithRetry` re-runs the whole thing once → up to
  **4 full `extract_info` attempts** on a slow/dead network. No total
  deadline, no back-off. Verified locally: a dead Dailymotion URL took
  **60.5 s** for a single `resolve_json` call (see §12).
- `callJsonWithRetry()` (`YtDlpBridge.kt:123-128`): exactly one unconditional
  retry — `runCatching { callJson }.getOrElse { callJson }`. No back-off, no
  error classification: a deterministic failure (private video, bad URL,
  unsupported site) is executed twice, doubling latency — and it blindly
  re-invokes Python **twice** on failure, including after a failed
  `Python.start`/import, re-running a possibly half-started interpreter.

### 2.5 P0 — WebView session cookies stored in plaintext in Room, unscoped, re-sent everywhere
Source: `BrowserViewModel.cookiesFor(url)` — `CookieManager.getCookie(url)` —
the **entire WebView cookie jar for that origin**, including session/auth
cookies for YouTube/Google/Instagram/Facebook/TikTok/X, passed as one opaque
string. Transport: sent as a plain `Cookie` HTTP header to whatever host
yt-dlp contacts — **no scoping**: cookies captured for `youtube.com` are
attached to the yt-dlp request for the pasted URL even if that URL is a
different host. Persistence: **plaintext in Room** (`DownloadDatabase.kt:54`,
`cookies: String?`), re-sent on every probe/download
(`ChunkedDownloader.kt:60,75,190`; `DownloadRepository.kt:284,336,357,361,532,
601,615`). They survive app restarts and, with `allowBackup=true`, device
backup. No expiry check, no clearing on logout, no encryption. No cookie
value is logged (good). **Session hijack if the DB/backup leaks.**

### 2.6 P1 — Platform support is YouTube-only in practice
| Claimed / implied | Verified in code |
|---|---|
| Browser shortcuts for 7 sites (YouTube, Instagram, Facebook, TikTok, Twitter/X, Dailymotion, WhatsApp "Status Saver") | Only a list of home-page URLs + a video-URL sniff regex (`VIDEO_URL_PATTERNS`: `watch?v=`, `/shorts/`, `/reel`, `/reels/`, `/video/`, `/watch/`, `/status/`). No per-site adapter, extractor allowlist, or capability matrix anywhere. |
| "Only yt-dlp-supported sites are resolved" | True trivially: **everything** is one generic yt-dlp path. Any of yt-dlp's ~1000 extractors can be invoked by pasting a URL. |
| Search & Trending | **YouTube-only, hardcoded**: `ytsearch10/20`, `youtube.com/results`, `youtube.com/feed/trending`. No search exists for any other platform. |
| Download/play for non-YouTube | `resolve_json` + `DownloadModels` assume YouTube-shaped data: 11-char ids, `acodec=="none"` DASH logic, `itag 22` combined-stream assumption, mp4-first preference. Non-YouTube formats that report no `height`/`acodec` fall into "unknown, assume combined" — accidental, not designed. |
| WhatsApp Status Saver | A `web.whatsapp.com` shortcut only; no status-download code exists. |

**Verified locally (§12): Vimeo public video → FAILS after 17.5 s; TikTok
video → FAILS after 19.6 s.** Instagram/Facebook/X/Dailymotion resolve is
untested and unadapted; no test, log, or doc entry shows any of them resolving
on-device. **Multi-platform is a browser-shortcut list, not a
supported-platform matrix. Only YouTube search/trending/download/play has any
evidence of working.**

### 2.7 P1 — yt-dlp has no update path (see also H1b)
`pip install("yt-dlp")` is unpinned — every build floats to latest; no
reproducible build, no supply-chain pin. `ytDlpVersion()`
(`YtDlpBridge.kt:108-111`) exists but **has no caller** — the app never checks,
displays, or updates yt-dlp. When YouTube changes and breaks the
pinned-at-build-time yt-dlp, the only fix is a full rebuild + reinstall.
**P0-adjacent: this is the most likely systemic cause of "the engine suddenly
stopped working" in future.**

### 2.8 Other extraction findings
- `bestStreamUrl()` (`DownloadModels.kt:111-113`) returns `bestVideoFormat()?.url`
  (a silent DASH stream) with fallback to first format with a URL — **no
  caller found**; if any future caller uses it for playback, sound is lost
  (this was Round 9 Bug 1). Remove or fix.
- `BrowserViewModel` video sniffing: naive substring matching — any URL
  containing `/video/` or `/watch/` is treated as a downloadable video URL
  (false positives). `detectedVideoUrl` is **sticky**: once detected it stays
  until cleared (`detected ?: _uiState.value.detectedVideoUrl`) — navigating
  away keeps the old detected URL, so the download button can download the
  WRONG (previous) video. **P1.**
- `ytdlp_bridge.py` `_extract` retries twice with no delay; search query
  containing `:`/newlines is passed into `ytsearch10:<query>` unescaped
  (only the fallback page URL uses `quote_plus`). No injection observed, no
  sanitisation either. LOW.
- `YtDlpBridge.callText()` is a trivial wrapper around `callJson()`. LOW.

---

## 3. Download engine — `data/download/`

Files: `DownloadRepository.kt` (748), `ChunkedDownloader.kt` (265),
`DownloadDatabase.kt` (151), `DownloadNotifier.kt` (155),
`DownloadService.kt` (114), `MediaMerger.kt` (112), `DownloadModels.kt`
(112), `EngineDownloadQueue.kt` (58), `DownloadPaths.kt` (54). Total 1,769
lines. Orchestrator scope: `SupervisorJob + Dispatchers.IO`.

### 3.1 P0 — Range-200 corruption: `ChunkedDownloader` never verifies the server honoured `Range`
`downloadRange` sends `Range: bytes=start-end` but only checks
`resp.isSuccessful` (200–299). If the server ignores `Range` and returns
`200` with the full body, each chunk `seek(startOffset)`s and writes the
**whole file** at its own offset: chunks overwrite each other concurrently,
progress counts up to ~8× the real size, and the final file is a
nondeterministic interleave. `probe`'s HEAD branch trusts `Accept-Ranges:
bytes` without ever confirming a `206`. The length-only verification in the
repository then **passes** because the corrupted file is longer than `total`.
Fix: require `resp.code == 206` when a `Range` was sent (and `Content-Range`
matches), else fail/restart single-stream.

### 3.2 P0 — Truncated / short reads treated as success; sparse holes pass verification
The read loop ends on `read == -1` with no check that
`bytesRead == end - start + 1`. A connection closed early, an empty body, or
a chunk that wrote 0 bytes still "succeeds". Because chunks `seek()` to their
offsets, a later chunk's writes make `file.length() == total` even with a
zero-filled hole in the middle — the repository's length check cannot detect
it. No hash, no per-chunk byte-count assertion, no `Content-Length`
cross-check on the response. **No integrity verification exists anywhere in
the engine:** no SHA/MD5, no size-vs-`fileSize` cross-check from yt-dlp, no
ffmpeg output probe. The only gates are `file.length()` comparisons, which
the Range-200 and sparse-hole flaws both defeat.

### 3.3 P0 — False-success fast path: any non-empty final file = COMPLETED
For merged tasks, `finalFile.exists() && length() > 0` calls `finishTask()`
with no size, duration, or hash check. A 1-byte truncated file, a stale file
from another video, or a partial `copyTo` is stamped `COMPLETED`. Single-stream
path is only slightly better (`length >= probe.total`). `finishTask` itself
only checks `exists() && length() > 0`. Merged downloads are marked with
`downloaded = actual merged size < total = sum of streams`, so a completed
merged download permanently shows <100% progress.

### 3.4 P0 — Round-10 URL-expiry re-resolve is effectively dead code
The `else if (status == FAILED || PAUSED)` branch (`DownloadRepository.kt:
323-352`) re-resolves expired YouTube URLs, but no path ever reaches it with
that status: `resume()` sets status to `QUEUED` before `kickQueue()`;
`kickQueue()` only starts `QUEUED` tasks (`getNextQueued`); `resetInterruptedTasks()`
converts crashed `DOWNLOADING` → `QUEUED`. So every pause-resume and every
crash-restart probes the **expired** stored URL, fails once (`Could not read
the file size`), and only then becomes `FAILED` — and even then only a second
manual resume (which again sets `QUEUED`) would… never trigger the branch
either. **The fix the comments describe cannot execute.** When it does run,
it swaps `directUrl/formatId/audioDirectUrl` but keeps `filePath`,
`chunkJson`/`audioChunkJson`, `downloadedBytes`, and `totalBytes`. If the new
format has a different size/codec, old per-chunk offsets are applied to a
different stream. It also never updates `fileName`/`filePath` extension if the
new format's container changed.

### 3.5 P1 — Fire-and-forget progress writes can overwrite terminal status
`downloadSingle`/`downloadMerged` do `scope.launch { dao.updateProgress(...,
DOWNLOADING, ...) }` on every 500 ms tick, unjoined and unordered. A tick
launched just before completion/pause can execute **after** `markCompleted()`
or `pause()`'s `updateStatus(PAUSED)`, flipping a `COMPLETED`/`PAUSED` row
back to `DOWNLOADING` with a dead job — stuck forever, since `kickQueue`
only picks `QUEUED`. Same race for stale `chunkJson` regressing resume
progress. Progress double-report: `reporter.cancel()` in `finally` is not
awaited; its `CancellationException` handler emits a final `onProgress`, and
then another emit follows — both flow into the fire-and-forget persistence.

### 3.6 P1 — `jobs` map and `userPausedIds` are unsynchronised shared mutable state
`jobs` is a plain `HashMap`, read/written under `queueMutex` only in
`kickQueue()`/`startJobLocked()`; `pause()`, `cancel()`, and the `finally`
block mutate it concurrently from other `Dispatchers.IO` coroutines. Risk:
`ConcurrentModificationException` in `jobs.values.count{}`, lost jobs,
duplicate `runDownload` for one id. `userPausedIds` is written and **never
read anywhere** — dead state; pause intent is not honoured by the queue.

### 3.7 P1 — `cancel()` races the running job and deletes files under it
`jobs[id]?.cancel()` is asynchronous, but `jobs.remove(id)` and the
`scope.launch` that deletes part files + final file run immediately. The
still-running downloader/merger can recreate/write the deleted part file, or
`MediaMerger` can rename a file `cancel` just deleted. The
`CancellationException` handler then writes `PAUSED` for a row `cancel`
already deleted. No status guard either: `pause/resume/cancel` accept any id,
including `COMPLETED` (pause would mark a finished download `PAUSED`).
`pause` during merge deletes the temp output but the job may still be writing.

### 3.8 P1 — `MERGING` tasks are orphaned on crash; `FAILED` never auto-retries
`resetInterruptedTasks()` only resets `DOWNLOADING`; `getActive()` excludes
`MERGING`. A process killed mid-merge leaves a `MERGING` row forever — never
auto-retried, never picked by `kickQueue`. Same for `FAILED` (no auto-retry,
no retry counter/backoff anywhere in the engine). Any transient failure
(socket timeout, 5xx, yt-dlp hiccup) in `runDownload` → `catch (Exception)` →
terminal `FAILED`. `ChunkedDownloader` has no per-chunk retry: one chunk
failure kills the whole download (`awaitAll()` propagates the first exception
and cancels all sibling chunks; a single 60 s read-timeout on chunk 7
discards the other 7 chunks' in-flight work).

### 3.9 P1 — Network handling gaps
`onLost` only updates `onWifi` — it never pauses active downloads, so a lost
network leaves chunks hanging until OkHttp's 60 s read timeout.
`isWifiNow` returns `true` when there is no active network at all
(`getNetworkCapabilities(activeNetwork) ?: return true`), so a no-network
start is treated as Wi-Fi and downloads are attempted. The callback is never
unregistered (singleton lifetime — acceptable). `as ConnectivityManager` is
an unchecked cast.

### 3.10 P1 — `DownloadService` stops itself during `MERGING`; `stop()` doesn't stop downloads
The idle check counts only `DOWNLOADING`/`QUEUED`. During a long `MERGING`
phase the service considers itself idle and calls `stopSelf()` after 5 s —
the merge then runs with **no foreground protection** and the process becomes
killable mid-merge. `stop()` only sends an `ACTION_STOP` intent — it does
**not** cancel any download job; the repository keeps downloading, and
`runDownload`'s `finally → kickQueue()` restarts the service if any job is
active, so Stop is effectively a no-op / race. `stop()` also uses bare
`context.startService()` with no `runCatching` (unlike `start()`), so calling
it from the background on Android 12+ can throw. `start()` swallows
`ForegroundServiceStartNotAllowedException` — downloads then run with no
service and no notification, silently killable. `START_STICKY` + `onStartCommand`
with a null intent re-kicks the queue after a system kill — downloads resume
after the user may have expected them stopped. Polling loop lives on
`Dispatchers.Main` (cheap per tick — in-memory `StateFlow` + notification
build — but no `onTaskRemoved()` handling).

### 3.11 P2 — Resume trusts stale `chunkJson` blindly
`initialChunkProgress` is clamped only to the *current* `chunkSize`; there is
no validation that `sum <= total`, that the chunk count matches, or that the
part file on disk actually contains those bytes (file could have been
deleted/truncated/overwritten, or the format re-resolved to a different size).
A mismatched list silently skips ranges (data loss) or over-counts progress.
The part file's actual length is never reconciled with `chunkJson`. Video and
audio chunk progress are persisted by two separate, non-atomic queries
(`updateProgress` then `updateAudioChunks`) — a crash between them leaves
inconsistent resume state. `downloadSingle`'s return value is discarded; the
final chunk list is only persisted via the throttled 500 ms callback, so a
sub-500 ms finish leaves stale `chunkJson`.

### 3.12 P2 — No orphan temp-file sweep on startup; `.mkv.merged.tmp` never cleaned
`deleteTempFiles` deletes `<path>.merged.tmp`, but the retry creates
`<base>.mkv.merged.tmp` — a different name, never deleted by `cancel()` or
the cancellation handler. No startup sweep of orphan `.part` / `.merged.tmp`
files exists at all.

### 3.13 P2 — `fallbackToDestructiveMigration` wipes all task history on a schema bump
`DownloadDatabase.kt:148`: any schema bump **wipes every task row** while
leaving all `.part`/`.video.part`/`.audio.part`/`.merged.tmp` files on disk —
orphaned gigabytes, and completed-download history vanishes.
`statusEnum` silently maps any unknown/corrupt status string to `QUEUED`, so
a corrupt row can be resurrected as a new download. `@Insert(REPLACE)` can
silently replace a row on id collision. No indices/migrations.

### 3.14 P2 — Download directory flips with the permission state
`DownloadPaths.downloadDir()` chooses public `Download/VYRO` if
`isExternalStorageManager()`, else the app-specific external dir — **per
call, from the *current* permission state**. If "All files access" is revoked
mid-download (or granted between sessions), the next resolve/enqueue lands in
a different directory; part files and `chunkJson` in the old directory are
orphaned and resume starts from zero in the new one — or worse, reads a
same-named stale file. `getExternalStoragePublicDirectory()` is deprecated and
scoped-storage-fragile. `displayPath()` hard-codes a path string that can
disagree with the real dir.

### 3.15 P2 — No free-space check anywhere
No caller checks `usableSpace` before downloading or merging (merge needs
~2× the file size); `ENOSPC` surfaces only as a generic `FAILED`.

### 3.16 P2 — `enqueuePlaceholder` blocks the caller with `runBlocking`
Despite the "fast write" comment, this blocks the calling thread (UI thread
from `MainActivity:692` / `DownloadsViewModel`) until Room IO completes; a
slow/contended DB = ANR risk. Swallowing the error to `-1L` also lets callers
treat `-1` as a task id.

### 3.17 P2 — Concurrency is unbounded and mis-tuned
Up to 4 tasks × 2 streams × 8 chunks = 64 concurrent requests share one
default `OkHttpClient` whose dispatcher caps at 64 total / **5 per host** —
so 8 chunks to one host serialise behind the per-host limit (the "parallel"
engine is partly an illusion, and stalled chunks hold the queue). No overall
download deadline; a hung chunk waits out the 60 s read timeout per read.
Blocking I/O with no dispatcher guarantee: `probe()` and `downloadRange()`
use synchronous `OkHttpClient.execute()` and `RandomAccessFile` I/O with no
`withContext(Dispatchers.IO)` inside the class — correct today only because
the repository calls it from `Dispatchers.IO`.

### 3.18 P2 — Non-atomic, unchecked trash/restore
`deleteCompleted`: `renameTo` failure falls back to `copyTo(overwrite=true);
delete()` inside `runCatching` — if the copy fails midway, `dao.deleteById(id)`
still runs: row gone, file orphaned/partial. `restoreTrash` returns `true`
before the async `dao.insert` completes, so "restored" can be a lie; it also
fabricates `videoId = dest.name` and takes `fileName` unsanitised
(path-traversal via `../` is possible if the name ever comes from untrusted
input — currently UI-driven, so LOW in practice).
`listTrashFiles`/`emptyTrash`/`deleteTrashForever` ignore `delete()` return
values. `localFile` reads the `StateFlow` snapshot, which can be stale vs.
Room.

### 3.19 P2 — `EngineDownloadQueue` / `DownloadNotifier`
- `localUri()` falls back to `Uri.fromFile(file)` if `FileProvider` fails —
  throws `FileUriExposedException` on Android 7+, a crash in the share/play
  path. Should return null instead.
- No duplicate-enqueue guard — two enqueues of the same video share the same
  placeholder `filePath` until resolve assigns a `uniqueFile`; concurrent
  resolves can still collide on part files.
- Spec parsing maps a bare numeric itag like `"22"` to `"v:22"`, which
  `resolvePlan` parses as height 22 → falls back to best video silently
  (wrong format, no error).
- Notifier: percent is not clamped — `(downloaded * 100 / totalBytes).toInt()`
  exceeds 100 when `downloaded > total` (which the Range-200 bug produces);
  `setProgress(100, >100, …)` is undefined behaviour. Notification-id
  collision: `id % 10_000` means tasks 1 and 10001 overwrite each other's
  completion/failure notifications. `createChannels` returns early if the
  channel exists, so importance/description can never be updated.
  `formatSpeed` uses locale-default `String.format` (decimal separator
  varies). No pause/cancel actions on the foreground notification.

### 3.20 P2 — `DownloadPaths.sanitizeFileName` gaps
Strips only `[\\/:*?"<>|]` and collapses whitespace — does not strip control
characters/newlines or a leading `.`/`..`, and `take(100)` truncates the base
(collision risk, mitigated by `uniqueFile`). The `ext` argument is only
`trimStart('.')`-cleaned — an untrusted `ext` containing `/` would escape the
directory. `uniqueFile`'s `while (candidate.exists())` loop is unbounded in
theory and TOCTOU-prone.

### 3.21 P3 — smaller engine items
- `SpeedTracker.totalBytes` written but never read (dead field).
  `chunkDone: LongArray` mutated by chunk coroutines while the reporter calls
  `chunkDone.toList()` concurrently — benign in practice (each chunk owns its
  index) but unsynchronised. Speed-cap maths resets the window only when
  `elapsed >= 1000`, so a burst can exceed the cap for up to a second;
  `capPerStream = cap / 2` truncates odd caps.
- `DownloadRepository` 1 MB/s cap constants; `localFile` stale-snapshot read.
- `getCompletedFlow()` / `deleteAllCompleted()` exist but have no in-engine
  caller (dead-ish API surface, likely used by UI).

---

## 4. Media processing — `MediaMerger.kt`

- **P2 — No timeout.** A hung ffmpeg session blocks the task in `MERGING`
  forever (only job cancellation ends it). A session that never calls back
  stalls the queue slot indefinitely.
- **P2 — No output verification.** `ReturnCode.isSuccess` is the only check;
  a 0-byte/truncated output with a success code, or a merge that drops the
  audio stream, is accepted and renamed as final.
- **P2 — Command-string injection/breakage.** Paths are interpolated into a
  single shell-parsed string inside double quotes. The "double quotes never
  appear in sanitized names" comment holds only for resolve-path filenames;
  restored trash files keep their original names unsanitised, so a `"` in a
  filename breaks the command or injects ffmpeg options.
- **P2 — `-map 0:v:0 -map 1:a:0` assumes stream layout**; a file without that
  exact stream fails the merge rather than falling back.
- **P3 — Failure detail truncated** to the last 300 chars, then to 90 chars
  by the repository, so real diagnosis is often lost. `catch (t: Throwable)`
  correctly converts a missing native library into `Failure` rather than
  crashing (good). `-f` container flag and the `.mkv` rule are correct
  (Rounds 5–6).
- **Gap (from §2): the `.mkv` rule keys on file extension, not codec** — an
  Opus track reported with ext `m4a`/`mp4`, or an AAC track in a WebM
  container, would miss the rule and fail the merge (the mp4→mkv retry saves
  the first case; a WebM-output failure has no retry).
- **Gap: ffmpeg-kit-min is `-c copy` only — it cannot transcode.** Hence the
  "MP3 320K" label problem (§5) and no audio-extraction-to-MP3. Literal MP3
  needs `ffmpeg-kit-audio` + a transcode step, not done.

---

## 5. Format selection — `DownloadModels.kt`

- **P2 — Scoring is dominated by the wrong term.** `bestVideoFormat` scores
  `height * 1_000_000 + fileSize`: a 720p 2 GB file (2.72B) beats a 1080p
  500 MB file (1.58B) — resolution is not actually prioritised.
  `bestAudioFormat` scores `audioBitrate * 1_000 + fileSize`: a long 128 kbps
  file beats a short 320 kbps one.
- **P2 — `isVideoOnly` misses blank-`acodec` video-only streams** → silent
  video with no merge. `isVideoOnly` requires `acodec == "none"` exactly; a
  blank `acodec` is treated as "combined" by design, so a video-only stream
  whose codec is unreported downloads silent with no merge — a silent-video
  false negative.
- **P2 — "No audio" is silent.** `pickVideoDownload()` returns
  `VideoDownloadPlan(video, null)` when no audio stream exists — downloaded
  as silent video with **no warning** (the code cannot distinguish
  truly-silent content from extraction-missed audio).
- **P2 — "MP3 320K" label vs real file.** `resolvePlan()` maps `a:mp3…` →
  `bestAudioFormat(null)` and **keeps the real stream ext** (e.g. `.webm`) —
  the BUGS doc itself flags that a literal `.mp3` needs `ffmpeg-kit-audio` +
  transcode, not done. Users get a `.webm` file labelled MP3.
- **P2 — FormatSheet offers HARDCODED qualities and sizes.**
  `DownloadsScreen.FormatSheet` offers a hardcoded quality list
  (4K/1080p/720p/480p/360p/Audio Only) with HARDCODED size estimates
  ("~280 MB", "~120 MB", "~9 MB") — the user picks a quality that may not
  exist for the video (`resolvePlan` silently downgrades, e.g. "4K" → 1080p);
  sizes are guesses, not real file sizes. `Components.kt` `AUDIO_FORMATS` /
  `VIDEO_QUALITIES` carry the same fake estimates. Default selected quality
  uses `.first { height == 1080 }` (brittle — should be `firstOrNull`).
  "Pictures" filter is dead (the app never downloads pictures).
- **P3 — Filesize `-1` (unknown) makes streams un-downloadable.**
  Python substitutes `filesize_approx` then `-1`; Kotlin stores `-1`. But
  `DownloadRepository.runDownload()` probes the real size via OkHttp and
  throws `"Could not read the file size from the server"` if
  `totalBytes <= 0` — so a stream whose server refuses HEAD/Range (or returns
  no `Content-Length`) cannot download at all, regardless of yt-dlp's `-1`.
- `bestVideoFormat()` itself **does not check `hasAudio`** — it will happily
  return a silent 1080p/4K DASH stream; safe only because every caller pairs
  it via `pickVideoDownload()`. The raw selector is a foot-gun.
- `bestCombinedFormat(maxHeight=720)` is used for playback first
  (`MainActivity.kt:318`, Round 10) — correct there.
- Empty format list → `IllegalStateException("No downloadable format found
  for this video")` — correct, but surfaces as a generic failure to the user.
  No video (audio-only page) → falls back to `bestAudioFormat()` — correct.

---

## 6. Config / dependencies / manifest

### 6.1 Dependencies — staleness and pins
- **P1 — yt-dlp unpinned** (see §2.7). Every build floats to latest; no
  reproducible build, no supply-chain pin, no runtime version check.
- **P2 — `targetSdk/compileSdk=34` (behind)**, 2024-era deps (OkHttp 4.12.0,
  Media3 1.4.1, Compose BOM 2024.09.00, lifecycle 2.8.5, navigation 2.8.0).
  Target 34 is behind current Play target requirements (35/36 era by late
  2026); Android 14+ behaviour changes are untested against a current target.
  No CVE scan was run; the risk is staleness + unpatched transitive deps, not
  a specific CVE asserted here.
- **P2 — `proguard-rules.pro` referenced but the file does not exist**
  (`app/build.gradle.kts:48-51`). Enabling minify/shrink (the documented
  size-saving plan) would fail the release build.
- **P2 — ffmpeg-kit-min ships arm64-v8a + x86_64 only, yet `abiFilters`
  includes all 4 ABIs** — on armeabi-v7a/x86 the merge "reports a clean
  failure instead of crashing" (comment); i.e. **1080p-with-audio is knowingly
  broken on 32-bit devices**.
- **P3 — Stale/wrong in-code comment:** Chaquopy "15" vs plugin 16.1.0.
  Chaquopy commercial-licence note for closed-source distribution is present
  as a comment — unresolved licensing question, not a code bug.
- **P3 — `WAKE_LOCK` declared; no WakeLock acquisition found** in the
  audited files (verify in `DownloadService` before removing — dead
  permission if unused).

### 6.2 Manifest / permissions — `AndroidManifest.xml`
| Declared | Code reality |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Used (OkHttp, network callback). OK. |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC`; service `foregroundServiceType="dataSync"` | Consistent. OK. |
| `POST_NOTIFICATIONS` | Declared + requested at first launch (`MainActivity.kt:169-172`). OK. |
| `MANAGE_EXTERNAL_STORAGE` (all-files access) | Declared and relied on for public `Downloads/VYRO` writes. **P1 policy risk:** Play Store restricts this permission; the app's core "videos appear in Gallery" story depends on it, and the fallback (app-private folder, invisible to Gallery) is the Round 7 complaint. |
| No `READ_MEDIA_VIDEO / READ_MEDIA_AUDIO / READ_MEDIA_IMAGES` (API 33+) | **P1:** `READ_EXTERNAL_STORAGE` is capped `maxSdkVersion=32`, `WRITE_EXTERNAL_STORAGE` capped 29. On Android 13+ the app has **no declared media-read permission**, so reading back its own MediaStore entries / Gallery visibility path is on an undeclared permission. |
| `allowBackup="true"` | **P2:** backs up Room DB (incl. **plaintext WebView cookies**, §2.5) and DataStore (incl. vault PIN hash, §7) to the user's Google backup. |
| `usesCleartextTraffic="false"` | Good. No `networkSecurityConfig` — default is fine given this flag. |
| Deep link: `VIEW` + `https`, no host/path/`autoVerify` | **P2:** any `https://` link can open the app; no App Links verification. Combined with §2.2 (no URL validation), a tapped link flows straight to `resolveUrl`. |
| No `RECEIVE_BOOT_COMPLETED` | Download resume after reboot depends on the service/WorkManager setup — not verified here. LOW (unverified, not asserted broken). |

---

## 7. Settings / vault / MediaStore / Watch Later / browser

### 7.1 `SettingsRepository` — P1/P2
- **No `.catch {}`, no corruption handler, no `IOException` handling on
  either DataStore** (same for Watch Later). If the preferences file is
  corrupt, the Flow throws and every collector (settings UI, download engine
  reading `speedLimitUnlimited`/`maxTasks*`) fails — no fallback to defaults
  is coded. **P2 (data-loss / boot-failure risk).**
- **Vault PIN: SHA-256 unsalted, no salt/pepper/iterations**
  (`sha256()`, `setVaultPin()`, min length 4). A 4-digit PIN has 10,000
  possibilities; an offline attacker with the hash (via backup/root, §6.2)
  brute-forces it trivially. `verifyVaultPin()` uses `MessageDigest.isEqual`
  (constant-time — good) on hex strings. **P1 for a "private vault" feature.**
- `setDownloadPath()`: no validation/sanitisation — any string is persisted
  and later used as a download directory. `downloadPath` default
  `"/Download/VYRO"` is ambiguous (absolute-looking, not a real path). LOW.
- Several stored settings are read in few places (`downloadSubtitles`,
  `autoShowCaptions`, `crashReportsEnabled`, `statusSaverEnabled`) — their
  end-to-end wiring (setting → behaviour) was not verified; treat as
  **unverified, LOW**.

### 7.2 `MediaStoreScanner` — mostly sound
Correct primary mechanism (`MediaScannerConnection.scanFile`, async, never
blocks). Failures are **swallowed silently** (`runCatching`): if the scan
fails and the fallback also fails, the file is simply invisible in Gallery
with no error surfaced. Fallback: API <29 inserts via deprecated `DATA`
column (reachable: `minSdk=26`); API 29+ retries the scan once. MIME fallback
for unknown extensions is `video/mp4` — an unknown audio extension would be
registered as video. LOW–MEDIUM.

### 7.3 `WatchLaterRepository` — P2
- `toggle()` is **read-then-write non-atomic**: `items.first()` then a
  separate `edit{}` — two concurrent toggles can lose one. `isSaved()` loads
  the whole list via `first()`. No size cap on the `stringSet` — unbounded
  growth slows every read/write and risks DataStore transaction limits. List
  is `sortedBy { title }`, not insertion order. **P2.**
- Encoding is sound (tab-separated, `URLEncoder`-escaped, 9 fields);
  `decode()` `runCatching` → corrupt entries are **silently dropped**
  (silent data loss, LOW).

### 7.4 Browser — `BrowserViewModel` / `BrowserScreen`
- Bookmarks/history are **in-memory only** (capped at 50) — reset on every
  app restart (BUGS doc Round 5 already notes this; still true). **P2
  (data loss, known).**
- `shouldInterceptRequest` reads `dnsProtection` — a Compose `mutableStateOf`
  — **from a WebView background thread** (snapshot-state read off the main
  thread; stale/unsafe). P2/LOW.
- `AndroidView update`: `if (webView.url != state.currentUrl)
  webView.loadUrl(state.currentUrl)` — redirect churn can re-trigger loads.
  P2/LOW.
- WebView factory: JS/DOM enabled, cookies accepted. FAB → `onDownloadVideo`
  → `bridge.resolveUrl` → **Python (H1)**. All other browser taps (sites,
  bookmarks, history, DNS sheet) are ViewModel/state only.
- See §2.6 for the sticky-`detectedVideoUrl` bug and the naive URL sniffing.

---

## 8. Cross-cutting: threading, lifecycle, UI misc

- **P1 — `DownloadsViewModel.moveToVault` copies on the main thread.**
  `moveToVault` does `file.copyTo(dest, overwrite = true); file.delete()`
  and is called from `rememberCoroutineScope` (Main) in `DownloadsScreen`.
  Copying a 100 MB+ file on the main thread = dropped frames / ANR risk.
  (The `runCatching` wrapper does not change the thread.)
- **P2 — `DownloadsViewModel` refresh loop polls every second forever**
  (`while (isActive) { refresh(); delay(1_000) }`) while the back-stack entry
  lives — battery, not crash — even though `queue.tasks` is already a
  `StateFlow` that could be collected instead. `lastBytes` map is never
  pruned (slow growth, DownloadManager path only).
- **P2 — `PlayerManager`**: position runnable posts every 250 ms until
  `release()` — `PlayerScreen`'s `DisposableEffect(videoId)` does release
  correctly; no post-release read found. `setQuality` Auto branch calls
  `setMaxVideoSizeSd()` then `clearVideoSizeConstraints()` (contradictory,
  harmless). MergingMediaSource audio URL can expire mid-playback.
  `PlayerScreen.kt:220` reads `manager.exoPlayer.bufferedPosition` **during
  composition** — ExoPlayer state read outside its listener; stale/tearing-prone;
  should flow through `positionRunnable` state. `PlayerScreen.kt:122`
  `remember { PlayerManager(...) }` builds ExoPlayer during composition —
  heavy but not a crash.
- **P2 — `MainActivity`**: `playVideo` resolve runs in
  `rememberCoroutineScope` — cancellation abandons the blocking Python call
  (thread keeps running). Player route carries long encoded googlevideo URLs
  (works, but fragile). `Uri.fromFile(File(filePath))` for Downloads/Library
  onPlay (`:512,524`) — `file://` URI passed to PlayerScreen/ExoPlayer; works
  for local files. `LaunchedEffect(Unit)` shows the All-files prompt on
  **every launch** if ungranted — the `VyroConfirmSheet` is therefore open at
  startup on this phone (almost certainly ungranted); the first thing the user
  taps may be this sheet, not Home (UX/interaction confound for the tap-crash
  reports).
- **P2 — `HomeViewModel`**: `loadTrendingCache` does `JSONArray(readText())`
  + `getJSONObject(i)` unwrapped, but the sole caller wraps it
  (`runCatching { … }.getOrDefault(emptyList())`). Safe. `saveTrendingCache`
  wrapped in `runCatching`. Safe.
- **P3 — `DownloadsScreen.kt:244-250` share**: `FileProvider.getUriForFile`
  in `runCatching` with `Uri.fromFile` fallback — safe (same fallback issue
  as §3.19 in the EngineDownloadQueue path).
- **P3 — `Components.kt`**: duplicate `alpha` import (harmless).
  `LoadingState` / `VideoGridSkeleton` call `rememberInfiniteTransition`
  unconditionally — safe (contrast `BigVideoCard`, §1 H5).
- **P3 — `HomeScreen` factory pattern**: the round-12 explicit factory as a
  **default parameter** re-evaluates the factory object per recomposition;
  works, fragile. Same pattern in `DownloadsScreen.kt:108-118` (with
  `remember { EngineDownloadQueue(...) }` inside the default arg).
- **P3 — `SupaspeedApp.appContext`** is a static global context used by
  `DownloadsViewModel.scanNewlyCompleted` — works, code smell.

---

## 9. Fake / placeholder / hardcoded / dead code

- **Grep result: zero `TODO`/`FIXME`/`XXX`, zero `dummy`/`fake`** (other than
  comments explicitly saying "no fake …"). No seeded demo videos, no
  fabricated media, no fake notifications/playlists/episodes — the code
  repeatedly asserts this (`HomeViewModel.kt:49`, `NotificationsScreen.kt:55`,
  `PlaylistsScreen.kt:51`, `PlayerScreen.kt:519`). **Clean on fabrication.**
- "Placeholder" hits are all legitimate: UI hint text
  (`"Search Google or type a URL"`, `"https://example.com"`,
  `"4–8 digit PIN"`), skeleton loading placeholders, and
  `DownloadRepository.kt:118` `enqueuePlaceholder` (a real Room placeholder
  row, not fake media).
- **Hardcoded URLs:** `SUPPORTED_SITES` home pages (fine);
  `https://www.youtube.com/results…`, `/feed/trending` (by design);
  `https://www.google.com` default + search fallback; and
  `SettingsScreen.kt:270` share text `https://supaspeed.pro` — **an
  unverified marketing domain** (no evidence it resolves / is owned). LOW.
- **Dead / redundant code (remove in rebuild, Phase 7):**
  - `DownloadManagerQueue` (~100 lines in `DownloadsViewModel.kt`) — a whole
    second download implementation (Android DownloadManager) with a stale
    comment saying the engine "should be adapted to this interface when it
    lands" — it HAS landed (`EngineDownloadQueue` is used). Its `enqueue`
    uses `video.videoUrl` directly as the download URL (a YouTube watch-page
    URL, not media — it would "download" an HTML page) and
    `setDestinationInExternalPublicDir(... "VYRO/${sanitize}.${formatId}")`
    (formatId as extension). Dead in the current UI, but wrong if ever used.
    Its `refreshFromDownloadManager`, `queryAll`, `lastBytes` and metadata
    prefs go with it.
  - `YtDlpBridge.extractFormats()` = alias of `resolveUrl()` — pure
    duplication. `YtDlpBridge.ytDlpVersion()` — no caller; also means **no
    yt-dlp update/version check exists at runtime**. `YtDlpBridge.callText()`
    — trivial wrapper. `DownloadModels.bestStreamUrl()` — no caller; returns
    a silent DASH stream if ever reused. `bestCombinedFormat` / `hasAudio`
    — no caller in the download engine (used for playback).
  - `userPausedIds` — written, never read.
  - `SpeedTracker.totalBytes` — written, never read.
  - `DownloadDatabase.getCompletedFlow()` / `deleteAllCompleted()` — no
    in-engine caller.
  - `BrowserViewModel` bookmarks/history persistence — absent (in-memory only).

---

## 10. BUGS doc — fixed vs still open (`docs/BUGS-2026-12-04.md`)

The doc ends at **Round 10 add (~01:17, 2026-12-05)**. It does **not** cover
Rounds 11–12 / builds #37–#38 / the "app closes on tap" crash.

| Doc claim | Status in current working copy |
|---|---|
| Bug 1 silent video (merge B) — "FIXED IN CODE" | Implemented (`pickVideoDownload` + `MediaMerger` + `.mkv` rule + `-f` fix Round 6). **Not verified on-device in the doc**; merge-failure reason now surfaced (Round 9 §6). Still open as a verification item. |
| Bug 2 audio option — "FIXED IN CODE" | Browser routes through FormatSheet. **Open:** MP3 label vs real ext (§5). |
| Bug 3 save to phone — "FIXED IN CODE" | Permission sheet + banner + `MediaStoreScanner`. **Open:** depends on `MANAGE_EXTERNAL_STORAGE` (§6.2); private-folder files still invisible. |
| Bug 4 ugly dialogs — "FIXED IN CODE" | Zero `AlertDialog(` in code per doc; not re-grepped here. |
| Bug 5 player ugly — rebuilt | Rebuilt Netflix-style; cast is a placeholder, Episodes/Next empty states (honest, per doc). |
| Bug 7 missing `ytdlp_bridge.py` — fixed | File exists in working copy. |
| Round 5 Bug 2 download-vanishes-at-100% — fixed | Merge-at-99% + `finishTask` file-exists guard + Failed section. Implemented. |
| Round 5 Bug 5 DNS search failure — fixed | Flat-search fallback implemented. **Open as verification:** fallback host is assumed from one phone; `ytsearch` DNS failure root cause (phone DNS blocking the API host) never diagnosed. |
| Round 8 slow trending — fixed | Fast path first (flat search-page). Implemented — but see §12: trending still took 18.7 s in the VM test. |
| Round 9 silent player — fixed | Combined-stream-first playback. Implemented. |
| Round 10 expired URLs — fixed | **NOT fixed in effect: the re-resolve branch is unreachable (§3.4).** Code exists; execution path does not. |
| Round 10 ABI split (arm64-only, smaller APK) | **Reverted in working copy:** `app/build.gradle.kts:28-30` is back to universal 4-ABI (comment cites build #35 crash). Size saving lost; doc's size estimate no longer applies. |
| "No build / no on-device test" blocker (throughout doc) | **Still the dominant open item** — nearly every "FIXED IN CODE" entry in the doc is explicitly unverified on-device. |

---

## 11. Cross-cutting gaps (not owned by one file)

- **No structured error codes.** The brief requires `INVALID_URL`,
  `UNSUPPORTED_PLATFORM`, `EXTRACTION_FAILED`, `NETWORK_TIMEOUT`,
  `RATE_LIMITED`, `MEDIA_UNAVAILABLE`, `STORAGE_ERROR`,
  `PROCESSING_FAILED`, `DOWNLOAD_CANCELLED`. Today there is one generic
  string per layer and a 4-pattern `friendlyError()` (§2.3).
- **No structured logging.** The only logging found in the audited files is
  `Log.e` in `MediaMerger.kt:93` for ffmpeg errors. No job-state log, no
  extraction log, no breadcrumb trail for the crash handler to attach.
- **No health checks.** Nothing verifies the engine end-to-end at startup
  (Python start, yt-dlp import, a cheap resolve, ffmpeg presence, writable
  download dir). A broken engine is discovered only by the user tapping
  something.
- **No temp cleanup.** No startup orphan sweep; `.mkv.merged.tmp` never
  cleaned (§3.12); no size cap on Watch Later (§7.3).
- **No backpressure / bounded concurrency discipline.** 64 concurrent
  requests against a 5-per-host OkHttp limit (§3.17); 1 s polling loops;
  unbounded `while` loops.

---

## 12. Local test evidence (actually executed, VM, 2026-12-05 ~11:35–11:45 +06)

Environment: this VM, `python3` 3.12.3, `ffmpeg` 8.1.2, yt-dlp **2026.11.23**
(reinstalled during the audit — `import yt_dlp` initially failed with
`ModuleNotFoundError`; the package was present under
`~/.local/lib/python3.12/site-packages` but not importable until reinstalled
with `pip install --break-system-packages yt-dlp`). Tests ran against the
working-copy bridge at `app/src/main/python/ytdlp_bridge.py`, directly — no
Android involved, so these numbers describe the **Python extraction layer
only**, not the on-device Chaquopy path.

| Test | Result |
|---|---|
| `version()` | `2026.11.23` |
| `search_json("lofi beats")` | **2.6 s**, 10 results, first = "lofi hip hop radio 📚 beats to relax/study to" (`https://www.youtube.com/watch?v=rFZHOHl-L8A`) |
| `trending_json()` | **18.7 s**, 20 results (the "fast path" is not fast — 19 s in the VM) |
| `resolve_json(<lofi livestream>)` | **2.1 s**, 8 formats (live streams have a small format set — expected) |
| `resolve_json("")` | 0.0 s → `RuntimeError: No video URL given` (correct, specific) |
| `resolve_json("not a url")` | 0.7 s → generic `Could not open this video` (error class lost) |
| `resolve_json("https://")` | 0.1 s → generic `Could not open this video` |
| `resolve_json("https://www.youtube.com/watch?v=xxxxxxxxxxx")` | 2.4 s → generic `Could not open this video` (indistinguishable from a network failure) |
| `resolve_json("https://youtu.be/dQw4w9WgXcQ")` | 3.3 s → OK, resolves to "Rick Astley — Never Gonna Give You Up (Official Video) (4K Remaster)" (short URLs work) |
| `resolve_json(<playlist URL>)` | 7.3 s → OK, but **silently returns the first video only** ("Deep Learning State of the Art (2020)") — no indication a playlist was collapsed |
| `resolve_json("http://127.0.0.1:8080/video.mp4")` | 0.1 s → yt-dlp **actually attempted the connection** ("Connection refused" from the generic extractor) — **SSRF guard absent, confirmed live** |
| `resolve_json("file:///etc/passwd")` | 0.1 s → rejected by yt-dlp itself (`Could not open this video`) — the app never checks, yt-dlp does |
| `resolve_json("https://vimeo.com/76979871")` (public video) | **FAILS after 17.5 s** → generic error |
| `resolve_json("https://www.tiktok.com/@tiktok/video/7258941442946710830")` | **FAILS after 19.6 s** → generic error |
| `resolve_json("https://www.dailymotion.com/video/x8z3x5y")` (bogus id) | **60.5 s** for one call → generic error (worst-case latency confirmed; Kotlin retries the whole thing once more) |

What these numbers prove: (1) YouTube search/resolve works from the VM and
is fast when the network is healthy; (2) trending is slow even on the "fast
path" (18.7 s); (3) a dead URL can spin for a full minute per call, ~2 min
per user action after the Kotlin retry; (4) non-YouTube platforms do **not**
resolve in this environment; (5) the SSRF hole is real, not theoretical;
(6) every failure collapses to one string, so the user cannot tell "no
network" from "video is private" from "platform unsupported".

**Not tested locally (cannot run here):** any Kotlin/Android behaviour, the
on-device Chaquopy start, the chunked downloader against real servers, the
ffmpeg-kit merge, Room, notifications, or the tap-crash. Those need the
GitHub build + the phone.

---

## 13. Prioritised rebuild plan (Phases 2–7)

Work in this order. UI, screens, navigation, branding and assets are
preserved throughout — the rebuild is the engine underneath.

### Stage A — Tap-crash triage (do first, smallest change, highest value)
1. Run the §1 diagnostic matrix on the phone and record the outcome.
2. Fix `getItemAt(0)` in `HomeScreen.kt:147` and `ExploreScreen.kt:103`
   (guard `primaryClip != null && itemCount > 0`).
3. Hoist the conditional `rememberInfiniteTransition` out of `if
   (isRendering)` in `BigVideoCard`.
4. Harden the Python boundary: never blind-retry `Python.start()`/module
   import; retry only transient network/Java errors and only if
   `Python.isStarted()`; surface a one-time "engine failed to start" state
   instead of re-invoking Python on every tap; defer `loadTrending()` until
   after first paint so a native failure cannot masquerade as a tap crash.
5. Crash-log improvements: write the `filesDir` copy first, add
   last-bridge-method + `pythonStarted` flag + last-tap breadcrumb, stop
   hardcoding the version string. Add the missing `proguard-rules.pro` file
   or drop the reference.
6. Check the CI build log for the yt-dlp version embedded in #30 vs #38
   (H1b); **pin yt-dlp** (`pip { install("yt-dlp==<version>") }`) either way.

### Stage B — Extraction manager (Python + Kotlin bridge)
7. URL detection/normalisation + SSRF guards: allowlist `http(s)` only;
   reject loopback / RFC-1918 / link-local / non-standard ports; normalise
   `youtu.be`, `m.youtube.com`, `youtube.com/shorts/`, `music.youtube.com`;
   detect playlists and report them instead of silently collapsing to the
   first video; early, specific error for malformed URLs.
8. Per-platform adapters: keep yt-dlp as the engine, but add a capability
   matrix (YouTube verified; every other platform **unverified until a real
   resolve succeeds** — never claim support not verified, never bypass
   auth/paywalls/DRM/private content, never fabricate media URLs). YouTube
   search/trending stay YouTube-only and say so.
9. Preserve yt-dlp's error class through the bridge: map
   `DownloadError`/`ExtractorError`/`HTTPError` (403/429/private/geo-block/
   age-gate/login-required/unavailable) to structured codes
   (`INVALID_URL`, `UNSUPPORTED_PLATFORM`, `EXTRACTION_FAILED`,
   `NETWORK_TIMEOUT`, `RATE_LIMITED`, `MEDIA_UNAVAILABLE`, …) and surface
   them in the UI. Kill the one-string collapse.
10. Bounded retries with exponential back-off and a total deadline (search /
    trending / resolve); one retry max for deterministic failures (none);
    make Python calls cancellable where possible; add a runtime yt-dlp
    version/health check (`ytDlpVersion()` wired to a real caller).
11. Cookies: stop persisting raw WebView cookies in Room (or encrypt +
    scope per-host + expire them); never send a host's cookies to another
    host; never back them up.

### Stage C — Download manager
12. **P0 fixes:** require `206` + matching `Content-Range` when a `Range`
    was sent (else fail/restart single-stream); assert per-chunk byte counts
    (no short reads, no sparse holes); verify the final file (expected size
    from the probe, and size-vs-yt-dlp `filesize` cross-check) before
    `COMPLETED` — never stamp a non-empty file complete.
13. Make the Round-10 re-resolve actually reachable (re-resolve on
    `QUEUED`-after-`FAILED`/`PAUSED` and on crash-restart, before the probe;
    validate `chunkJson` against the part file and the (possibly new) total,
    and reset resume state when the format/size changed).
14. Concurrency: `ConcurrentHashMap` for `jobs` (or guard all access with
    the mutex); ordered/joined progress persistence (no fire-and-forget
    overwriting terminal status); cancel-then-delete ordering (await job
    termination before deleting files); status guards on
    `pause/resume/cancel`; reset `MERGING` (and `FAILED` with back-off) on
    crash-restart; exponential-backoff retry with a retry counter; per-chunk
    retry.
15. `DownloadService`: count `MERGING` as active (no `stopSelf()` mid-merge);
    make `stop()` actually stop downloads; `runCatching` around
    `startService`; bounded OkHttp dispatcher (raise per-host limit or lower
    chunk count); `withContext(Dispatchers.IO)` inside `ChunkedDownloader`;
    pause on network loss; fix `isWifiNow` (no network ⇒ false).
16. Storage: pin the download directory per task at enqueue time (never
    re-derive it from current permission state); free-space check before
    download/merge (merge needs ~2×); startup orphan temp-file sweep
    (`.part`, `.video.part`, `.audio.part`, `.merged.tmp`, `.mkv.merged.tmp`);
    replace `runBlocking` in `enqueuePlaceholder` with a suspending call;
    duplicate-enqueue guard; atomic trash/restore (don't delete the row until
    the file move succeeds); fix `localUri()` to return null instead of
    `Uri.fromFile`; clamp notification percent; fix notification-id collision
    (`id % 10_000` → unique ids).
17. `DownloadPaths.sanitizeFileName`: strip control chars/newlines, reject
    leading `.`/`..`, validate `ext` (no `/`).

### Stage D — Media processing
18. `MediaMerger`: add a timeout; verify the output (exists, size > 0,
    probe duration/streams via ffprobe-equivalent or ffmpeg `-i` parse)
    before renaming as final; build the command as an argument array (no
    shell string interpolation) or quote paths defensively; key the
    `.mkv` rule on **codec**, not extension; fall back gracefully when the
    expected stream layout is absent. Fix the "MP3 320K" label (real `.mp3`
    needs `ffmpeg-kit-audio` + transcode, or rename the option to the real
    container).

### Stage E — Format selection + UI truth
19. Fix scoring so resolution/bitrate dominate file size
    (`bestVideoFormat`, `bestAudioFormat`); treat blank `acodec` as
    "unknown — verify", not "combined"; warn (don't silently ship) when a
    plan has no audio; replace the hardcoded FormatSheet qualities/sizes with
    the **resolved formats and their real sizes**; allow unknown-size
    downloads (streaming GET fallback) instead of throwing when the probe
    finds no `Content-Length`.
20. Fix the sticky `detectedVideoUrl` (clear on navigation); make the
    video-URL sniffing precise (host + path patterns, not substrings).
21. Move `moveToVault` file copy off the main thread; replace the 1 s
    refresh poll with collecting the `tasks` StateFlow.

### Stage F — Reliability, logging, quality
22. Structured error codes end-to-end (see §11); structured logging
    (job-state transitions, extraction attempts, merge results) with a
    breadcrumb trail for the crash handler; startup health check (Python
    start, yt-dlp import + version, ffmpeg presence, writable download dir).
23. DataStore `.catch {}` + corruption fallback to defaults (Settings and
    Watch Later); make `WatchLater.toggle()` atomic (single `edit{}`); cap
    the Watch Later set; persist browser bookmarks/history (or drop the
    feature honestly); salt + stretch the vault PIN (or drop the vault until
    it is done properly); `allowBackup` — exclude the Room DB / cookies from
    backup (or encrypt); add `READ_MEDIA_*` permissions for API 33+ and
    resolve the `MANAGE_EXTERNAL_STORAGE` policy story.
24. Delete the dead code (§9): `DownloadManagerQueue` + its refresh path,
    `extractFormats` alias, `callText`, `bestStreamUrl` (or fix it),
    `userPausedIds`, `SpeedTracker.totalBytes`, unused DAO methods.
    Fix the stale Chaquopy "15" comment; fix the stale
    `https://supaspeed.pro` share URL or verify the domain.
25. Bump `targetSdk`/`compileSdk` when the build allows; pin all
    dependencies; add a real migration instead of
    `fallbackToDestructiveMigration` (or accept and document the wipe).

### Stage G — Tests (Phase 6, real tests only — never claim a test passed unless it executed)
26. Locally runnable: Python bridge tests (URL detection, SSRF rejection,
    extraction success/failure, invalid URLs, playlist handling, retry and
    timeout behaviour, error-class preservation); merge correctness with
    system ffmpeg (stream-copy, `.mkv` rule, codec-based container choice,
    output verification); temp cleanup; concurrency / large-file / retry /
    cancellation tests against a local HTTP server (Range-206 behaviour,
    200-instead-of-206, truncated responses, connection drops).
27. Android parts (cannot run locally): verify by pushing and asking the
    parent to watch the GitHub build, and by careful code review. On-device
    verification (phone): the §1 diagnostic matrix, a real YouTube download
    end-to-end, a merge with audio, a pause/resume across app kill, a
    retry after network loss, and the supported-platform checks in §2.6.
28. Fix every verified critical bug found by the stress test; report actual
    numbers only.

---

## 14. What is sound — preserve this

- 64 KB streaming buffers (no whole-file buffering); per-chunk
  `RandomAccessFile` offsets; bounded `SpeedTracker` window.
- `MediaMerger` converts a missing native library into `Failure` instead of
  crashing; the `-f` container flag and the `.mkv` rule (Rounds 5–6) are
  correct mitigations for real past failures.
- `finishTask` no longer fakes the size (the old `coerceAtLeast` bug is
  fixed); the 99%-during-merge UX guard and the Failed section with a real
  reason + Retry are reasonable.
- `pickVideoDownload` video+audio pairing logic is sound (modulo the scoring
  and blank-`acodec` issues in §5).
- `MediaStoreScanner` primary mechanism is correct; the fallback design is
  sound.
- `WatchLaterRepository` encoding is sound; `verifyVaultPin` uses
  constant-time comparison; `usesCleartextTraffic=false`; the vault PIN is
  stored as a hash, not plaintext; no cookie value is logged anywhere.
- No fake progress, no simulated completion, no hardcoded responses, no
  seeded demo content anywhere in the audited code — the engine reports real
  state (even when that state is a failure).
- The UI itself (screens, navigation, branding, assets) is out of scope for
  the rebuild and is preserved as-is; only the engine underneath changes.

---

*Audit completed 2026-12-05 ~11:50 +06 by the VYRO engine-rebuild coordinator
(3 audit passes + coordinator's own full read + local Python bridge tests).
Next: Stage A–G of §13, module by module, pushed per coherent stage, with
real test results recorded in `docs/ENGINE-REBUILD-2026-12-05.md`.*
