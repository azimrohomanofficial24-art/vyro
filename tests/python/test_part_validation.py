"""FAILURE 1 tests — part-file content validation (MediaSniffer).

Verifies the SAME byte-signature table as
`app/src/main/java/com/supaspeed/pro/data/download/MediaSniffer.kt`
against real files:

- an HTML error page file, a JSON error file, an XML file, plain text
- a real MP4 sample, a real MP3 sample, a real M4A sample, a real
  WebM sample (all generated with system ffmpeg)
- a truncated MP4 (first 100 bytes only) and an empty file
- an unknown binary blob

plus a real video+audio stream-copy merge (the merge path that failed
on the user's phone when its inputs were an HTML page, not media),
and source-level checks that the Kotlin hooks for FAILURE 1 are all
present (probe Content-Type, merge-time sniff, resume sniff,
cookie fallback, version stamp, no .take(90)).

The `sniff` function below is a line-for-line mirror of
MediaSniffer.sniff(ByteArray, Int): same order, same constants. If
the Kotlin table changes, this test must change with it — and the
KOTLIN_SOURCE_CHECKS section fails first when a magic constant in
the .kt file no longer matches.

Run:  python3 tests/python/test_part_validation.py
Exit 0 = all pass.
"""

import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SNIFFER_KT = (
    REPO / "app" / "src" / "main" / "java" / "com" / "supaspeed" / "pro"
    / "data" / "download" / "MediaSniffer.kt"
)
REPO_KT = (
    REPO / "app" / "src" / "main" / "java" / "com" / "supaspeed" / "pro"
    / "data" / "download" / "DownloadRepository.kt"
)
MERGER_KT = (
    REPO / "app" / "src" / "main" / "java" / "com" / "supaspeed" / "pro"
    / "data" / "download" / "MediaMerger.kt"
)
DOWNLOADER_KT = (
    REPO / "app" / "src" / "main" / "java" / "com" / "supaspeed" / "pro"
    / "data" / "download" / "ChunkedDownloader.kt"
)
DATABASE_KT = (
    REPO / "app" / "src" / "main" / "java" / "com" / "supaspeed" / "pro"
    / "data" / "download" / "DownloadDatabase.kt"
)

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


# ----------------------------------------------------------------------
# Mirror of MediaSniffer.kt — same order, same constants. Do not
# "improve" one side without the other.
# ----------------------------------------------------------------------

SNIFF_BYTES = 512


def sniff(data: bytes) -> str:
    n = len(data)
    if n <= 0:
        return "EMPTY"
    n = min(n, SNIFF_BYTES)
    b = data[:n]
    # MP4 / M4A / MOV: "ftyp" box at offset 4.
    if n >= 8 and b[4:8] == b"ftyp":
        return "MP4"
    # WebM / MKV: EBML header 1A 45 DF A3.
    if n >= 4 and b[0:4] == bytes([0x1A, 0x45, 0xDF, 0xA3]):
        return "WEBM"
    # MP3: "ID3" tag, or an MPEG frame sync (0xFF + top three bits set).
    if n >= 3 and b[0:3] == b"ID3":
        return "MP3"
    if n >= 2 and b[0] == 0xFF and (b[1] & 0xE0) == 0xE0:
        return "MP3"
    # Text-based kinds: strip UTF-8 BOM + leading whitespace.
    start = 0
    if n >= 3 and b[0:3] == bytes([0xEF, 0xBB, 0xBF]):
        start = 3
    while start < n and b[start] in (0x20, 0x09, 0x0A, 0x0D):
        start += 1
    if start >= n:
        return "TEXT"  # only whitespace / BOM
    head = b[start:start + 64].decode("ascii", errors="replace").lower()
    if head.startswith("<?xml"):
        return "XML"
    if (head.startswith("<!doctype") or head.startswith("<html")
            or head.startswith("<head") or head.startswith("<body")
            or head.startswith("<")):
        return "HTML"
    if head.startswith("{"):
        return "JSON"
    # Printable ASCII (plus tab / LF / CR) across the sniffed window.
    if all(c in (0x09, 0x0A, 0x0D) or 0x20 <= c <= 0x7E for c in b):
        return "TEXT"
    return "UNKNOWN"


def is_definitely_not_media(kind: str) -> bool:
    return kind in ("HTML", "JSON", "XML", "TEXT", "EMPTY")


def sniff_file(path: Path) -> str:
    """Mirror of MediaSniffer.sniff(File)."""
    if not path.is_file():
        return "EMPTY"
    if path.stat().st_size == 0:
        return "EMPTY"
    try:
        with open(path, "rb") as f:
            return sniff(f.read(SNIFF_BYTES))
    except OSError:
        return "UNKNOWN"


def not_media_reason(kind: str, role: str):
    """Mirror of MediaSniffer.notMediaReason — null unless not-media."""
    if kind == "HTML":
        return ("downloaded %s file is a web page, not a video "
                "(sign-in required or link expired)" % role)
    if kind == "JSON":
        return ("downloaded %s file is a server error message, not a video "
                "(sign-in required or link expired)" % role)
    if kind == "XML":
        return ("downloaded %s file is an XML document, not a video "
                "(sign-in required or link expired)" % role)
    if kind == "TEXT":
        return ("downloaded %s file is plain text, not a video "
                "(sign-in required or link expired)" % role)
    if kind == "EMPTY":
        return ("downloaded %s file is empty "
                "(sign-in required or link expired)" % role)
    return None


# ----------------------------------------------------------------------
# Fixtures
# ----------------------------------------------------------------------

HTML_ERROR_PAGE = b"""<!DOCTYPE html>
<html lang="en"><head><title>Login - Instagram</title></head>
<body><h1>Please log in to continue</h1>
<p>Sorry, this content isn't available right now.</p></body></html>
"""

JSON_ERROR = b"""{"error": {"message": "Login required", "code": 401,
"error_subcode": 0, "is_transient": false}}
"""

XML_DOC = b"""<?xml version="1.0" encoding="UTF-8"?>
<Error><Code>AccessDenied</Code><Message>Access Denied</Message></Error>
"""

PLAIN_TEXT = b"""This is not a media file.
Just some plain text that a misbehaving server might return.
"""


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, **kw)


def make_media(tmp: Path):
    """Generate real media fixtures with system ffmpeg."""
    video = tmp / "sample.mp4"
    r = run(["ffmpeg", "-y", "-v", "error", "-f", "lavfi",
             "-i", "testsrc=duration=2:size=320x240:rate=10",
             "-c:v", "libx264", "-pix_fmt", "yuv420p", str(video)])
    check("ffmpeg mp4 fixture encodes", r.returncode, 0)
    audio_mp3 = tmp / "sample.mp3"
    r = run(["ffmpeg", "-y", "-v", "error", "-f", "lavfi",
             "-i", "sine=frequency=440:duration=2",
             "-c:a", "libmp3lame", str(audio_mp3)])
    check("ffmpeg mp3 fixture encodes", r.returncode, 0)
    audio_m4a = tmp / "sample.m4a"
    r = run(["ffmpeg", "-y", "-v", "error", "-f", "lavfi",
             "-i", "sine=frequency=440:duration=2",
             "-c:a", "aac", str(audio_m4a)])
    check("ffmpeg m4a fixture encodes", r.returncode, 0)
    webm = tmp / "sample.webm"
    r = run(["ffmpeg", "-y", "-v", "error", "-f", "lavfi",
             "-i", "testsrc=duration=2:size=320x240:rate=10",
             "-c:v", "libvpx", "-pix_fmt", "yuv420p", str(webm)])
    check("ffmpeg webm fixture encodes", r.returncode, 0)
    return video, audio_mp3, audio_m4a, webm


def ffprobe_streams(path: Path):
    r = run(["ffprobe", "-v", "error", "-show_entries",
             "stream=codec_type", "-of", "json", str(path)])
    if r.returncode != 0:
        return None
    return sorted(s["codec_type"] for s in json.loads(r.stdout)["streams"])


def main():
    tmp = Path(tempfile.mkdtemp(prefix="vyro-sniff-"))

    # ---- The Kotlin source table matches this mirror ------------------
    kt = SNIFFER_KT.read_text()
    for literal in ("ftyp", "0x1A", "0x45", "0xDF", "0xA3", "ID3",
                    "0xE0", "<!doctype", "<html", "<?xml",
                    "SNIFF_BYTES = 512"):
        check("kotlin sniffer contains %r" % literal, literal in kt, True)

    # ---- Error-page / text fixtures ------------------------------------
    html = tmp / "error.html"
    html.write_bytes(HTML_ERROR_PAGE)
    check("html error page -> HTML", sniff_file(html), "HTML")
    check("html error page is definitely-not-media",
          is_definitely_not_media(sniff_file(html)), True)
    check("html error page reason names the video role",
          not_media_reason(sniff_file(html), "video"),
          "downloaded video file is a web page, not a video "
          "(sign-in required or link expired)")

    # The FAILURE 1 mechanism, in miniature: an HTML page whose length
    # exactly matches the probed total passes every size check — the
    # old code trusted it. The sniff must still catch it.
    check("html page with matching length still fails sniff",
          sniff(HTML_ERROR_PAGE), "HTML")

    # Leading whitespace / BOM must not hide an error page.
    check("html with leading whitespace -> HTML",
          sniff(b"  \n\n" + HTML_ERROR_PAGE), "HTML")
    check("html with utf-8 bom -> HTML",
          sniff(bytes([0xEF, 0xBB, 0xBF]) + HTML_ERROR_PAGE), "HTML")
    check("uppercase doctype -> HTML",
          sniff(b"<!DOCTYPE HTML><html></html>"), "HTML")

    js = tmp / "error.json"
    js.write_bytes(JSON_ERROR)
    check("json error -> JSON", sniff_file(js), "JSON")
    check("json error is definitely-not-media",
          is_definitely_not_media(sniff_file(js)), True)
    check("json error reason",
          not_media_reason(sniff_file(js), "audio"),
          "downloaded audio file is a server error message, not a video "
          "(sign-in required or link expired)")

    xml = tmp / "error.xml"
    xml.write_bytes(XML_DOC)
    check("xml doc -> XML (not HTML)", sniff_file(xml), "XML")
    check("xml is definitely-not-media",
          is_definitely_not_media(sniff_file(xml)), True)

    txt = tmp / "plain.txt"
    txt.write_bytes(PLAIN_TEXT)
    check("plain text -> TEXT", sniff_file(txt), "TEXT")

    # ---- Real media fixtures (ffmpeg) ----------------------------------
    video, audio_mp3, audio_m4a, webm = make_media(tmp)
    check("real mp4 -> MP4", sniff_file(video), "MP4")
    check("real mp4 is media",
          is_definitely_not_media(sniff_file(video)), False)
    check("real mp4 has no not-media reason",
          not_media_reason(sniff_file(video), "video"), None)
    check("real mp3 -> MP3", sniff_file(audio_mp3), "MP3")
    check("real m4a -> MP4 (ftyp)", sniff_file(audio_m4a), "MP4")
    check("real webm -> WEBM", sniff_file(webm), "WEBM")

    # A bare MPEG frame sync (no ID3 tag) is still MP3.
    check("mp3 frame sync, no id3 -> MP3",
          sniff(bytes([0xFF, 0xFB, 0x90, 0x00]) + b"\x00" * 100), "MP3")

    # ---- Truncated / empty / unknown -----------------------------------
    trunc = tmp / "truncated.mp4"
    trunc.write_bytes(video.read_bytes()[:100])
    check("truncated mp4 (first 100 bytes) -> MP4",
          sniff_file(trunc), "MP4")
    check("truncated mp4 is still trusted as media",
          is_definitely_not_media(sniff_file(trunc)), False)

    empty = tmp / "empty.part"
    empty.write_bytes(b"")
    check("empty file -> EMPTY", sniff_file(empty), "EMPTY")
    check("empty file is definitely-not-media",
          is_definitely_not_media(sniff_file(empty)), True)
    check("missing file -> EMPTY", sniff_file(tmp / "nope.part"), "EMPTY")

    blob = tmp / "blob.bin"
    blob.write_bytes(bytes(range(256)) * 4)
    check("unknown binary -> UNKNOWN", sniff_file(blob), "UNKNOWN")
    check("unknown binary is NOT deleted as not-media",
          is_definitely_not_media(sniff_file(blob)), False)
    check("unknown binary has no not-media reason",
          not_media_reason(sniff_file(blob), "video"), None)

    # ---- Real merge (stream copy) — the path that failed on-device -----
    merged = tmp / "merged.mp4"
    r = run(["ffmpeg", "-y", "-v", "error",
             "-i", str(video), "-i", str(audio_m4a),
             "-map", "0:v:0", "-map", "1:a:0", "-c", "copy",
             "-movflags", "+faststart", "-f", "mp4", str(merged)])
    check("ffmpeg stream-copy merge succeeds", r.returncode, 0)
    check("merged file sniffs as MP4", sniff_file(merged), "MP4")
    check("merged file has video + audio streams",
          ffprobe_streams(merged), ["audio", "video"])
    check("merged file is non-empty", merged.stat().st_size > 0, True)

    # ---- Kotlin hook points for FAILURE 1 are present ------------------
    repo = REPO_KT.read_text()
    merger = MERGER_KT.read_text()
    downloader = DOWNLOADER_KT.read_text()
    database = DATABASE_KT.read_text()

    check("probe returns Content-Type",
          "contentType" in downloader and
          'resp.header("Content-Type")' in downloader, True)
    check("repository fails fast on html/json probe",
          "failFastOnErrorPageContentType" in repo and
          '"text/html"' in repo and '"application/json"' in repo, True)
    check("merger sniffs part files before probing",
          "MediaSniffer.notMediaReason" in merger, True)
    check("resume validation sniffs the part file",
          "MediaSniffer.isDefinitelyNotMedia(MediaSniffer.sniff(partFile))"
          in repo, True)
    check("cookie fallback for media CDNs exists",
          "cookiesForMediaUrl" in repo and
          '"cdninstagram.com"' in repo and
          '"googlevideo.com"' in repo and
          '"tiktokcdn.com"' in repo, True)
    check("cookie fallback never crosses platforms (doc rule)",
          "NEVER" in repo or "never to another platform" in repo.lower()
          or "Never send one platform" in repo, True)
    check("no .take(90) truncation left in repository",
          ".take(90)" not in repo, True)
    check("failed version stamped in catch block",
          "updateFailedVersion" in repo and
          "BuildConfig.VERSION_NAME" in repo, True)
    check("room v3->v4 migration exists",
          "MIGRATION_3_4" in database and "version = 4" in database and
          "failedVersion TEXT NOT NULL DEFAULT ''" in database, True)
    check("entity carries failedVersion",
          "val failedVersion: String" in database, True)

    print("\n%d passed, %d failed" % (PASS, FAIL))
    return 1 if FAIL else 0


if __name__ == "__main__":
    sys.exit(main())
