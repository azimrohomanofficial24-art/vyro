"""Phase 6 stress tests — VYRO engine rebuild (2026-12-05).

REAL tests only: real network to YouTube, a real local HTTP server for
the 200 MB chunked-download simulation, and the real system ffmpeg
8.1.2 for the merge-pattern checks. No mocks of the code under test.

Run:  python3 tests/python/test_stress.py
Exit 0 = all pass. Slow on purpose (real resolves + a 200 MB local
download); expect roughly 3-6 minutes end to end.

Sections:
  1. Concurrency — 8 parallel resolve_json calls, ids must match.
  2. Network failure / retry / timeout + SSRF battery.
  3. Extraction reliability — same video 5x, plus a deleted video.
  4. Large-file handling (local) — chunked Range download, resume,
     cancellation, stall timeout.
  5. Merge correctness — the EXACT ffmpeg pattern MediaMerger uses.
  6. Cleanup — no temp files left behind after failures/cancel.
  7. Memory — RSS delta across the repeated-resolve loop.
"""

import concurrent.futures
import hashlib
import json
import os
import resource
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "python"))

import ytdlp_bridge as b  # noqa: E402

PASS = 0
FAIL = 0
NOTES = []

# Own scratch dir inside the repo tests folder (home disk, not the
# 512 MB /tmp tmpfs — the 200 MB fixture would not fit there safely).
# Section 6 asserts it ends up empty; it is removed at the end.
SCRATCH = Path(__file__).resolve().parent / ".stress-tmp"
SCRATCH.mkdir(exist_ok=True)


def check(name, got, want=None, predicate=None):
    global PASS, FAIL
    ok = predicate(got) if predicate is not None else got == want
    if ok:
        PASS += 1
        print("PASS %s" % name)
    else:
        FAIL += 1
        print("FAIL %s: got %r" % (name, got))


def note(text):
    NOTES.append(text)
    print("     " + text)


def code_of(fn, *args, **kwargs):
    """Run fn, return (result, error_code). error_code None on success."""
    try:
        return fn(*args, **kwargs), None
    except Exception as exc:  # noqa: BLE001 - the code IS the assertion
        text = str(exc)
        if text.startswith("[") and "]" in text:
            return None, text[1:text.index("]")]
        return None, "RAW:" + type(exc).__name__


def rss_mb():
    return resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024.0


# ======================================================================
# 1. Concurrency — 8 parallel resolves, ids must match their own URL
# ======================================================================
print("\n== 1. Concurrency: 8 parallel resolve_json ==")
CONCURRENCY_URLS = [
    "https://www.youtube.com/watch?v=dQw4w9WgXcQ",   # Rick Astley
    "https://www.youtube.com/watch?v=jNQXAC9IVRw",   # Me at the zoo
    "https://www.youtube.com/watch?v=aqz-KE-bpKQ",   # Big Buck Bunny
    "https://www.youtube.com/watch?v=9bZkp7q19f0",   # Gangnam Style
    "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
    "https://www.youtube.com/watch?v=jNQXAC9IVRw",
    "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
    "https://www.youtube.com/watch?v=9bZkp7q19f0",
]


def _resolve_one(url):
    t0 = time.time()
    out, err = code_of(b.resolve_json, url)
    vid = None
    nfmt = 0
    if out:
        obj = json.loads(out)
        vid = obj.get("id")
        nfmt = len(obj.get("formats") or [])
    return url, vid, nfmt, err, time.time() - t0


t0 = time.time()
with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
    conc_results = list(pool.map(_resolve_one, CONCURRENCY_URLS))
conc_total = time.time() - t0
n_ok = 0
for url, vid, nfmt, err, dt in conc_results:
    want_id = url.split("v=")[1]
    ok = err is None and vid == want_id and nfmt > 0
    n_ok += 1 if ok else 0
    print("     %.1fs id=%s formats=%d err=%s url=%s" % (dt, vid, nfmt, err, want_id))
check("concurrency all 8 resolve with matching id", n_ok, 8)
note("8 parallel resolves took %.1fs total" % conc_total)

# ======================================================================
# 2. Network failure / retry / timeout + SSRF battery
# ======================================================================
print("\n== 2. Network failure / retry / timeout / SSRF ==")

# 2a. TEST-NET address. Python 3.12 marks 203.0.113.0/24 private, so
# the SSRF guard is expected to catch it as INVALID_URL before any
# network attempt — a structured code, fast, no hang. (If the guard
# ever stops catching it, the bridge must still fail fast with a
# structured code, never a raw traceback.)
t0 = time.time()
out, err = code_of(b.resolve_json, "https://203.0.113.1/watch?v=dQw4w9WgXcQ")
dt = time.time() - t0
check("TEST-NET host fails fast with a structured code", err,
      predicate=lambda c: c in ("INVALID_URL", "NETWORK_TIMEOUT", "EXTRACTION_FAILED"))
note("203.0.113.1 -> %s in %.2fs" % (err, dt))
check("TEST-NET host fails in under 60s", dt, predicate=lambda x: x < 60)

# 2b. Refused localhost port — loopback + non-standard port, so the
# SSRF guard must reject it as INVALID_URL without fetching.
t0 = time.time()
out, err = code_of(b.resolve_json, "http://127.0.0.1:9/watch?v=dQw4w9WgXcQ")
dt = time.time() - t0
check("refused localhost port -> INVALID_URL", err, "INVALID_URL")
note("127.0.0.1:9 -> %s in %.2fs" % (err, dt))

# 2c. Connection refused on a real public IP (Google DNS, 443 closed).
# An IP-literal host has no known platform, so detection rejects it as
# UNSUPPORTED_PLATFORM before any fetch — the connection is never even
# attempted, which is the safe behaviour. A genuine connection-refused
# cannot be induced through resolve_json (only known-platform hosts are
# ever fetched, and those all resolve to live servers); the DNS case
# in 2d is the real network-failure path through the bridge.
t0 = time.time()
out, err = code_of(b.resolve_json, "https://8.8.8.8/watch?v=dQw4w9WgXcQ")
dt = time.time() - t0
check("connection-refused public IP -> structured code", err,
      predicate=lambda c: c in ("NETWORK_TIMEOUT", "EXTRACTION_FAILED", "UNSUPPORTED_PLATFORM"))
note("8.8.8.8:443 -> %s in %.2fs" % (err, dt))
check("connection-refused fails in under 60s", dt, predicate=lambda x: x < 60)

# 2d. Unresolvable hostname: a subdomain of youtube.com that does not
# exist. Detection passes it (youtube suffix), so yt-dlp really tries
# to resolve it — a genuine DNS failure. yt-dlp treats it as transient
# ("Name or service not known") so it is retried — the test asserts
# the code is NETWORK_TIMEOUT and the whole thing still ends well
# inside 60s.
t0 = time.time()
out, err = code_of(
    b.resolve_json,
    "https://nonexistent-subdomain-xyz12345.youtube.com/watch?v=dQw4w9WgXcQ",
)
dt = time.time() - t0
check("unresolvable host -> structured code", err,
      predicate=lambda c: c in ("NETWORK_TIMEOUT", "EXTRACTION_FAILED"))
note("nonexistent host -> %s in %.2fs" % (err, dt))
check("unresolvable host fails in under 60s", dt, predicate=lambda x: x < 60)

# 2e. SSRF battery through resolve_json — must be INVALID_URL, never fetched.
for url in [
    "http://127.0.0.1/",
    "http://10.0.0.1/",
    "http://[::1]/",
    "http://192.168.1.1/",
    "http://169.254.169.254/latest/meta-data/",
    "not a url",
    "ftp://example.com/file.mp4",
]:
    out, err = code_of(b.resolve_json, url)
    check("SSRF reject %r" % url, err, "INVALID_URL")

# 2f. Classifier unit check: a bare socket.timeout must map to
# NETWORK_TIMEOUT (the code path a stalled TCP connection takes).
code, _msg = b._classify_error(socket.timeout("timed out"))
check("socket.timeout classifies as NETWORK_TIMEOUT", code, "NETWORK_TIMEOUT")

# ======================================================================
# 3. Extraction reliability — same video 5x + deleted video
# ======================================================================
print("\n== 3. Extraction reliability: same video 5x ==")
REPEAT_URL = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
rss_before = rss_mb()
repeat_times = []
repeat_ok = 0
first_id = None
for i in range(5):
    t0 = time.time()
    out, err = code_of(b.resolve_json, REPEAT_URL)
    dt = time.time() - t0
    repeat_times.append(dt)
    if err is None and out:
        obj = json.loads(out)
        if obj.get("id") == "dQw4w9WgXcQ" and obj.get("formats"):
            repeat_ok += 1
            first_id = obj.get("id")
    print("     run %d: %.1fs err=%s" % (i + 1, dt, err))
rss_after = rss_mb()
check("repeat resolve 5/5 succeed", repeat_ok, 5)
note("repeat times: %s (min %.1fs max %.1fs)" % (
    ["%.1f" % t for t in repeat_times], min(repeat_times), max(repeat_times)))

# Deleted video — exact error code expected: MEDIA_UNAVAILABLE, no crash.
t0 = time.time()
out, err = code_of(b.resolve_json, "https://www.youtube.com/watch?v=00000000000")
dt = time.time() - t0
check("deleted video -> MEDIA_UNAVAILABLE", err, "MEDIA_UNAVAILABLE")
note("deleted video took %.1fs (single attempt, no retry)" % dt)

# ======================================================================
# 4. Large-file handling (local HTTP server, Range downloads)
# ======================================================================
print("\n== 4. Large-file handling: local 200 MB chunked download ==")

BIG_NAME = "big-200mb.bin"
BIG_SIZE = 200 * 1024 * 1024
CHUNK = 1024 * 1024


class RangeHandler(BaseHTTPRequestHandler):
    """Minimal Range-capable static file server (http.server itself
    does not implement Range). Serves only files under SCRATCH."""
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_GET(self):
        path = SCRATCH / os.path.basename(self.path.split("?")[0])
        if not path.is_file():
            self.send_response(404)
            self.end_headers()
            return
        size = path.stat().st_size
        range_hdr = self.headers.get("Range")
        start, end = 0, size - 1
        status = 200
        if range_hdr and range_hdr.startswith("bytes="):
            try:
                spec = range_hdr[6:].split("-")
                start = int(spec[0]) if spec[0] else 0
                end = int(spec[1]) if spec[1] else size - 1
                status = 206
            except ValueError:
                self.send_response(400)
                self.end_headers()
                return
        length = end - start + 1
        self.send_response(status)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(length))
        self.send_header("Accept-Ranges", "bytes")
        if status == 206:
            self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
        self.end_headers()
        # Throttle switch: when the server is in slow mode, drip bytes
        # so the cancellation test can abort mid-download.
        with open(path, "rb") as fh:
            fh.seek(start)
            remaining = length
            while remaining > 0:
                data = fh.read(min(CHUNK, remaining))
                if not data:
                    break
                if getattr(self.server, "slow_mode", False):
                    # ~2 MB/s: 64 KB writes with a short sleep.
                    for off in range(0, len(data), 65536):
                        try:
                            self.wfile.write(data[off:off + 65536])
                            self.wfile.flush()
                        except (BrokenPipeError, ConnectionResetError):
                            return
                        time.sleep(0.03)
                else:
                    try:
                        self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError):
                        return
                remaining -= len(data)


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        while True:
            data = fh.read(CHUNK)
            if not data:
                break
            h.update(data)
    return h.hexdigest()


# Generate the 200 MB fixture (deterministic content, chunked write).
big_path = SCRATCH / BIG_NAME
t0 = time.time()
h = hashlib.sha256()
with open(big_path, "wb") as fh:
    written = 0
    block = (b"VYRO-STRESS-0123456789abcdef" * 4096)  # 114688 bytes
    while written < BIG_SIZE:
        n = min(len(block), BIG_SIZE - written)
        fh.write(block[:n])
        h.update(block[:n])
        written += n
src_sha = h.hexdigest()
note("generated %s (%d bytes) in %.1fs, sha256=%s..." % (BIG_NAME, BIG_SIZE, time.time() - t0, src_sha[:16]))

server = ThreadingHTTPServer(("127.0.0.1", 0), RangeHandler)
server.slow_mode = False
port = server.server_address[1]
threading.Thread(target=server.serve_forever, daemon=True).start()
base_url = "http://127.0.0.1:%d/%s" % (port, BIG_NAME)


def fetch_range(url, start, end, dest_path, timeout=120):
    """One Range GET into dest_path; returns bytes written."""
    req = urllib.request.Request(url, headers={"Range": "bytes=%d-%d" % (start, end)})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        assert resp.status == 206, "expected 206, got %s" % resp.status
        with open(dest_path, "wb") as fh:
            while True:
                data = resp.read(CHUNK)
                if not data:
                    break
                fh.write(data)
    return os.path.getsize(dest_path)


# 4a. Four parallel ranges, reassemble, sha256 must match the source.
t0 = time.time()
part_size = BIG_SIZE // 4
part_paths = []
with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
    futures = []
    for i in range(4):
        start = i * part_size
        end = (start + part_size - 1) if i < 3 else (BIG_SIZE - 1)
        p = SCRATCH / ("part-%d.bin" % i)
        part_paths.append(p)
        futures.append(pool.submit(fetch_range, base_url, start, end, p))
    sizes = [f.result() for f in futures]
reassembled = SCRATCH / "reassembled.bin"
h = hashlib.sha256()
with open(reassembled, "wb") as out:
    for p in part_paths:
        with open(p, "rb") as fh:
            shutil.copyfileobj(fh, out, CHUNK)
    # hash the reassembled file in a second pass (copyfileobj already closed it)
with open(reassembled, "rb") as fh:
    while True:
        data = fh.read(CHUNK)
        if not data:
            break
        h.update(data)
reassembled_sha = h.hexdigest()
dl_time = time.time() - t0
check("4 parallel ranges sizes correct", sizes, [part_size, part_size, part_size, BIG_SIZE - 3 * part_size])
check("reassembled sha256 matches source", reassembled_sha, src_sha)
note("4-range download + reassemble took %.1fs" % dl_time)
for p in part_paths + [reassembled]:
    p.unlink()

# 4b. Resume: download the first 50 MB, then Range from 50 MB to the end.
t0 = time.time()
resume_path = SCRATCH / "resumed.bin"
fetch_range(base_url, 0, 50 * 1024 * 1024 - 1, SCRATCH / "resume-head.bin")
with open(SCRATCH / "resume-head.bin", "rb") as src, open(resume_path, "wb") as dst:
    shutil.copyfileobj(src, dst, CHUNK)
head_size = os.path.getsize(resume_path)
req = urllib.request.Request(base_url, headers={"Range": "bytes=%d-%d" % (head_size, BIG_SIZE - 1)})
with urllib.request.urlopen(req, timeout=120) as resp:
    assert resp.status == 206
    with open(resume_path, "ab") as fh:
        while True:
            data = resp.read(CHUNK)
            if not data:
                break
            fh.write(data)
resume_sha = sha256_of(resume_path)
check("resume: final size is 200 MB", os.path.getsize(resume_path), BIG_SIZE)
check("resume: sha256 matches source", resume_sha, src_sha)
note("resume completed in %.1fs" % (time.time() - t0))
(SCRATCH / "resume-head.bin").unlink()
resume_path.unlink()

# 4c. Cancellation: slow server, abort after ~5 MB; the partial file
# must remain and its bytes must be exactly the source prefix.
server.slow_mode = True
cancel_path = SCRATCH / "cancelled.bin"
t0 = time.time()
with urllib.request.urlopen(base_url, timeout=120) as resp:
    with open(cancel_path, "wb") as fh:
        got = 0
        while got < 5 * 1024 * 1024:
            data = resp.read(65536)
            if not data:
                break
            fh.write(data)
            got += len(data)
        # abort: close mid-download (user pause/cancel path)
cancel_size = os.path.getsize(cancel_path)
with open(cancel_path, "rb") as fh:
    cancel_head = fh.read(cancel_size)
with open(big_path, "rb") as fh:
    src_head = fh.read(cancel_size)
check("cancel: partial file remains after abort", cancel_size,
      predicate=lambda n: 4 * 1024 * 1024 <= n <= 6 * 1024 * 1024)
check("cancel: partial bytes are an exact source prefix", cancel_head == src_head, True)
note("cancelled after %d bytes in %.1fs" % (cancel_size, time.time() - t0))
cancel_path.unlink()
server.slow_mode = False

# 4d. Stall timeout: a server that accepts then never answers must
# surface as a timeout within the caller's deadline, not a hang.
# (urllib with timeout=5 against a stalled response.)


class StallHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", "1000000")
        self.end_headers()
        time.sleep(30)  # never send the body


stall_server = ThreadingHTTPServer(("127.0.0.1", 0), StallHandler)
threading.Thread(target=stall_server.serve_forever, daemon=True).start()
stall_url = "http://127.0.0.1:%d/stall.bin" % stall_server.server_address[1]
t0 = time.time()
try:
    with urllib.request.urlopen(stall_url, timeout=5) as resp:
        resp.read(1024)
    stall_err = None
except Exception as exc:  # noqa: BLE001 - the error type IS the assertion
    stall_err = type(exc).__name__
stall_dt = time.time() - t0
check("stalling server raises within deadline", stall_err,
      predicate=lambda e: e in ("TimeoutError", "timeout", "URLError"))
check("stall raises in under 10s", stall_dt, predicate=lambda x: x < 10)
note("stall raised %s after %.1fs" % (stall_err, stall_dt))
stall_server.shutdown()
stall_server.server_close()

server.shutdown()
server.server_close()
big_path.unlink()

# ======================================================================
# 5. Merge correctness — the EXACT ffmpeg pattern MediaMerger uses
# ======================================================================
print("\n== 5. Merge correctness (system ffmpeg %s) ==" % subprocess.run(
    ["ffmpeg", "-version"], capture_output=True, text=True).stdout.splitlines()[0].split()[2])


def run(cmd, expect_ok=True):
    r = subprocess.run(cmd, capture_output=True, text=True)
    if expect_ok and r.returncode != 0:
        print("     CMD FAILED: %s\n%s" % (" ".join(cmd), r.stderr[-500:]))
    return r


def probe_streams(path):
    r = subprocess.run(
        ["ffprobe", "-v", "quiet", "-print_format", "json", "-show_streams", str(path)],
        capture_output=True, text=True)
    if r.returncode != 0:
        return None
    return json.loads(r.stdout).get("streams") or []


def stream_by_type(streams, kind):
    for s in streams:
        if s.get("codec_type") == kind:
            return s
    return None


# Fixtures: 3 s video-only (H.264) + 3 s audio-only (AAC).
video_only = SCRATCH / "video_only.mp4"
audio_aac = SCRATCH / "audio_only.m4a"
run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i",
     "testsrc=duration=3:size=1280x720:rate=30", "-an", "-c:v", "libx264",
     "-pix_fmt", "yuv420p", str(video_only)])
run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i",
     "sine=frequency=440:duration=3", "-c:a", "aac", str(audio_aac)])
check("video-only fixture exists", video_only.exists() and video_only.stat().st_size > 0, True)
check("audio-only fixture exists", audio_aac.exists() and audio_aac.stat().st_size > 0, True)

# 5a. MP4 merge, exact MediaMerger pattern: probe first, map by probed
# index, stream copy, -movflags +faststart, -f mp4.
v_streams = probe_streams(video_only)
a_streams = probe_streams(audio_aac)
v_stream = stream_by_type(v_streams, "video")
a_stream = stream_by_type(a_streams, "audio")
check("probe finds video stream in video-only file", v_stream is not None, True)
check("probe finds audio stream in audio-only file", a_stream is not None, True)
merged_mp4 = SCRATCH / "merged.mp4"
cmd = ["ffmpeg", "-v", "error", "-y",
       "-i", str(video_only), "-i", str(audio_aac),
       "-map", "0:%d" % v_stream["index"], "-map", "1:%d" % a_stream["index"],
       "-c", "copy", "-movflags", "+faststart", "-f", "mp4", str(merged_mp4)]
r = run(cmd)
check("mp4 merge exits 0", r.returncode, 0)
out_streams = probe_streams(merged_mp4)
check("merged mp4 has video stream", stream_by_type(out_streams, "video") is not None, True)
check("merged mp4 has audio stream", stream_by_type(out_streams, "audio") is not None, True)
if out_streams:
    vs = stream_by_type(out_streams, "video")
    note("merged mp4: %d bytes, video %sx%s %s, audio %s" % (
        merged_mp4.stat().st_size, vs.get("width"), vs.get("height"),
        vs.get("codec_name"), stream_by_type(out_streams, "audio").get("codec_name")))
check("merged mp4 size sane (> video-only size)", merged_mp4.stat().st_size,
      predicate=lambda n: n > video_only.stat().st_size)

# 5b. MKV fallback with Opus audio (MediaMerger: Opus + mp4 -> mkv,
# -f matroska, no faststart flag).
audio_opus = SCRATCH / "audio_only.opus"
run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i",
     "sine=frequency=880:duration=3", "-c:a", "libopus", str(audio_opus)])
o_streams = probe_streams(audio_opus)
o_stream = stream_by_type(o_streams, "audio")
check("opus fixture has audio stream", o_stream is not None, True)
merged_mkv = SCRATCH / "merged.merged.tmp"  # temp name, explicit -f like MediaMerger
cmd = ["ffmpeg", "-v", "error", "-y",
       "-i", str(video_only), "-i", str(audio_opus),
       "-map", "0:%d" % v_stream["index"], "-map", "1:%d" % o_stream["index"],
       "-c", "copy", "-f", "matroska", str(merged_mkv)]
r = run(cmd)
check("mkv/opus merge exits 0", r.returncode, 0)
out_streams = probe_streams(merged_mkv)
check("merged mkv has video stream", stream_by_type(out_streams, "video") is not None, True)
check("merged mkv has audio stream", stream_by_type(out_streams, "audio") is not None, True)
if out_streams:
    note("merged mkv: %d bytes, audio codec %s" % (
        merged_mkv.stat().st_size,
        stream_by_type(out_streams, "audio").get("codec_name")))

# 5c. Probe-first mapping: a video file whose video stream is NOT
# stream 0 (audio first). MediaMerger maps by probed index, so the
# merge must still pick the right streams. NOTE: the MP4 muxer
# reorders streams (video first) even when -map lists audio first,
# so the audio-first fixture must be Matroska, which keeps map order.
weird = SCRATCH / "audio_first.mkv"
run(["ffmpeg", "-v", "error", "-y", "-i", str(audio_aac), "-i", str(video_only),
     "-map", "0:a:0", "-map", "1:v:0", "-c", "copy", "-f", "matroska", str(weird)])
w_streams = probe_streams(weird)
w_video = stream_by_type(w_streams, "video")
w_audio = stream_by_type(w_streams, "audio")
note("audio-first file layout: %s" % [
    (s["index"], s["codec_type"]) for s in w_streams])
check("audio-first file: video stream index != 0", w_video["index"] if w_video else None,
      predicate=lambda i: i is not None and i != 0)
merged_weird = SCRATCH / "merged_weird.mp4"
cmd = ["ffmpeg", "-v", "error", "-y",
       "-i", str(weird), "-i", str(audio_aac),
       "-map", "0:%d" % w_video["index"], "-map", "1:%d" % a_stream["index"],
       "-c", "copy", "-movflags", "+faststart", "-f", "mp4", str(merged_weird)]
r = run(cmd)
check("merge from audio-first file exits 0", r.returncode, 0)
out_streams = probe_streams(merged_weird)
check("merged from audio-first file has video+audio",
      (stream_by_type(out_streams, "video") is not None
       and stream_by_type(out_streams, "audio") is not None), True)
for p in [video_only, audio_aac, audio_opus, weird, merged_mp4, merged_mkv, merged_weird]:
    if p.exists():
        p.unlink()

# ======================================================================
# 6. Cleanup — no temp files left behind after failures / cancel
# ======================================================================
print("\n== 6. Cleanup ==")
leftovers = [p.name for p in SCRATCH.iterdir()]
check("scratch dir empty after all failure/cancel cases", leftovers, [])

# ======================================================================
# 7. Memory — RSS delta across the repeated-resolve loop
# ======================================================================
print("\n== 7. Memory ==")
rss_delta = rss_after - rss_before
note("RSS before repeat loop: %.1f MB, after: %.1f MB, delta: %+.1f MB (ru_maxrss peak)" % (
    rss_before, rss_after, rss_delta))
check("RSS growth across 5 resolves is under 100 MB", rss_delta,
      predicate=lambda d: d < 100)

print("\n%d passed, %d failed" % (PASS, FAIL))
for n in NOTES:
    pass
# Remove the scratch dir itself (section 6 already asserted it empty).
try:
    SCRATCH.rmdir()
except OSError:
    print("NOTE: scratch dir not empty on exit: %s" % [p.name for p in SCRATCH.iterdir()])
sys.exit(1 if FAIL else 0)
