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
    return {
        "id": entry.get("id") or "",
        "title": entry.get("title") or "Untitled video",
        "uploader": entry.get("uploader") or entry.get("channel") or "",
        "view_count": entry.get("view_count"),
        "duration": entry.get("duration") or 0,
        "thumbnail": _thumbnail(entry),
        "webpage_url": entry.get("webpage_url") or "",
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


def search_json(query):
    """YouTube search for ``query`` — up to 10 results, JSON array."""
    query = (query or "").strip()
    if not query:
        return "[]"
    with yt_dlp.YoutubeDL(_ydl_opts()) as ydl:
        try:
            info = _extract(ydl, "ytsearch10:%s" % query)
        except Exception as exc:  # surfaced to the UI as "Search failed"
            raise RuntimeError("Search failed: %s" % exc)
    entries = (info or {}).get("entries") or []
    return json.dumps([_summary(e) for e in entries if e])


def resolve_json(url, cookies=None):
    """Full metadata + direct formats for one video URL, as a JSON object."""
    url = (url or "").strip()
    if not url:
        raise RuntimeError("No video URL given")
    with yt_dlp.YoutubeDL(_ydl_opts(cookies)) as ydl:
        try:
            info = _extract(ydl, url)
        except Exception as exc:
            raise RuntimeError("Could not open this video: %s" % exc)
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
