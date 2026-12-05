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
