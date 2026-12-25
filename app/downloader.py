"""URL normalization and media downloader (direct HTTP + yt-dlp for X/Twitter and any source)."""

from __future__ import annotations

import mimetypes
import os
import re
import uuid
from pathlib import Path
from typing import Callable, Optional
from urllib.parse import urlparse, urlunparse

import requests

from app.paths import get_ffmpeg_path

ProgressCallback = Callable[[float, str], None]

_BROWSER_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/131.0.0.0 Safari/537.36"
)

_TWITTER_MIRROR_HOSTS = {
    "twitter.com",
    "www.twitter.com",
    "mobile.twitter.com",
    "mobile.x.com",
    "www.x.com",
    "fxtwitter.com",
    "www.fxtwitter.com",
    "vxtwitter.com",
    "www.vxtwitter.com",
    "fixupx.com",
    "www.fixupx.com",
    "fixvx.com",
    "www.fixvx.com",
}

_DIRECT_MEDIA_EXTENSIONS = {
    ".gif", ".webp", ".mp4", ".webm", ".mov", ".m4v", ".mkv", ".avi",
    ".png", ".jpg", ".jpeg", ".bmp",
}

_CONTENT_TYPE_EXT = {
    "image/gif": ".gif",
    "image/webp": ".webp",
    "image/png": ".png",
    "image/jpeg": ".jpg",
    "image/jpg": ".jpg",
    "image/bmp": ".bmp",
    "video/mp4": ".mp4",
    "video/webm": ".webm",
    "video/quicktime": ".mov",
    "video/x-matroska": ".mkv",
    "video/x-msvideo": ".avi",
}

_X_STATUS_RE = re.compile(r"^/([^/]+)/status/(\d+)", re.IGNORECASE)
_ANSI_RE = re.compile(r"\x1b\[[0-9;]*m")
_DUP_ERROR_RE = re.compile(r"^(?:ERROR:\s*)+", re.IGNORECASE)


def _is_cookie_error(exc: Exception) -> bool:
    lower = str(exc).lower()
    return any(tok in lower for tok in ("cookie", "could not copy", "dpapi", "decrypt"))


def _is_auth_error(exc: Exception) -> bool:
    lower = str(exc).lower()
    return any(
        tok in lower
        for tok in ("nsfw", "age-restricted", "sensitive", "log in", "login", "authentication", "sign in")
    )


def _extract_fxtwitter_videos(payload: dict) -> list[dict]:
    """Extract downloadable MP4 video/GIF items from an api.fxtwitter.com JSON response."""
    tweet = payload.get("tweet") if isinstance(payload, dict) else None
    if not isinstance(tweet, dict):
        return []
    media = tweet.get("media")
    if not isinstance(media, dict):
        return []

    raw_items: list[dict] = []
    if isinstance(media.get("videos"), list) and media["videos"]:
        raw_items.extend(media["videos"])
    elif isinstance(media.get("all"), list):
        for entry in media["all"]:
            if isinstance(entry, dict) and str(entry.get("type") or "").lower() in ("video", "gif"):
                raw_items.append(entry)

    results: list[dict] = []
    seen_urls: set[str] = set()
    for entry in raw_items[:6]:
        if not isinstance(entry, dict):
            continue
        best_url = str(entry.get("url") or "").strip()
        variants = entry.get("variants")
        if isinstance(variants, list):
            mp4s = [
                v for v in variants
                if isinstance(v, dict)
                and "mp4" in str(v.get("content_type") or "").lower()
                and str(v.get("url") or "").startswith("https://")
            ]
            if mp4s:
                mp4s.sort(key=lambda v: int(v.get("bitrate") or 0), reverse=True)
                best_url = str(mp4s[0]["url"])
        if best_url.startswith("https://") and best_url not in seen_urls:
            seen_urls.add(best_url)
            results.append(
                {
                    "url": best_url,
                    "title": str(tweet.get("text") or "x_clip")[:60].strip() or "x_clip",
                }
            )
    return results


def _download_via_fxtwitter(
    url: str,
    dest_dir: str,
    progress_cb: Optional[ProgressCallback] = None,
) -> list[dict]:
    """Public X/Twitter fallback via api.fxtwitter.com when yt-dlp fails anonymously."""
    parsed = urlparse(url)
    host = (parsed.hostname or "").lower()
    if host not in {"x.com", "twitter.com"} and not host.endswith(".x.com") and not host.endswith(".twitter.com"):
        return []
    match = _X_STATUS_RE.match(parsed.path or "")
    if not match:
        return []
    user, status_id = match.group(1), match.group(2)
    api_url = f"https://api.fxtwitter.com/{user}/status/{status_id}"
    resp = requests.get(api_url, headers={"User-Agent": _BROWSER_UA}, timeout=10)
    if resp.status_code != 200:
        return []
    videos = _extract_fxtwitter_videos(resp.json())
    if not videos:
        return []
    downloaded: list[dict] = []
    for idx, vid in enumerate(videos):
        if progress_cb:
            progress_cb(30.0 + (idx / len(videos)) * 60.0, f"Downloading clip {idx + 1} of {len(videos)}...")
        item = _stream_download(vid["url"], dest_dir, ext_hint=".mp4", progress_cb=progress_cb)
        item["title"] = vid["title"]
        item["source_url"] = url
        downloaded.append(item)
    return downloaded


def normalize_url(url: str) -> str:
    """Clean a pasted URL, add https:// if missing, and normalize X/Twitter mirror domains."""
    raw = (url or "").strip()
    if not raw:
        raise ValueError("Please enter a valid URL.")

    if not re.match(r"^https?://", raw, re.IGNORECASE):
        raw = "https://" + raw.lstrip("/")

    parsed = urlparse(raw)
    if not parsed.netloc:
        raise ValueError("Please enter a valid URL.")

    host = parsed.netloc.lower()
    # Preserve port if present (e.g., localhost tests)
    hostname = parsed.hostname.lower() if parsed.hostname else host
    if hostname in _TWITTER_MIRROR_HOSTS:
        port_part = f":{parsed.port}" if parsed.port else ""
        netloc = f"x.com{port_part}"
        parsed = parsed._replace(netloc=netloc)

    return urlunparse(parsed)


def _ext_from_content_type(content_type: Optional[str]) -> Optional[str]:
    if not content_type:
        return None
    mime = content_type.split(";", 1)[0].strip().lower()
    if mime in _CONTENT_TYPE_EXT:
        return _CONTENT_TYPE_EXT[mime]
    if mime.startswith("image/") or mime.startswith("video/"):
        guessed = mimetypes.guess_extension(mime)
        if guessed:
            return ".jpg" if guessed == ".jpe" else guessed
    return None


def is_direct_media_url(url: str, timeout: int = 8) -> tuple[bool, Optional[str]]:
    """Return (is_direct_media, extension) by checking path suffix and optional HEAD request."""
    parsed = urlparse(url)
    ext = Path(parsed.path).suffix.lower()
    if ext in _DIRECT_MEDIA_EXTENSIONS:
        return True, ext

    try:
        resp = requests.head(
            url,
            allow_redirects=True,
            timeout=timeout,
            headers={"User-Agent": _BROWSER_UA},
        )
        ctype = resp.headers.get("Content-Type", "")
        inferred = _ext_from_content_type(ctype)
        if inferred:
            return True, inferred
    except Exception:
        pass
    return False, None


def _stream_download(
    url: str,
    dest_dir: str,
    ext_hint: Optional[str] = None,
    progress_cb: Optional[ProgressCallback] = None,
) -> dict:
    """Download a direct image/GIF/video URL via streaming HTTP."""
    headers = {"User-Agent": _BROWSER_UA}
    with requests.get(url, stream=True, timeout=30, headers=headers, allow_redirects=True) as resp:
        resp.raise_for_status()
        ctype = resp.headers.get("Content-Type", "")
        mime = ctype.split(";", 1)[0].strip().lower()
        if mime and not (
            mime.startswith("image/")
            or mime.startswith("video/")
            or mime == "application/octet-stream"
        ):
            raise ValueError(f"URL did not return a media file (got {mime}).")

        ext = _ext_from_content_type(ctype) or ext_hint or Path(urlparse(resp.url).path).suffix.lower()
        if ext not in _DIRECT_MEDIA_EXTENSIONS:
            ext = ".mp4" if mime.startswith("video/") else ".gif"

        url_stem = Path(urlparse(resp.url).path).stem
        safe_stem = re.sub(r"[^A-Za-z0-9_-]+", "_", url_stem).strip("_")[:48] or "media"
        filename = f"{safe_stem}_{uuid.uuid4().hex[:6]}{ext}"
        out_path = os.path.join(dest_dir, filename)

        total = int(resp.headers.get("Content-Length") or 0)
        downloaded = 0
        with open(out_path, "wb") as fh:
            for chunk in resp.iter_content(chunk_size=65536):
                if not chunk:
                    continue
                fh.write(chunk)
                downloaded += len(chunk)
                if progress_cb and total > 0:
                    pct = min(98.0, (downloaded / total) * 100.0)
                    progress_cb(pct, f"Downloading... {pct:.0f}%")
                elif progress_cb:
                    progress_cb(50.0, f"Downloading... {downloaded / (1024 * 1024):.1f} MB")

    return {"path": out_path, "title": safe_stem, "source_url": url}


def build_ydl_opts(
    dest_dir: str,
    url: str,
    cookies_browser: str = "",
    progress_cb: Optional[ProgressCallback] = None,
) -> dict:
    """Build yt-dlp options tailored for X/Twitter and general video/GIF hosts."""
    parsed = urlparse(url)
    host = (parsed.hostname or "").lower()
    is_youtube_watch = ("youtube.com" in host or "youtu.be" in host) and ("list=" in parsed.query)
    is_twitter = host in {"x.com", "twitter.com"} or host.endswith(".x.com") or host.endswith(".twitter.com")

    def _hook(d: dict) -> None:
        if not progress_cb:
            return
        status = d.get("status")
        if status == "downloading":
            total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            downloaded = d.get("downloaded_bytes") or 0
            if total > 0:
                pct = min(98.0, (downloaded / total) * 100.0)
                speed = d.get("speed")
                speed_txt = f" ({speed / (1024 * 1024):.1f} MB/s)" if speed else ""
                progress_cb(pct, f"Downloading... {pct:.0f}%{speed_txt}")
            else:
                progress_cb(45.0, "Downloading video...")
        elif status == "finished":
            progress_cb(98.0, "Finalizing media...")

    opts: dict = {
        "format": (
            "bestvideo[vcodec^=avc][ext=mp4]/best[vcodec^=avc][ext=mp4]/"
            "bestvideo[ext=mp4]/best[ext=mp4]/bestvideo/best"
        ),
        "outtmpl": os.path.join(dest_dir, "%(id)s_%(autonumber)s.%(ext)s"),
        "ffmpeg_location": get_ffmpeg_path(),
        "quiet": True,
        "no_warnings": True,
        "no_color": True,
        "noplaylist": True if is_youtube_watch else False,
        "playlistend": 6 if is_twitter else 1 if is_youtube_watch else 6,
        "http_headers": {"User-Agent": _BROWSER_UA},
        "progress_hooks": [_hook],
    }
    browser = (cookies_browser or "").strip().lower()
    if browser:
        opts["cookiesfrombrowser"] = (browser,)
    return opts


def format_download_error(exc: Exception, url: str) -> str:
    """Translate raw yt-dlp/network errors into clear, actionable messages."""
    raw = _ANSI_RE.sub("", str(exc)).strip()
    raw = _DUP_ERROR_RE.sub("", raw).strip()
    lower = raw.lower()
    parsed = urlparse(url)
    host = (parsed.hostname or "").lower()
    is_x = "x.com" in host or "twitter.com" in host

    if any(tok in lower for tok in ("cookie", "could not copy", "could not find", "dpapi", "decrypt")):
        return (
            "Could not read cookies from your browser because it locks its cookie database while open. "
            "Try closing Chrome/Brave/Edge briefly, switch to Firefox in Settings, or set Browser cookies to None for public posts."
        )
    if any(tok in lower for tok in ("nsfw", "age-restricted", "sensitive", "log in", "login", "authentication", "sign in")):
        if is_x:
            return (
                "This X/Twitter post requires sign-in (age-restricted or protected). "
                "Open Settings and select a Browser Cookies source (Chrome, Edge, Firefox, or Brave), then retry."
            )
        return (
            "This link requires sign-in to access. "
            "Open Settings and choose a Browser Cookies source to authenticate, then retry."
        )
    if any(tok in lower for tok in ("rate limit", "429", "too many requests")):
        return "The site rate-limited this request. Wait a moment or enable Browser Cookies in Settings and try again."
    if "no video could be found" in lower or "no video formats" in lower:
        return "No downloadable video or GIF was found at this URL."
    if "private" in lower or "protected" in lower:
        return "This media appears to be private or protected."
    if len(raw) > 220:
        raw = raw[:220].rstrip() + "..."
    return raw or "Failed to download media from that URL."


def _collect_entries(info: dict, dest_dir: str, ydl, source_url: str) -> list[dict]:
    items: list[dict] = []
    raw_entries = info.get("entries") if isinstance(info, dict) and info.get("entries") else [info]
    for entry in raw_entries:
        if not isinstance(entry, dict):
            continue
        candidate_path = None
        for req in entry.get("requested_downloads") or []:
            fp = req.get("filepath")
            if fp and os.path.isfile(fp):
                candidate_path = fp
                break
        if not candidate_path:
            fp = entry.get("_filename")
            if fp and os.path.isfile(fp):
                candidate_path = fp
        if not candidate_path:
            try:
                guessed = ydl.prepare_filename(entry)
                if os.path.isfile(guessed):
                    candidate_path = guessed
            except Exception:
                pass
        if candidate_path and os.path.isfile(candidate_path):
            items.append(
                {
                    "path": candidate_path,
                    "title": str(entry.get("title") or Path(candidate_path).stem),
                    "source_url": str(entry.get("webpage_url") or source_url),
                }
            )

    if not items:
        # Fallback: scan destination directory for newly created media files
        for p in sorted(Path(dest_dir).iterdir()):
            if p.is_file() and p.suffix.lower() in _DIRECT_MEDIA_EXTENSIONS:
                items.append({"path": str(p), "title": p.stem, "source_url": source_url})
    return items


def download_from_url(
    url: str,
    dest_dir: str,
    cookies_browser: str = "",
    progress_cb: Optional[ProgressCallback] = None,
) -> list[dict]:
    """Download video(s), GIF, or image from a URL into `dest_dir`."""
    os.makedirs(dest_dir, exist_ok=True)
    normalized = normalize_url(url)

    if progress_cb:
        progress_cb(5.0, "Inspecting URL...")

    # Fast path for direct image/GIF/video URLs
    is_direct, ext_hint = is_direct_media_url(normalized)
    if is_direct:
        try:
            item = _stream_download(normalized, dest_dir, ext_hint=ext_hint, progress_cb=progress_cb)
            if progress_cb:
                progress_cb(100.0, "Download complete")
            return [item]
        except Exception:
            # Fall through to yt-dlp if direct fetch fails (e.g., hotlink protection or HTML wrapper)
            pass

    import yt_dlp

    def _run_ytdlp(browser: str) -> list[dict]:
        opts = build_ydl_opts(dest_dir, normalized, cookies_browser=browser, progress_cb=progress_cb)
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(normalized, download=True)
            return _collect_entries(info, dest_dir, ydl, normalized)

    # 1. Always try anonymous yt-dlp first so open Chromium browsers never break public links
    anon_exc: Optional[Exception] = None
    items: list[dict] = []
    try:
        if progress_cb:
            progress_cb(12.0, "Fetching media info...")
        items = _run_ytdlp("")
    except Exception as exc:
        anon_exc = exc

    # 2. If anonymous yt-dlp failed on X/Twitter, try public fxtwitter API fallback
    if not items:
        try:
            fx_items = _download_via_fxtwitter(normalized, dest_dir, progress_cb=progress_cb)
            if fx_items:
                if progress_cb:
                    progress_cb(100.0, f"Downloaded {len(fx_items)} clip{'s' if len(fx_items) != 1 else ''}")
                return fx_items
        except Exception:
            pass

    # 3. Only if anonymous attempts failed AND user configured cookies, retry with browser cookies
    browser = (cookies_browser or "").strip().lower()
    if not items and browser:
        try:
            if progress_cb:
                progress_cb(20.0, "Retrying with browser cookies...")
            items = _run_ytdlp(browser)
        except Exception as cookie_exc:
            if _is_cookie_error(cookie_exc) and anon_exc is not None and _is_auth_error(anon_exc):
                raise RuntimeError(
                    "This post requires sign-in, and your browser locked its cookie database while running. "
                    "Briefly close Chrome/Brave/Edge (or switch to Firefox in Settings) and retry."
                ) from cookie_exc
            if _is_cookie_error(cookie_exc):
                raise RuntimeError(format_download_error(cookie_exc, normalized)) from cookie_exc
            raise RuntimeError(format_download_error(cookie_exc, normalized)) from cookie_exc

    # 4. Last-chance direct media fallback in case it's a GIF/image URL yt-dlp doesn't cover
    if not items:
        try:
            item = _stream_download(normalized, dest_dir, progress_cb=progress_cb)
            if progress_cb:
                progress_cb(100.0, "Download complete")
            return [item]
        except Exception:
            pass
        if anon_exc is not None:
            raise RuntimeError(format_download_error(anon_exc, normalized)) from anon_exc
        raise RuntimeError("No downloadable media was found at this URL.")

    if progress_cb:
        progress_cb(100.0, f"Downloaded {len(items)} clip{'s' if len(items) != 1 else ''}")
    return items
