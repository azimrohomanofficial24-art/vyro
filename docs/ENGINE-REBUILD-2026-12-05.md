# VYRO Engine Rebuild — 2026-12-05

Companion to `docs/ENGINE-AUDIT-2026-12-05.md` (Phase 1 audit, read it
first). This file records what was actually rebuilt, stage by stage,
with the real test results for each stage. Nothing here is claimed
without evidence: every number below comes from a test or build that
really ran.

## Reconciliation (2026-12-05 ~11:50 +06)

- Remote HEAD before this work: `4d9bdfa` (Stage A, v1.2.9).
  Verified via the GitHub API: commit `4d9bdfa` is the Stage A
  commit, its parent `00d26d2` is the Phase 1 audit commit
  (so `docs/ENGINE-AUDIT-2026-12-05.md` IS on remote), and the local
  `app/proguard-rules.pro` blob SHA matches remote exactly
  (`d78521acc541a9eff13f67358060de158e9d7344`).
- Local git HEAD is stale (`9926536`, round 6) and `git status` is
  misleading — pushes go through `push-files`, which does not update
  the local git index. Reconciled by content instead: every local
  file's mtime predates the Stage A push (05:48 UTC), so the local
  tree == remote `4d9bdfa` except `.github/workflows/android.yml`
  (local copy has the old upload path; remote was edited via the web
  UI — always excluded from push manifests, per the workflow-file
  rule). No unpushed work was lost or duplicated.
- Build #40 (Stage A, commit `4d9bdfa`) SUCCEEDED — 3m 55s, artifact
  `vyro-debug-apk` 67.6 MB, sha256
  `3d94bda6c2c700ebbab2ef94dae09ccc65dfe2ae9b49124b0185bc64b031e6db`,
  run https://github.com/azimrohomanofficial24-art/vyro/actions/runs/47485661444
  (run #39 also succeeded in 5m 7s). On-device test of #40 pending.

## Stage B1 — Extraction: URL detection + structured errors (v1.3.0, code 6)

### What was broken (audit §2.2, §2.3, §2.4, §2.6)

- No URL validation anywhere: any string reached yt-dlp, including
  `file://`, loopback and private-network URLs (SSRF surface).
- Every failure collapsed to one generic line — a private video, a
  rate limit and a dead network all looked identical, and the UI
  could not tell the user what actually happened.
- Retries were blind: deterministic failures (private video, bad
  URL) were retried, doubling the wait; transient failures got the
  same treatment as fatal ones.
- Playlist URLs silently collapsed to their first video.
- Cookies captured in the in-app browser were sent to any host the
  bridge resolved.
- No runtime health check for yt-dlp / the extractor registry.

### What was built

**Python — `app/src/main/python/ytdlp_bridge.py`**
- `detect_url(url)` — pure (no network): platform
  (youtube/facebook/instagram/tiktok/x/pinterest/reddit/vimeo/threads/
  unknown), kind (video/shorts/live/playlist/channel), video/playlist
  ids, normalised URL (`youtu.be`, `m.youtube.com`,
  `music.youtube.com`, `/shorts/<id>` → canonical watch URL).
  Detection never fetches, so a crafted short link cannot make the
  detector request an arbitrary host.
- `validate_url(url)` — SSRF guard, runs before any network call:
  `http(s)` only, no embedded credentials, no `localhost`, no
  loopback / RFC-1918 / link-local / multicast / unspecified
  addresses, ports 80/443 only, length cap.
- Structured errors: every failure raises `[CODE] message`
  (`INVALID_URL`, `UNSUPPORTED_PLATFORM`, `EXTRACTION_FAILED`,
  `NETWORK_TIMEOUT`, `RATE_LIMITED`, `MEDIA_UNAVAILABLE`).
  `_classify_error()` maps yt-dlp/HTTP errors (403/404/410/429,
  private/login-required/age-gate/unavailable) to codes.
- Transient-only retry: `_extract()` retries once only for timeouts,
  resets and 5xx; deterministic failures fail fast, once.
- `resolve_json()` validates first, reports playlists
  (`is_playlist` / `playlist_count` / `playlist_title` + `platform`)
  while still returning the first video for the player/download
  screens; cookies are attached only for YouTube hosts.
- `health_check()` — no network: yt-dlp version, bridge import,
  extractor count, YouTube-extractor presence.

**Kotlin — `app/src/main/java/com/supaspeed/pro/data/ytdlp/YtDlpBridge.kt`**
- `EngineError` + `EngineErrorCode` (all nine codes from the spec).
- `parseEngineError()` parses the `[CODE]` prefix; `friendlyError()`
  is now implemented through the code, so code and message cannot
  drift apart.
- `callJsonWithRetry()` retries only `NETWORK_TIMEOUT` /
  `EXTRACTION_FAILED`, and only when the bridge module was already
  proven to load (Stage A rule kept).
- New public APIs: `detectUrl()` (early, specific errors on pasted
  links) and `healthCheck()` (called once after Python starts and
  logged — a real caller, no UI change).
- `VideoInfo` gains `isPlaylist` / `playlistCount` / `playlistTitle`
  / `platform` (all defaulted; single construction site, named args).

**UI preserved.** No screen, navigation, branding or asset changed.

### Actual test results (executed in the VM, 2026-12-05 ~12:05 +06)

- `tests/python/test_url_detection.py` — **49/49 pass** (offline).
  Covers all 10 platforms, YouTube normalisation (youtu.be, mobile,
  music, shorts, playlist), lookalike-host rejection, and 16
  malformed/SSRF rejections. One failure found and fixed during the
  run: `http://localhost/video` was not rejected (hostname, not an IP
  literal) — `validate_url` now rejects `localhost` explicitly;
  re-run is 49/49.
- `tests/python/test_bridge_live.py` — **20/20 pass** (real network,
  yt-dlp 2026.11.23, no mocks).
  - Health check: version `2026.11.23`, bridge OK, YouTube extractor
    OK, extractor count > 100.
  - Valid public video (`dQw4w9WgXcQ`) resolves in **4.3 s** with
    **44 formats**, all with URLs, platform `youtube`.
  - Removed video (`00000000000`) → `MEDIA_UNAVAILABLE` in **1.5 s**
    (single attempt — fail-fast confirmed).
  - Loopback / unknown-site / empty resolve → `INVALID_URL` /
    `UNSUPPORTED_PLATFORM` / `INVALID_URL` with no network attempt.
  - Playlist URL → `is_playlist=true`, `playlist_count=2`, in 8.0 s.
  - Search ("lofi hip hop radio") → 10 real results in 2.2 s, all
    with links.

### Build watch needed

- Stage B1 pushed as v1.3.0 (code 6); GitHub build result pending
  from the parent (Kotlin cannot compile in this VM — no
  Java/Gradle/SDK).

### Honest limitations (Stage B1)

- Platform detection is **not** platform support: Facebook,
  Instagram, TikTok, X, Pinterest, Reddit, Vimeo and Threads are
  *detected* only. None has a verified successful resolve yet, and
  no support is claimed for them. Verification is Stage B2 work.
- Per-host cookie persistence (scoped storage + expiry in Room) is
  still open (audit item 11) — Stage B1 only guards the sending
  side (YouTube hosts only).
- Search/trending remain YouTube-only by design and say so.
- The Kotlin side of Stage B1 is verified by code review + the
  GitHub build, not by a local compile (no Android toolchain in
  this VM).

## Stage B2 — Platform verification + Explore tab fix (v1.3.1, code 7)

### Live platform probes (real network, VM, 2026-12-05 ~12:00 +06)

| Platform | Probe URL | Result |
|---|---|---|
| YouTube Shorts | `youtube.com/shorts/dQw4w9WgXcQ` | OK, 2.6 s, 44 formats |
| YouTube Music | `music.youtube.com/watch?v=dQw4w9WgXcQ` | OK, 2.8 s, 44 formats |
| Facebook | `facebook.com/facebook/videos/10153231379946729/` | OK, 1.9 s, 2 formats — **public-video support VERIFIED** |
| Vimeo | `vimeo.com/76979871` | FAIL in 1.3 s: "web client only works when logged-in" — login-gated, **not bypassed** (correct behavior) |
| Instagram / TikTok / X / Pinterest / Reddit / Threads | — | **Not verified.** No confirmed-public test URL was available in-session; detection works, resolve is unproven, no support claimed. |

Capability matrix after B2: **YouTube verified. Facebook verified
for public videos** (2 formats only — the extractor returns few
streams for this video; quality coverage is thin). **Vimeo:
login-gated** — the app reports `MEDIA_UNAVAILABLE` and does not
attempt credential bypass. All others: detection only.

One classifier gap found by the Vimeo probe and fixed in B2:
yt-dlp's wording is "logged-in", which the Stage B1 classifier did
not match ("login required" only), so it fell through to
`EXTRACTION_FAILED`. The classifier now also matches "logged-in",
"log in" and "requires login" → `MEDIA_UNAVAILABLE`. Verified
offline against the exact Vimeo message; URL-detection suite still
49/49.

### Explore tab fix (user report 2026-12-05 12:01 +06)

Report: *"Explore navbar and onno search bar kaj kore na"* — the
Explore bottom-nav item and the other search bar do not work.
Build the user was on is unconfirmed (#38/1.2.8 or #40/1.2.9).

What was verified from the code (no guessing):
- Route `explore` IS registered (`MainActivity`, `composable("explore")`).
- Bottom-nav tap IS wired (`navigateTab`: `popUpTo("home")` +
  `launchSingleTop`, no-op on the current tab).
- `SupaspeedSearchBar` IS wired (typing → `onQueryChange`, IME
  Search → `viewModel.search`).
- So the failure is at runtime, when `ExploreScreen` composes.

Root cause found: `ExploreScreen` was the **only** screen still
creating `HomeViewModel` — the app's only `AndroidViewModel` — with
a bare `viewModel()` call. `HomeScreen` got an explicit factory in
round 12 and build #38 opened after that; builds #35–#37 crashed
on launch with the identical pattern on Home. Every other screen
in the app already uses an explicit factory. Fix: `ExploreScreen`
now builds `HomeViewModel` with the same explicit factory
(`HomeViewModel(applicationContext as Application)`), matching
`HomeScreen`/`DownloadsScreen` exactly. No visual or navigation
change.

Still to confirm on-device (needs the parent to ask the user):
which build he was on, and whether tapping Explore crashed the app
or silently did nothing. If it silently did nothing on #40, the
factory theory is wrong and the next step is the crash log /
diagnostic matrix — recorded here honestly, not assumed.

### Stage C — download manager (audit §3), 2026-12-05 ~12:15 +06 — v1.3.2

Implemented by a subagent, verified by hand-tracing (no local
compile possible in this VM). All 18 audit items done:

- **P0 — Range-206 enforcement.** A Range request must return 206
  with a `Content-Range` matching the exact requested `start-end`;
  200 / wrong range / no header throws `RangeNotHonoredException`
  (never retried); `download()` then deletes the part file and
  restarts as one plain stream from 0. `probe()`'s Range-GET
  fallback only trusts a real 206+Content-Range.
- **P0 — per-chunk byte-count assertion.** Expected bytes =
  `end-start+1`, Content-Length cross-checked when present;
  short reads throw `RetryableDownloadException`. No sparse holes
  can pass as complete.
- **P0 — final verification before COMPLETED.** Single-stream
  output must exist, be non-empty, and equal the probed total
  exactly. Merged output is plausibility-checked (≥50% of combined
  total) before part files are deleted, and again in the
  already-finished fast path — the old "any non-empty file =
  complete" fast path is gone. Deliberately NOT done: exact
  equality for merged output (container overhead makes it
  impossible) and the yt-dlp `filesize` cross-check (`filesize` is
  often `filesize_approx`, so it would false-fail).
- **P0 — re-resolve reachable.** Root cause confirmed: `resume()` /
  `resetInterruptedTasks()` always set QUEUED first, so the old
  FAILED/PAUSED branch could never fire. Now every (re)start with
  a stored URL re-resolves fresh URLs first; the exact stored
  `formatId` is preferred (keeps quality + part files); only if
  that format is gone does it fall back to spec resolution, and
  then resume state is reset (part files deleted, chunk state
  cleared). Persisted chunkJson is validated against part-file
  length and chunk layout.
- **P1 — concurrency.** `jobs` is now `ConcurrentHashMap`;
  `userPausedIds` removed (written, never read); new
  `networkPausedIds` IS read. Pause/resume status writes are
  serialised under `queueMutex` with `kickQueue()`.
- **P1 — progress vs terminal status.** DAO
  `updateProgressIfDownloading` / `updateMergedProgressIfDownloading`
  (`WHERE status='DOWNLOADING'`); throttled ticks serialised
  through FIFO-fair `progressMutex`; final chunk snapshots persisted
  in `finally` via status-neutral `updateChunkProgress` under
  `NonCancellable`, so sub-500 ms finishes/pauses no longer leave
  stale chunkJson.
- **P1 — cancel() ordering.** Cancels the job, `join()`s it (its
  finally + PAUSED handler run first), then deletes temp + final
  file + row. COMPLETED rows are ignored (use deleteCompleted).
- **P1 — status guards + crash-restart.** `pause()` only for
  DOWNLOADING/MERGING/QUEUED; `resume()` only for PAUSED/FAILED
  (FAILED resume = manual retry, retry counter reset).
  `resetInterruptedTasks()`: MERGING → QUEUED (was orphaned
  forever; `getActive()` now includes MERGING); FAILED stays FAILED.
- **P1 — retry with backoff.** Persisted `retryCount` (new Room
  column, real migration v2→3), max 3 attempts, 2s/4s/8s backoff,
  transient-only (`IOException`, HTTP 429/5xx, timeout, unreadable
  probe size); cancellation never retried. Per-chunk: max 2
  retries, 1s/2s, from the chunk's current offset.
- **P1 — DownloadService.** MERGING counts as active in all three
  filters (no more `stopSelf()` mid-merge); `ACTION_STOP` calls
  new `repository.pauseAllActive()`; `stop()` wrapped in
  `runCatching`. OkHttp dispatcher `maxRequests=64`,
  `maxRequestsPerHost=64` (worst case 4 tasks × 2 streams × 8
  chunks). `probe()`/`download()` wrapped in
  `withContext(Dispatchers.IO)`. `onLost` pauses active downloads
  and records ids; `onAvailable` auto-resumes exactly those
  (manual pauses never auto-resume). `isWifiNow`: no network now
  returns `false` (was `true`).
- **P2 — pinned dir + free space.** Dir pinned at enqueue via the
  placeholder `filePath`; free-space check before download (total
  + 16 MB margin) and before merge (parts sum + margin); failure
  is `STORAGE_ERROR`.
- **P2 — orphan sweep.** `sweepOrphanTempFiles()` in
  `resetInterruptedTasks()` before `kickQueue()`: scans both
  download dirs, deletes `*.part`/`*.video.part`/`*.audio.part`/
  `*.merged.tmp` (incl. `.mkv.merged.tmp`) with no owning
  QUEUED/DOWNLOADING/PAUSED/MERGING/FAILED task.
- **P2 — runBlocking removed.** `DownloadRepository.enqueue` is
  now `suspend fun`; call sites updated (`DownloadQueue.enqueue`,
  `EngineDownloadQueue.enqueue`, `DownloadsViewModel.enqueue` via
  `viewModelScope`, `MainActivity.doEnqueue` suspend + launched in
  the NavHost's `rememberCoroutineScope` from both click paths and
  the storage-prompt `onDismiss`); dead `DownloadManagerQueue`
  kept compiling via `enqueueNow()` extraction. The `Long` return
  is preserved everywhere.
- **P2 — duplicate-enqueue guard.** New DAO
  `findActiveByVideoAndLabel(videoId, qualityLabel)`; an active
  duplicate returns the existing id. Matched on `qualityLabel`,
  not `formatId` (stored formatId is the concrete yt-dlp id,
  enqueue spec is `v:<height>`/`a:<id>`).
- **P2 — atomic trash/restore.** `deleteCompleted`: row deleted
  only if the move succeeded (also fixed the dead fallback —
  `renameTo` returns `false`, never throws). `restoreTrash`:
  move verified synchronously before returning true; the Room
  insert still lands async immediately after (same scope) —
  residual, noted honestly.
- **P2 — sanitizeFileName.** Strips control chars/newlines,
  `trimStart('.')` (rejects `.`/`..` leading segments), ext must
  match `[A-Za-z0-9]{1,10}` else falls back to `mp4`.
- **P2 — localUri().** `EngineDownloadQueue.localUri()` now
  returns `null` on FileProvider failure instead of
  `Uri.fromFile`. Same fallback found OUTSIDE scope (not edited):
  `DownloadsScreen.kt:249` (share intent) and
  `MainActivity.kt:512,524` (`Uri.fromFile(...).toString()` passed
  to the player route — internal ExoPlayer use, likely intentional
  but still a `file://` URI).
- **P2 — notifications.** Percent clamped 0..100; ids now
  `BASE + task.id.toInt()` (no `% 10_000` collision between tasks
  1 and 10001; separate bases keep completed/failed distinct).

Behaviour change to watch: re-resolve runs on **every** resume
(one yt-dlp extract, ~2–3 s), and a video whose format disappeared
restarts from zero at a different quality — by design.

### Stage D/E — media merge + format selection, 2026-12-05 ~12:30 +06 — v1.3.2

Implemented by a subagent that **ended without a final report**
(killed before reporting; no result was delivered). The work was
recovered and verified from the tree by the coordinator instead —
all of it is present and coherent; nothing was re-done blindly.

- **MediaMerger** (`MediaMerger.kt`, rewritten): 10-minute merge
  deadline (`MERGE_TIMEOUT_MS`, `withTimeout` — a hung ffmpeg
  session used to block the task in MERGING forever; a genuine
  external cancellation still propagates, never misreported as a
  timeout); inputs probed first (specific failure when a file has
  no expected stream; `-map` indices come from the probed layout,
  not assumed `0:v:0`/`1:a:0`); output verified before the caller
  renames it (exists, non-empty, contains video AND audio streams);
  container keyed on CODEC, not extension
  (`containerForCodecs`: MP4 can't hold Opus → MKV; WebM can't hold
  AAC/H.264 → MP4; explicit MKV kept; public so the repository can
  pick the extension before downloading); command stays a single
  string (ffmpeg-kit 6.0.3 offers no `String[]` overload) but paths
  are now double-quoted with `\` and `"` escaped (a `"` in a
  filename used to break the command); `-movflags +faststart` only
  for MP4/MOV.
- **Format selection** (`DownloadModels.kt`): scoring fixed —
  resolution dominates, filesize only breaks ties (old score
  `height * 1_000_000 + fileSize` let a 720p 2 GB file beat a
  1080p 500 MB file); same for audio (bitrate dominates, filesize
  ties only). Blank `acodec` is now "unknown — verify", NOT
  "combined": `audioUnknown` flag; `isVideoOnly` now requires an
  explicit `acodec == "none"`. `pickVideoDownload` returns
  `VideoDownloadPlan` with `audioUnknown` / `audioMissing` flags so
  the caller can warn instead of silently shipping a silent video.
  `bestCombinedFormat` only counts streams that REPORT a real audio
  codec. New helpers: `availableHeights()`,
  `bestVideoFormatAtHeight()`, `bestAudioPerExt()`,
  `formatSizeLabel()` ("size unknown", never a fabricated number).
- **FormatSheet real data** (`DownloadsScreen.kt`,
  `Components.kt`): when the caller passes a resolved `VideoInfo`,
  the sheet offers only the heights that exist, each with its real
  size, and the audio list from the real audio streams (one per
  container, best bitrate first, real sizes). Fallback lists
  (static `VIDEO_QUALITIES` / `AUDIO_FORMATS`) now honestly read
  "size unknown" — the old "~120 MB" / "~2 MB" figures were guesses.
  **Honest MP3 labelling:** the old "MP3 320K" entry only asked for
  the best audio stream and kept its real container (m4a/opus/webm)
  — the user got a non-MP3 file labelled MP3. A literal .mp3 needs
  ffmpeg-kit-audio/full + a transcode step; this app ships
  ffmpeg-kit-min (stream copy only), so no MP3 output can be
  produced. The entry is renamed "Best Audio" (id `mp3-320` kept so
  `DownloadRepository.resolvePlan`'s `mp3` branch still maps it to
  best-audio).

**Known residuals from Stage D (documented, not hidden):**
- `resolvePlan` drops the `audioUnknown`/`audioMissing` flags —
  `DownloadPlan.Video(it.video, it.audio)` carries no flag, so
  nothing reads them yet. Carrying them into the task entity and
  surfacing a warning in the UI needs a schema change (v3→4) and
  is a follow-up, not in this push. Behaviour without it is the
  same as before (silent video possible) — no regression.
- `FormatSheet`'s `videoInfo` parameter defaults to `null` and no
  caller passes resolved info yet (callers only hold a `VideoItem`
  today) — wiring the callers is a follow-up. Until then the sheet
  shows the honest fallback lists.
- `DownloadRepository`'s merge calls do not pass codecs to
  `mergeVideoAudio` — not needed: the merger probes the input
  files and uses the probed codecs as fallback, so the container
  decision is still codec-based.

**Regression tests re-run by the coordinator before this push
(2026-12-05 ~12:35 +06, real, VM):**
`tests/python/test_url_detection.py` **49/49 pass**;
`tests/python/test_bridge_live.py` **20/20 pass** (playlist 7.1 s
count=2; search 2.1 s, 10 results). Note: yt-dlp had vanished
from the system Python again between sessions (same as ~11:59);
reinstalled pinned `yt-dlp==2026.11.23` before running.

**Build watch needed from the parent:** this push covers Stages
C + D/E (v1.3.2, code 8). The GitHub MCP tools expose no Actions
runs endpoint, so B1/B2 build results are still unknown to this
coordinator — if this build fails, the log will show whether the
failure is in B1/B2 files or in C/D files. CI + on-device checks
for C/D are listed in the Stage C report above (Room migration
v2→3 on an existing v2 install; all suspend-signature call sites;
end-to-end single + merged 1080p download; pause/resume after
app kill; resume hours later; cancel mid-download and mid-merge;
network loss/regain auto-pause/resume; retry after transient
failure; low-storage message; duplicate enqueue; orphan sweep on
startup; service stays foreground during a long merge;
notification percent never >100%).

### Stage F — cross-cutting (v1.3.3 + v1.3.4, DONE)

**F1 — structured logging + startup health check (v1.3.3, commit e1598fd).**
New `VyroLog.kt` (`com.supaspeed.pro.util`): one-line structured events
(`VYRO/<module>`, `key=value`, URLs reduced to host only), 50-event
breadcrumb ring buffer. Wired into `YtDlpBridge` (extract attempts/ok/fail
with error code), `ChunkedDownloader` (probe/download/retry/fail; pause
rethrows `CancellationException` before the fail log),
`MediaMerger` (merge start/ok/fail), `DownloadRepository` (job-state
transitions). Startup health check in `SupaspeedApp`: Python start, yt-dlp
import+version, real ffmpeg `-version` return-code check, real download-dir
probe-file writability — on `Dispatchers.IO` after a 2 s delay, never
blocking launch; breadcrumbs now written into the crash log (both copies).
**Known tension (honest):** Round 11 removed splash-time Python warm-up
because eager Chaquopy start was the launch-close suspect; this health
check starts Python eagerly again (mitigated: 2 s delay + background
thread; `DownloadRepository` already starts Python at launch when queued
downloads exist). If the launch-close returns on-device, this is a
suspect — reverting is a one-line call removal.

**F2 — DataStore corruption fallback (v1.3.3).** `.catch {}` on
`SettingsRepository` and `WatchLaterRepository` DataStore flows —
`IOException` → emit defaults/empty set; other exceptions still throw.
`WatchLater.toggle()` now atomic (single `edit{}`); cap
`MAX_WATCH_LATER_ITEMS = 200` with oldest-drop. Records had no
ordering, so `encode()` appends a 10th saved-at field; old 9-field
records still decode (count as oldest).

**F3 — dead code (v1.3.3).** Deleted `DownloadManagerQueue` (~85 lines)
+ `refreshFromDownloadManager()` + branch from `DownloadsViewModel`
(callers already all `EngineDownloadQueue`); `extractFormats` alias
(2 call sites → `resolveUrl`), `callText`, `bestStreamUrl()`,
`SpeedTracker.totalBytes`, unused DAO methods `getCompletedFlow` /
`deleteAllCompleted`, orphaned `lastBytes` field. Share URL fixed:
stale `https://supaspeed.pro` → the repo's real public URL
`https://github.com/azimrohomanofficial24-art/vyro`
(`SettingsScreen.kt:270`). Note: `mailto:support@supaspeed.pro`
remains at `SettingsScreen.kt:257` — a support email, unverified
domain, left as is.

**F-cookie — per-host cookie persistence + backup exclusion (v1.3.4,
commit a06a8c8).** New `CookieStore` (`data/cookies`): one JSON file
per host under `files/cookies/`, `{"host","cookies","capturedAt"}`,
temp-file+rename writes, SHA-256-suffixed filenames, exact-match hosts
only, 7-day capture-based TTL. `DownloadRepository` saves cookies
under the video URL's host at enqueue; resolve uses
`cookiesForUrl(webpageUrl) ?: task.cookies`; probe/download use
per-URL lookups — media-CDN hosts get no cookies. `BrowserViewModel`
is now `AndroidViewModel` and persists on every `cookiesFor` call
(refreshing TTL). Python side already host-scoped (`_ydl_opts`,
YouTube hosts only) — verified, no change. Backup rules
(`res/xml/backup_rules.xml`, referenced from the manifest) exclude
the Room DB (+wal/shm), `files/cookies/`, `files/datastore/` (vault
PIN hash) from auto-backup.

**F-SDK — BLOCKED, no change (audit item 25).** `compileSdk`/`targetSdk`
stay 34. Chaquopy 16.1.0 does not support the 16 KB page-size
requirement that comes with targeting API 35 (full 16 KB support for
the Chaquopy runtime arrived only in 17.0.0, 2025-12-01; 16.1.0 only
aligns the stub libraries). Unblocking needs Chaquopy 17.x + AGP
9.x + Python 3.13+ (Python 3.12+ is 64-bit only, conflicting with the
current 4-ABI build). Dependency pinning audit: nothing to pin — no
dynamic versions; everything explicit; yt-dlp already pinned.
`fallbackToDestructiveMigration` stays as the safety net for unknown
schema bumps — accepted and documented: a schema change without a
written migration wipes task history.

### Phase 6 — stress test (DONE, real runs only)

`tests/python/test_stress.py` (plain-python runner, ~37 s):
**43/43 pass** on the final run (coordinator re-ran independently:
43/43, exit 0). Concurrency: 8 parallel `resolve_json` (4 videos ×2),
all succeeded, ids matched their own URLs, 5.9 s total. Network
failure: TEST-NET/private/loopback URLs → `INVALID_URL` in 0.00 s
(SSRF guard, never fetched); unresolvable host → `NETWORK_TIMEOUT`
in 1.62 s; SSRF battery (127.0.0.1, 10.0.0.1, [::1], 192.168.1.1,
169.254.169.254, `not a url`, `ftp://`) all `INVALID_URL`; bare
`socket.timeout` → `NETWORK_TIMEOUT`; no raw traceback reaches the
caller. Reliability: same video 5/5; deleted video `00000000000` →
exactly `MEDIA_UNAVAILABLE` in 1.2 s, single attempt. Large file
(local 200 MB, Range server): 4 parallel ranges reassembled with
sha256 match; resume (50 MB head + Range tail) sha256 match;
cancellation after 5,242,880 bytes → exact source prefix; stalling
server raises `TimeoutError` at exactly 5.0 s. Merge (system ffmpeg
8.1.2, exact MediaMerger patterns): MP4 stream-copy exit 0
(1280×720 h264 + aac); MKV/Opus fallback exit 0; probe-first mapping
verified with an audio-first Matroska fixture (stream 1 = video).
Cleanup: scratch dir empty after all failure/cancel cases.
Memory: RSS 146.8 → 146.8 MB across the 5× loop (ru_maxrss peak,
delta +0.0 MB). No bridge bugs found; two first-run failures were
test bugs, fixed in the test file and re-run to 43/43.
**Full suite re-run by the coordinator 2026-12-05 ~14:56 +06 (real,
VM): `test_url_detection.py` 49/49, `test_bridge_live.py` 20/20,
`test_stress.py` 43/43 — 112/112 total.**
Honest limits: a true blackhole-TCP timeout could not be induced
through `resolve_json` (only known-platform hosts are fetched);
`ru_maxrss` is a peak watermark; yt-dlp writes `ERROR:` lines to
stderr on failure cases (diagnostic noise, error contract holds).

### Remaining limitations (honest, not hidden)

- **SDK bump blocked** — see F-SDK above (Chaquopy 17.x + AGP 9.x +
  Python 3.13 needed; Play target-API may already have moved to 36).
- **Health-check tension** — see F1 above (eager Python start vs
  Round 11 warm-up removal).
- **Cookie TTL is capture-based**, not per-cookie (CookieManager
  strings carry no expiry); `CookieStore.clearAll()`/`clear(host)`
  not wired to any UI yet (ProfileScreen sign-out doesn't clear the
  store).
- **Residuals from Stage D:** `resolvePlan` drops the
  audioUnknown/audioMissing flags (needs a v3→4 schema change to
  surface a UI warning); `FormatSheet` callers don't pass resolved
  `VideoInfo` yet (fallback lists shown, sizes honestly "size
  unknown"); `Uri.fromFile` still used at `DownloadsScreen.kt:249`
  and `MainActivity.kt:512,524`.
- **`fallbackToDestructiveMigration`** wipes task history on any
  schema bump without a written migration (accepted, documented).
- **Vault PIN** is an unsalted SHA-256 hash (audit §7); salting +
  stretching, `READ_MEDIA_*` permissions for API 33+, and the
  `MANAGE_EXTERNAL_STORAGE` policy story are still open.
- **Kotlin/Android verified by CI only** — no local compile exists;
  every stage's build result must come from the GitHub Actions runs.
- **Explore on-device confirmation** — user confirmed on 1.2.9
  (build #40), so the Explore fix is NOT a stale-build issue; still
  needs the user to confirm on the newest build whether tapping
  Explore works, and whether it crashes or silently does nothing if
  it still fails.
