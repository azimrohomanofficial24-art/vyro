"""yt-dlp bridge for VYRO (Chaquopy embedded Python).

This file was MISSING from the repo — that is why every search failed on
device with ``ModuleNotFoundError: No module named 'ytdlp_bridge'`` and
why no video ever resolved or downloaded: ``YtDlpBridge.kt`` calls
``Python.getInstance().getModule("ytdlp_bridge")`` for search, resolve
and download, and Chaquopy can only find a module that lives in
``app/src/main/python/``. The Kotlin side expects exactly these three
functions, returning JSON strings:

* ``search_json(query)`` -> JSON array of video summaries (no formats)
* ``resolve_json(url, cookies=None)`` -> JSON object with ``formats``
* ``version()`` -> yt-dlp version string

The JSON field names match what ``YtDlpBridge.kt`` parses:
``id, title, uploader, view_count, duration, thumbnail, webpage_url,
upload_date_label`` and per-format ``format_id, url, ext, height, width,
filesize, is_audio_only, abr, vcodec, acodec``.
"""

import json
from datetime import datetime

import yt_dlp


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


def _ydl_opts(cookies=None):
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
        # signed-in / age-gated pages can resolve.
        opts["http_headers"] = {"Cookie": cookies}
    return opts


def _extract(ydl, query_or_url):
    """extract_info with one retry — a single network hiccup must not
    kill a search or a resolve."""
    last_error = None
    for _ in range(2):
        try:
            return ydl.extract_info(query_or_url, download=False)
        except Exception as exc:
            last_error = exc
    raise last_error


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
            except Exception:
                info = None
    if not info:
        raise RuntimeError("Search failed")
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
            except Exception:
                info = None
    if not info:
        raise RuntimeError("Could not load trending videos")
    entries = (info or {}).get("entries") or []
    videos = [_summary(e) for e in entries if e and _is_video(e)]
    return json.dumps(videos[:20])


def resolve_json(url, cookies=None):
    """Full metadata + direct formats for one video URL, as a JSON object."""
    url = (url or "").strip()
    if not url:
        raise RuntimeError("No video URL given")
    with yt_dlp.YoutubeDL(_ydl_opts(cookies)) as ydl:
        try:
            info = _extract(ydl, url)
        except Exception:
            # Short error only — the UI shows a friendly message + Retry,
            # never the raw yt-dlp traceback.
            raise RuntimeError("Could not open this video")
    if not info:
        raise RuntimeError("Could not open this video")
    # A playlist URL resolves to its first video — the player/download
    # screens only ever handle one video at a time.
    entries = info.get("entries")
    if entries:
        info = next((e for e in entries if e), None) or info
    out = _summary(info)
    formats = []
    for fmt in info.get("formats") or []:
        item = _format(fmt)
        if item is not None:
            formats.append(item)
    out["formats"] = formats
    return json.dumps(out)
