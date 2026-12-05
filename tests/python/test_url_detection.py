"""Stage B1 tests — URL detection, normalisation and SSRF guards.

Pure, no network: `detect_url` / `validate_url` never fetch anything,
so every case here runs offline in milliseconds.

Run:  python3 tests/python/test_url_detection.py
Exit 0 = all pass.
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "python"))

import ytdlp_bridge as b  # noqa: E402

PASS = 0
FAIL = 0


def check(name, got, want):
    global PASS, FAIL
    if got == want:
        PASS += 1
        print("PASS %s" % name)
    else:
        FAIL += 1
        print("FAIL %s: got %r, want %r" % (name, got, want))


def detect(url):
    return json.loads(b.detect_url(url))


def err_code(url):
    d = detect(url)
    return (d.get("error") or {}).get("code")


# --- YouTube: platform, kind, normalisation ---------------------------
d = detect("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
check("yt watch platform", d["platform"], "youtube")
check("yt watch kind", d["kind"], "video")
check("yt watch video_id", d["video_id"], "dQw4w9WgXcQ")
check("yt watch normalised", d["normalized_url"], "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
check("yt watch no error", d["error"], None)

d = detect("https://youtu.be/dQw4w9WgXcQ")
check("youtu.be platform", d["platform"], "youtube")
check("youtu.be normalised", d["normalized_url"], "https://www.youtube.com/watch?v=dQw4w9WgXcQ")

d = detect("https://m.youtube.com/watch?v=dQw4w9WgXcQ")
check("m.youtube normalised", d["normalized_url"], "https://www.youtube.com/watch?v=dQw4w9WgXcQ")

d = detect("https://www.youtube.com/shorts/dQw4w9WgXcQ")
check("shorts kind", d["kind"], "shorts")
check("shorts video_id", d["video_id"], "dQw4w9WgXcQ")
check("shorts normalised", d["normalized_url"], "https://www.youtube.com/watch?v=dQw4w9WgXcQ")

d = detect("https://music.youtube.com/watch?v=dQw4w9WgXcQ")
check("music.youtube platform", d["platform"], "youtube")

d = detect("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf")
check("playlist kind", d["kind"], "playlist")
check("playlist id", d["playlist_id"], "PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf")
check("playlist normalised keeps list", d["normalized_url"],
      "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf")

d = detect("https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf")
check("playlist page kind", d["kind"], "playlist")

# --- Other platforms (detection only — support is UNVERIFIED until a
#     real resolve succeeds; detection must not claim otherwise) -------
for url, platform in [
    ("https://www.facebook.com/watch/?v=123", "facebook"),
    ("https://fb.watch/abc123/", "facebook"),
    ("https://www.instagram.com/reel/C1234567890/", "instagram"),
    ("https://www.tiktok.com/@someone/video/7234567890123456789", "tiktok"),
    ("https://vm.tiktok.com/abcdef/", "tiktok"),
    ("https://x.com/someone/status/1234567890123456789", "x"),
    ("https://twitter.com/someone/status/1234567890123456789", "x"),
    ("https://www.pinterest.com/pin/1234567890123456/", "pinterest"),
    ("https://pin.it/abc123", "pinterest"),
    ("https://www.reddit.com/r/videos/comments/abc123/title/", "reddit"),
    ("https://redd.it/abc123", "reddit"),
    ("https://vimeo.com/123456789", "vimeo"),
    ("https://www.threads.net/@someone/post/ABC123", "threads"),
]:
    check("platform %s" % url.split("/")[2], detect(url)["platform"], platform)

# --- Unknown / unsupported -------------------------------------------
check("unknown site code", err_code("https://example.com/video/123"), "UNSUPPORTED_PLATFORM")
check("lookalike host is unknown",
      detect("https://youtube.com.evil.example/watch?v=dQw4w9WgXcQ")["platform"], "unknown")

# --- Malformed / SSRF -------------------------------------------------
for url, want in [
    ("", "INVALID_URL"),
    ("not a url", "INVALID_URL"),
    ("ftp://example.com/file.mp4", "INVALID_URL"),
    ("file:///etc/passwd", "INVALID_URL"),
    ("javascript:alert(1)", "INVALID_URL"),
    ("http://127.0.0.1/video", "INVALID_URL"),
    ("http://127.0.0.1:8080/video", "INVALID_URL"),
    ("http://localhost/video", "INVALID_URL"),
    ("http://192.168.1.1/video", "INVALID_URL"),
    ("http://10.0.0.5/video", "INVALID_URL"),
    ("http://172.16.0.9/video", "INVALID_URL"),
    ("http://169.254.1.2/video", "INVALID_URL"),
    ("http://[::1]/video", "INVALID_URL"),
    ("http://0.0.0.0/video", "INVALID_URL"),
    ("https://www.youtube.com:8080/watch?v=dQw4w9WgXcQ", "INVALID_URL"),
    ("https://user:pass@www.youtube.com/watch?v=dQw4w9WgXcQ", "INVALID_URL"),
]:
    check("reject %r" % url, err_code(url), want)

# Standard ports are fine.
check("explicit :443 ok", detect("https://www.youtube.com:443/watch?v=dQw4w9WgXcQ")["platform"], "youtube")

# --- validate_url direct ----------------------------------------------
try:
    b.validate_url("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
    check("validate_url accepts youtube", True, True)
except Exception as e:
    check("validate_url accepts youtube", str(e), "no error")

print("\n%d passed, %d failed" % (PASS, FAIL))
sys.exit(1 if FAIL else 0)
