"""Stage B1 tests — live extraction (REAL network, no mocks).

Verifies the coded-error contract end to end against the real
YouTube site through yt-dlp: a valid public video resolves with
formats, a removed video fails with MEDIA_UNAVAILABLE, a bad URL
fails fast with INVALID_URL, a playlist is REPORTED, search returns
real videos, and the health check reports the real yt-dlp version.

Run:  python3 tests/python/test_bridge_live.py
Exit 0 = all pass. Slow on purpose (each resolve is a real fetch).
"""

import json
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "python"))

import ytdlp_bridge as b  # noqa: E402

PASS = 0
FAIL = 0


def check(name, got, want=None, predicate=None):
    global PASS, FAIL
    ok = predicate(got) if predicate is not None else got == want
    if ok:
        PASS += 1
        print("PASS %s" % name)
    else:
        FAIL += 1
        print("FAIL %s: got %r" % (name, got))


def code_of(fn, *args):
    """Run fn, return (result, error_code). error_code is None on success."""
    try:
        return fn(*args), None
    except Exception as exc:  # noqa: BLE001 - the code IS the assertion
        text = str(exc)
        code = text[1:text.index("]")] if text.startswith("[") and "]" in text else "?"
        return None, code


# --- health check (no network) ---------------------------------------
h = json.loads(b.health_check())
check("health yt-dlp version", h["yt_dlp_version"], "2026.11.23")
check("health bridge ok", h["bridge_ok"], True)
check("health youtube extractor", h["youtube_extractor_ok"], True)
check("health extractor count", h["extractor_count"], predicate=lambda n: n > 100)

# --- valid public video ----------------------------------------------
t0 = time.time()
out, err = code_of(b.resolve_json, "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
check("valid video resolves", err, None)
if out:
    obj = json.loads(out)
    check("valid video has title", bool(obj.get("title")), True)
    check("valid video has formats", len(obj.get("formats") or []), predicate=lambda n: n > 0)
    check("valid video platform", obj.get("platform"), "youtube")
    check("valid video not playlist", obj.get("is_playlist"), False)
    check("valid video formats have urls",
          all(f.get("url") for f in obj["formats"]), True)
    print("     resolve took %.1fs, %d formats" % (time.time() - t0, len(obj["formats"])))

# --- removed video: deterministic MEDIA_UNAVAILABLE, fast (no retry) --
t0 = time.time()
out, err = code_of(b.resolve_json, "https://www.youtube.com/watch?v=00000000000")
check("removed video code", err, "MEDIA_UNAVAILABLE")
print("     removed-video resolve took %.1fs (must be a single attempt)" % (time.time() - t0))

# --- invalid URL: INVALID_URL without any network attempt -------------
out, err = code_of(b.resolve_json, "http://127.0.0.1/evil")
check("loopback resolve code", err, "INVALID_URL")
out, err = code_of(b.resolve_json, "https://example.com/not-a-video")
check("unknown site resolve code", err, "UNSUPPORTED_PLATFORM")
out, err = code_of(b.resolve_json, "")
check("empty resolve code", err, "INVALID_URL")

# --- playlist is reported, first video still returned -----------------
t0 = time.time()
out, err = code_of(
    b.resolve_json,
    "https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf",
)
check("playlist resolves", err, None)
if out:
    obj = json.loads(out)
    check("playlist flagged", obj.get("is_playlist"), True)
    check("playlist count", obj.get("playlist_count"), predicate=lambda n: n > 1)
    print("     playlist resolve took %.1fs, count=%s" % (time.time() - t0, obj.get("playlist_count")))

# --- search returns real videos ---------------------------------------
t0 = time.time()
out, err = code_of(b.search_json, "lofi hip hop radio")
check("search works", err, None)
if out:
    arr = json.loads(out)
    check("search returns videos", len(arr), predicate=lambda n: n >= 1)
    check("search rows have links", all(v.get("webpage_url") for v in arr), True)
    print("     search took %.1fs, %d results" % (time.time() - t0, len(arr)))

print("\n%d passed, %d failed" % (PASS, FAIL))
sys.exit(1 if FAIL else 0)
