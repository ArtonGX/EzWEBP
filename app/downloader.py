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

_ANSI_RE = re.compile(r"\x1b\[[0-9;]*m")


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
    lower = raw.lower()
    parsed = urlparse(url)
    host = (parsed.hostname or "").lower()
    is_x = "x.com" in host or "twitter.com" in host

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
    if any(tok in lower for tok in ("could not find", "cookies", "dpapi", "decrypt")):
        return (
            "Could not read cookies from the selected browser. "
            "Try closing that browser (Chrome/Edge lock cookie databases) or pick a different browser in Settings."
        )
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

    opts = build_ydl_opts(dest_dir, normalized, cookies_browser=cookies_browser, progress_cb=progress_cb)
    try:
        if progress_cb:
            progress_cb(12.0, "Fetching media info...")
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(normalized, download=True)
            items = _collect_entries(info, dest_dir, ydl, normalized)
    except Exception as exc:
        # Last-chance direct media fallback in case it's a GIF/image host yt-dlp doesn't cover
        try:
            item = _stream_download(normalized, dest_dir, progress_cb=progress_cb)
            if progress_cb:
                progress_cb(100.0, "Download complete")
            return [item]
        except Exception:
            pass
        raise RuntimeError(format_download_error(exc, normalized)) from exc

    if not items:
        raise RuntimeError("No downloadable media was found at this URL.")

    if progress_cb:
        progress_cb(100.0, f"Downloaded {len(items)} clip{'s' if len(items) != 1 else ''}")
    return items
