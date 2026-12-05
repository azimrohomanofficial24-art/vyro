"""yt-dlp bridge for VYRO (Chaquopy embedded Python).

This file was MISSING from the repo — that is why every search failed on
device with ``ModuleNotFoundError: No module named 'ytdlp_bridge'`` and
why no video ever resolved or downloaded: ``YtDlpBridge.kt`` calls
``Python.getInstance().getModule("ytdlp_bridge")`` for search, resolve
and download, and Chaquopy can only find a module that lives in
``app/src/main/python/``. The Kotlin side expects exactly these
functions, returning JSON strings:

* ``search_json(query)`` -> JSON array of video summaries (no formats)
* ``resolve_json(url, cookies=None)`` -> JSON object with ``formats``
* ``version()`` -> yt-dlp version string

STAGE B (engine rebuild, 2026-12-05) adds:

* ``detect_url(url)`` -> JSON object: platform / kind / ids /
  normalised URL, or an ``error`` with a structured code. Pure
  string/host matching — no network, no fetch, so it can never SSRF.
* ``validate_url(url)`` -> raises a coded error for anything that is
  not a plain public ``http(s)`` URL (loopback / RFC-1918 / link-local /
  non-standard ports / non-http schemes are all rejected before any
  network call is made).
* ``health_check()`` -> JSON object: yt-dlp version + whether the
  interpreter, the bridge module and the extractor registry are usable.
* Structured errors: every failure raised from this module carries a
  ``[CODE] message`` prefix (``INVALID_URL``,
  ``UNSUPPORTED_PLATFORM``, ``EXTRACTION_FAILED``, ``NETWORK_TIMEOUT``,
  ``RATE_LIMITED``, ``MEDIA_UNAVAILABLE``). ``YtDlpBridge.kt`` parses
  the prefix into a typed error instead of collapsing everything into
  one generic line. Only transient errors (timeouts, 5xx) are retried;
  deterministic failures (private video, bad URL, login-required) run
  once and fail fast.
* ``resolve_json`` reports playlists instead of silently collapsing to
  the first video (``is_playlist``, ``playlist_count``,
  ``playlist_title``); the first video is still returned for the
  player/download screens, which only handle one video at a time.
* Cookies are only ever sent to YouTube hosts (the only place the
  in-app browser captures them for). They are never sent to any other
  host, and never used to bypass auth / paywalls / private content.

The JSON field names match what ``YtDlpBridge.kt`` parses:
``id, title, uploader, view_count, duration, thumbnail, webpage_url,
upload_date_label`` and per-format ``format_id, url, ext, height, width,
filesize, is_audio_only, abr, vcodec, acodec``.
"""

import ipaddress
import json
import re
import socket
import urllib.parse
from datetime import datetime

import yt_dlp


# ----------------------------------------------------------------------
# Structured errors
# ----------------------------------------------------------------------

class EngineError(RuntimeError):
    """A failure with a machine-readable code.

    Raised as ``RuntimeError("[CODE] message")`` so the Kotlin bridge
    can parse the code out of the message string without any change to
    the JSON success contract.
    """

    def __init__(self, code, message):
        super().__init__("[%s] %s" % (code, message))
        self.code = code
        self.message = message


def _err(code, message):
    return EngineError(code, message)


# ----------------------------------------------------------------------
# URL detection + SSRF guard (pure, no network)
# ----------------------------------------------------------------------

# host (exact or suffix) -> platform. Shorteners map to their platform;
# yt-dlp follows the redirect at extraction time — detection never
# fetches, so a crafted short link cannot make the detector itself
# request an arbitrary host.
_HOST_PLATFORM = [
    ("youtube.com", "youtube"),
    ("youtu.be", "youtube"),
    ("youtube-nocookie.com", "youtube"),
    ("facebook.com", "facebook"),
    ("fb.com", "facebook"),
    ("fb.watch", "facebook"),
    ("instagram.com", "instagram"),
    ("instagr.am", "instagram"),
    ("tiktok.com", "tiktok"),
    ("vm.tiktok.com", "tiktok"),
    ("vt.tiktok.com", "tiktok"),
    ("twitter.com", "x"),
    ("x.com", "x"),
    ("t.co", "x"),
    ("pinterest.com", "pinterest"),
    ("pin.it", "pinterest"),
    ("reddit.com", "reddit"),
    ("old.reddit.com", "reddit"),
    ("redd.it", "reddit"),
    ("vimeo.com", "vimeo"),
    ("threads.net", "threads"),
]

_YOUTUBE_HOSTS = ("youtube.com", "youtu.be", "youtube-nocookie.com")


def _platform_for_host(host):
    """Platform for a host, or "unknown". Subdomains count
    (``m.youtube.com`` is YouTube; ``www.facebook.com`` is Facebook),
    but lookalikes do not (``youtube.com.evil.example`` is unknown)."""
    host = (host or "").lower()
    if host.startswith("www."):
        host = host[4:]
    for suffix, platform in _HOST_PLATFORM:
        if host == suffix or host.endswith("." + suffix):
            return platform
    return "unknown"


def _is_playlist_url(parsed, platform):
    """True when the URL asks for a playlist, not one video."""
    if platform != "youtube":
        return False
    qs = urllib.parse.parse_qs(parsed.query)
    return "list" in qs


def _youtube_kind(parsed):
    path = parsed.path or ""
    qs = urllib.parse.parse_qs(parsed.query)
    if path.startswith("/shorts/"):
        return "shorts"
    if path.startswith("/live/"):
        return "live"
    if path.startswith("/playlist"):
        return "playlist"
    if "list" in qs:
        return "playlist"
    if path in ("/watch", "/embed", "/v") or path.startswith("/watch"):
        return "video"
    if path.startswith("/channel/") or path.startswith("/@") or path.startswith("/c/"):
        return "channel"
    return "video"


def _extract_ids(parsed, platform):
    """Best-effort content ids from the URL (for display/diagnostics
    only — extraction never trusts these, yt-dlp resolves the URL)."""
    qs = urllib.parse.parse_qs(parsed.query)
    video_id = qs.get("v", [""])[0]
    playlist_id = qs.get("list", [""])[0]
    path = (parsed.path or "").strip("/")
    if platform == "youtube" and parsed.netloc.lower().endswith("youtu.be"):
        video_id = path.split("/")[0]
    if platform == "youtube" and "/shorts/" in parsed.path:
        video_id = path.split("/")[1] if "/" in path else ""
    return video_id, playlist_id


def _normalise_youtube(parsed):
    """Canonical YouTube watch URL. ``youtu.be/<id>``, ``m.youtube.com``,
    ``music.youtube.com`` and ``/shorts/<id>`` all become
    ``https://www.youtube.com/watch?v=<id>`` (plus ``&list=`` when the
    original asked for a playlist)."""
    video_id, playlist_id = _extract_ids(parsed, "youtube")
    if not video_id and not playlist_id:
        return "https://www.youtube.com" + (parsed.path or "")
    base = "https://www.youtube.com/watch?v=%s" % video_id if video_id else \
        "https://www.youtube.com/playlist?list=%s" % playlist_id
    if video_id and playlist_id:
        base += "&list=%s" % playlist_id
    return base


def validate_url(url):
    """SSRF / malformed-URL guard. Returns the parsed URL on success,
    raises an EngineError otherwise. Runs BEFORE any network call, and
    never fetches anything itself.

    Rejects: empty input, non-http(s) schemes, missing host, embedded
    credentials, loopback / RFC-1918 / link-local / multicast /
    unspecified addresses, and non-standard ports (only 80/443, or no
    explicit port). Hostnames that do not resolve are left to yt-dlp,
    which reports them as NETWORK_TIMEOUT.
    """
    raw = (url or "").strip()
    if not raw:
        raise _err("INVALID_URL", "No URL given")
    if len(raw) > 2048:
        raise _err("INVALID_URL", "URL is too long")
    try:
        parsed = urllib.parse.urlparse(raw)
    except Exception:
        raise _err("INVALID_URL", "URL could not be parsed")
    if parsed.scheme not in ("http", "https"):
        raise _err("INVALID_URL", "Only http(s) URLs are supported")
    if parsed.username or parsed.password:
        raise _err("INVALID_URL", "URLs with embedded credentials are not supported")
    host = (parsed.hostname or "").strip().lower()
    if not host:
        raise _err("INVALID_URL", "URL has no host")
    # "localhost" is a loopback name even though it is not an IP literal.
    if host == "localhost" or host.endswith(".localhost"):
        raise _err("INVALID_URL", "Private/local addresses are not allowed")
    port = parsed.port
    if port is not None and port not in (80, 443):
        raise _err("INVALID_URL", "Non-standard ports are not allowed")
    # Literal IP hosts: reject anything that is not a public unicast
    # address. Hostnames are resolved by yt-dlp at extraction time.
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        ip = None
    if ip is not None:
        if (
            ip.is_loopback
            or ip.is_private
            or ip.is_link_local
            or ip.is_multicast
            or ip.is_reserved
            or ip.is_unspecified
        ):
            raise _err("INVALID_URL", "Private/local addresses are not allowed")
    return parsed


def detect_url(url):
    """Intelligent URL detection — pure, no network.

    Returns a JSON string: ``platform`` (youtube/facebook/instagram/
    tiktok/x/pinterest/reddit/vimeo/threads/unknown), ``kind``
    (video/shorts/live/playlist/channel/unknown), ``video_id``,
    ``playlist_id``, ``normalized_url`` and, when the URL is not
    usable, an ``error`` object ``{"code", "message"}``.
    """
    try:
        parsed = validate_url(url)
    except EngineError as exc:
        return json.dumps(
            {
                "platform": "unknown",
                "kind": "unknown",
                "video_id": "",
                "playlist_id": "",
                "normalized_url": "",
                "error": {"code": exc.code, "message": exc.message},
            }
        )
    host = (parsed.hostname or "").lower()
    platform = _platform_for_host(host)
    if platform == "unknown":
        return json.dumps(
            {
                "platform": "unknown",
                "kind": "unknown",
                "video_id": "",
                "playlist_id": "",
                "normalized_url": (url or "").strip(),
                "error": {
                    "code": "UNSUPPORTED_PLATFORM",
                    "message": "This site is not supported for download",
                },
            }
        )
    if platform == "youtube":
        kind = _youtube_kind(parsed)
        normalized = _normalise_youtube(parsed)
    else:
        kind = "playlist" if _is_playlist_url(parsed, platform) else "video"
        normalized = (url or "").strip()
    video_id, playlist_id = _extract_ids(parsed, platform)
    return json.dumps(
        {
            "platform": platform,
            "kind": kind,
            "video_id": video_id,
            "playlist_id": playlist_id,
            "normalized_url": normalized,
            "error": None,
        }
    )


# ----------------------------------------------------------------------
# Error classification (yt-dlp exception -> structured code)
# ----------------------------------------------------------------------

def _is_transient(exc):
    """True when a retry might help: timeouts, resets, 5xx, DNS
    blips. Deterministic failures (private video, bad URL, login
    required, 4xx other than 429) must fail fast, once."""
    text = str(exc)
    low = text.lower()
    if isinstance(exc, (socket.timeout, TimeoutError)):
        return True
    transient_markers = (
        "timed out",
        "timeout",
        "temporary failure",
        "connection reset",
        "connection aborted",
        "broken pipe",
        "remote end closed",
        "http error 500",
        "http error 502",
        "http error 503",
        "http error 504",
        "bad gateway",
        "service unavailable",
        "name or service not known",
        "no address associated with hostname",
    )
    return any(m in low for m in transient_markers)


def _classify_error(exc):
    """Map a yt-dlp / network exception to (code, short message).
    Never leaks a traceback, a cookie or a filesystem path."""
    text = str(exc)
    low = text.lower()
    if isinstance(exc, EngineError):
        return exc.code, exc.message
    if "http error 429" in low or "too many requests" in low:
        return "RATE_LIMITED", "YouTube is rate-limiting requests right now. Wait a bit and try again."
    if "http error 403" in low or "http error 401" in low:
        return "EXTRACTION_FAILED", "YouTube refused this request. Try again later."
    if "http error 404" in low or "http error 410" in low:
        return "MEDIA_UNAVAILABLE", "This video is not available any more."
    if (
        "private video" in low
        or "login required" in low
        or "logged-in" in low
        or "log in" in low
        or "requires login" in low
        or "sign in" in low
        or "age" in low and "confirm" in low
        or "this video is unavailable" in low
        or "video unavailable" in low
        or "removed" in low
        or "no video formats found" in low
        or "requested format is not available" in low
    ):
        return "MEDIA_UNAVAILABLE", "This video is private, removed or otherwise unavailable."
    if "unsupported url" in low or "no suitable extractor" in low:
        return "UNSUPPORTED_PLATFORM", "This link is not supported for download."
    if _is_transient(exc):
        return "NETWORK_TIMEOUT", "The network is too slow or unreachable right now."
    return "EXTRACTION_FAILED", "Could not open this video. It may be private, removed, or region-locked."


def version():
    """yt-dlp version, e.g. ``2026.11.23``."""
    return yt_dlp.version.__version__


def _upload_date_label(upload_date):
    """``20261104`` -> ``04 Nov 2026``; anything unparsable -> ``""``."""
    if not upload_date:
        return ""
    try:
        return datetime.strptime(str(upload_date), "%Y%m%d").strftime("%d %b %Y")
    except (ValueError, TypeError):
        return ""


def _thumbnail(entry):
    thumb = entry.get("thumbnail") or ""
    if thumb:
        return thumb
    thumbs = entry.get("thumbnails") or []
    if thumbs:
        return thumbs[-1].get("url") or ""
    return ""


def _summary(entry):
    """One search-result row, in the shape YtDlpBridge.parseVideo reads."""
    vid = entry.get("id") or ""
    webpage_url = entry.get("webpage_url") or ""
    if not webpage_url:
        # Flat extraction (the search-page fallback) gives no
        # webpage_url: rebuild it from the entry's own URL, or from the
        # 11-char video id. Without this the row has a blank link and
        # tapping it can never resolve.
        raw_url = entry.get("url") or ""
        if raw_url.startswith("http"):
            webpage_url = raw_url
        elif len(vid) == 11:
            webpage_url = "https://www.youtube.com/watch?v=%s" % vid
    return {
        "id": vid,
        "title": entry.get("title") or "Untitled video",
        "uploader": entry.get("uploader") or entry.get("channel") or "",
        "view_count": entry.get("view_count"),
        "duration": entry.get("duration") or 0,
        "thumbnail": _thumbnail(entry),
        "webpage_url": webpage_url,
        "upload_date_label": _upload_date_label(entry.get("upload_date")),
    }


def _format(fmt):
    # Storyboard thumbnails (sb0..sb3, mhtml) are not playable streams.
    if (fmt.get("ext") or "") == "mhtml":
        return None
    url = fmt.get("url") or ""
    if not url:
        return None
    vcodec = fmt.get("vcodec") or ""
    return {
        "format_id": str(fmt.get("format_id") or ""),
        "url": url,
        "ext": fmt.get("ext") or "",
        "height": int(fmt.get("height") or 0),
        "width": int(fmt.get("width") or 0),
        "filesize": int(
            fmt.get("filesize") or fmt.get("filesize_approx") or -1
        ),
        "is_audio_only": vcodec == "none",
        "abr": int(fmt.get("abr") or 0),
        "vcodec": vcodec,
        "acodec": fmt.get("acodec") or "",
    }


def _ydl_opts(cookies=None, url=None):
    opts = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        # Strong engine: never hang forever on a slow network, and retry
        # transient failures instead of failing the search on one hiccup.
        "socket_timeout": 30,
        "retries": 2,
        "fragment_retries": 2,
        # Never download here — the Kotlin chunked downloader fetches the
        # direct stream URLs this bridge returns.
        "skip_download": True,
    }
    if cookies:
        # Cookies captured from the in-app browser session, e.g.
        # "name=value; name2=value2". Sent as a plain Cookie header so
        # signed-in / age-gated pages can resolve — but ONLY to YouTube
        # hosts, the only place those cookies came from. A host's
        # cookies are never sent to another host, and never used to
        # bypass auth, paywalls or private-content restrictions.
        host = ""
        try:
            host = (urllib.parse.urlparse(url or "").hostname or "").lower()
        except Exception:
            host = ""
        if any(host == h or host.endswith("." + h) for h in _YOUTUBE_HOSTS):
            opts["http_headers"] = {"Cookie": cookies}
    return opts


def _extract(ydl, query_or_url):
    """extract_info with one retry — but ONLY for transient errors.
    A deterministic failure (private video, bad URL, login required)
    must fail fast, once; retrying it just doubles the wait."""
    try:
        return ydl.extract_info(query_or_url, download=False)
    except Exception as exc:
        if not _is_transient(exc):
            raise
        return ydl.extract_info(query_or_url, download=False)


def _raise_coded(exc):
    """Re-raise any extraction failure as a coded EngineError."""
    code, message = _classify_error(exc)
    raise _err(code, message)


def health_check():
    """Runtime dependency health check — no network.

    Returns a JSON string: yt-dlp version, whether the bridge module
    imported, and whether the extractor registry is usable (the
    YouTube extractor must be present). The Kotlin side calls this
    once after Python starts and logs the result.
    """
    try:
        import yt_dlp.extractor as _ext

        extractors = _ext.gen_extractors()
        youtube_ok = any("Youtube" in type(e).__name__ for e in extractors)
        return json.dumps(
            {
                "yt_dlp_version": version(),
                "bridge_ok": True,
                "extractor_count": len(extractors),
                "youtube_extractor_ok": bool(youtube_ok),
            }
        )
    except Exception as exc:
        return json.dumps(
            {
                "yt_dlp_version": version(),
                "bridge_ok": False,
                "extractor_count": 0,
                "youtube_extractor_ok": False,
                "error": str(exc)[:200],
            }
        )


def _search_page_url(query):
    """Direct YouTube search-results page for ``query``.

    On-device the ``ytsearch`` API path can fail with a DNS error
    ("[Errno 7] No address associated with hostname") while the plain
    www.youtube.com host still resolves — a pasted video link resolves
    fine on the same phone, so this page URL is the fallback host that
    is proven to work there. yt-dlp reads the same entries out of it.
    """
    import urllib.parse

    return "https://www.youtube.com/results?search_query=%s" % urllib.parse.quote_plus(query)


def _is_video(entry):
    """True for a video entry. The search page also returns channel and
    playlist rows (24-char UC… ids, PL… ids) — showing one as a video
    would open a channel page instead of playing, so those are dropped.
    YouTube video ids are always 11 characters."""
    vid = entry.get("id") or ""
    if len(vid) == 11:
        return True
    url = entry.get("webpage_url") or entry.get("url") or ""
    return "watch?v=" in url


def search_json(query):
    """YouTube search for ``query`` — up to 10 results, JSON array.

    ROUND 9 (2026-12-05): the old code ran a FULL ``ytsearch10:``
    first — yt-dlp then fetched full metadata for every one of the
    10 results (10 separate page fetches, ~37s in the VM test, and
    the DNS-failing API path on his phone), so a search sat spinning
    and came back empty. Now FLAT extraction goes first
    (``ytsearch10:`` with ``extract_flat`` — one call, 2.8s in the
    VM test, thumbnails included), with the flat search-results
    page as fallback. Raises a SHORT error — the UI shows a friendly
    message + Retry, never a raw traceback.
    """
    query = (query or "").strip()
    if not query:
        return "[]"
    flat_opts = dict(_ydl_opts())
    flat_opts["extract_flat"] = True
    flat_opts["socket_timeout"] = 15
    flat_opts["retries"] = 1
    info = None
    with yt_dlp.YoutubeDL(flat_opts) as flat_ydl:
        for target in ("ytsearch10:%s" % query, _search_page_url(query)):
            try:
                info = flat_ydl.extract_info(target, download=False)
                if (info or {}).get("entries"):
                    break
                info = None
            except Exception as exc:
                if not _is_transient(exc):
                    _raise_coded(exc)
                info = None
    if not info:
        raise _err("EXTRACTION_FAILED", "Search failed")
    entries = (info or {}).get("entries") or []
    return json.dumps([_summary(e) for e in entries if e and _is_video(e)])


def trending_json():
    """YouTube's real Trending feed — up to 20 videos, JSON array.

    This is what the Home grid shows on launch. ROUND 8 (2026-12-05):
    the old order tried the full (non-flat) /feed/trending page FIRST —
    that page redirects to the YouTube home page, and a full extraction
    of that huge page takes minutes on a phone connection, so the grid
    sat on "Loading trending…" for ages before the working fallback
    ever ran (user: "অনেক দেরি হল"). Now the FAST path goes first: a
    flat read of the plain search-results page for "trending" — the
    one proven to work on his phone (75 videos in the VM test) — then
    ytsearch, then the flat feed page. The slow full feed-page
    extraction is dropped entirely. Each attempt gets ONE try with a
    short 15s socket timeout and a single yt-dlp retry, so a dead
    attempt dies in seconds instead of minutes.
    """
    opts = dict(_ydl_opts())
    opts["extract_flat"] = True
    opts["socket_timeout"] = 15
    opts["retries"] = 1
    attempts = [
        _search_page_url("trending"),
        "ytsearch20:trending",
        "https://www.youtube.com/feed/trending",
    ]
    info = None
    with yt_dlp.YoutubeDL(opts) as ydl:
        for target in attempts:
            try:
                info = ydl.extract_info(target, download=False)
                if (info or {}).get("entries"):
                    break
                info = None
            except Exception as exc:
                if not _is_transient(exc):
                    _raise_coded(exc)
                info = None
    if not info:
        raise _err("EXTRACTION_FAILED", "Could not load trending videos")
    entries = (info or {}).get("entries") or []
    videos = [_summary(e) for e in entries if e and _is_video(e)]
    return json.dumps(videos[:20])


def resolve_json(url, cookies=None):
    """Full metadata + direct formats for one video URL, as a JSON object.

    STAGE B: the URL is validated first (SSRF/malformed guard); a
    playlist URL is REPORTED (``is_playlist`` / ``playlist_count`` /
    ``playlist_title``) instead of silently collapsing to its first
    video — the first video is still returned, because the
    player/download screens only ever handle one video at a time.
    Failures raise a coded EngineError (see ``_classify_error``).
    """
    url = (url or "").strip()
    if not url:
        raise _err("INVALID_URL", "No video URL given")
    validate_url(url)
    detection = json.loads(detect_url(url))
    if detection.get("error"):
        err = detection["error"]
        raise _err(err["code"], err["message"])
    with yt_dlp.YoutubeDL(_ydl_opts(cookies, url)) as ydl:
        try:
            info = _extract(ydl, url)
        except EngineError:
            raise
        except Exception as exc:
            _raise_coded(exc)
    if not info:
        raise _err("MEDIA_UNAVAILABLE", "Could not open this video")
    # A playlist URL resolves to its first video — reported, not hidden.
    entries = info.get("entries")
    is_playlist = bool(entries)
    playlist_count = len(entries) if entries else 0
    if entries:
        info = next((e for e in entries if e), None) or info
    out = _summary(info)
    out["is_playlist"] = is_playlist
    out["playlist_count"] = playlist_count
    out["playlist_title"] = (info.get("title") or "") if is_playlist else ""
    out["platform"] = detection.get("platform", "unknown")
    formats = []
    for fmt in info.get("formats") or []:
        item = _format(fmt)
        if item is not None:
            formats.append(item)
    out["formats"] = formats
    return json.dumps(out)
