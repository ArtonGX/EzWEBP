"""Tests for app.downloader."""

from __future__ import annotations

import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

from PIL import Image

from app.downloader import (
    build_ydl_opts,
    download_from_url,
    format_download_error,
    normalize_url,
)


def test_normalize_url_variants():
    assert normalize_url("https://x.com/user/status/123") == "https://x.com/user/status/123"
    assert normalize_url("https://twitter.com/user/status/123") == "https://x.com/user/status/123"
    assert normalize_url("https://fxtwitter.com/user/status/123") == "https://x.com/user/status/123"
    assert normalize_url("https://vxtwitter.com/user/status/123") == "https://x.com/user/status/123"
    assert normalize_url("https://fixupx.com/user/status/123") == "https://x.com/user/status/123"
    assert normalize_url("https://mobile.twitter.com/user/status/123") == "https://x.com/user/status/123"
    assert normalize_url("mobile.x.com/user/status/123") == "https://x.com/user/status/123"
    assert normalize_url("https://example.com/clip.gif") == "https://example.com/clip.gif"


def test_build_ydl_opts_cookies_and_ffmpeg(tmp_path: Path):
    opts = build_ydl_opts(str(tmp_path), "https://x.com/user/status/42", cookies_browser="firefox")
    assert opts["cookiesfrombrowser"] == ("firefox",)
    assert opts["ffmpeg_location"]
    assert opts["quiet"] is True
    assert opts["noplaylist"] is False
    assert "avc" in opts["format"]

    yt_opts = build_ydl_opts(str(tmp_path), "https://www.youtube.com/watch?v=abc&list=PL123")
    assert yt_opts["noplaylist"] is True
    assert "cookiesfrombrowser" not in yt_opts


def test_format_download_error_twitter_auth():
    msg = format_download_error(RuntimeError("This video is NSFW / age-restricted; please log in"), "https://x.com/a/status/1")
    assert "Browser Cookies" in msg
    assert "Settings" in msg

    rate_msg = format_download_error(RuntimeError("HTTP Error 429: Too Many Requests"), "https://x.com/a/status/1")
    assert "rate-limited" in rate_msg.lower()

    cookie_msg = format_download_error(
        RuntimeError("ERROR: ERROR: Could not copy Chrome cookie database. See https://github.com/yt-dlp/yt-dlp/issues/7271"),
        "https://x.com/user/status/123",
    )
    assert "ERROR:" not in cookie_msg
    assert "locks its cookie database" in cookie_msg.lower()


def test_extract_fxtwitter_videos():
    from app.downloader import _extract_fxtwitter_videos

    payload = {
        "tweet": {
            "text": "cool clip",
            "media": {
                "videos": [
                    {
                        "url": "https://video.twimg.com/low.mp4",
                        "variants": [
                            {"content_type": "application/x-mpegURL", "url": "https://video.twimg.com/x.m3u8"},
                            {"content_type": "video/mp4", "bitrate": 832000, "url": "https://video.twimg.com/med.mp4"},
                            {"content_type": "video/mp4", "bitrate": 2176000, "url": "https://video.twimg.com/hd.mp4"},
                        ],
                    }
                ]
            },
        }
    }
    vids = _extract_fxtwitter_videos(payload)
    assert len(vids) == 1
    assert vids[0]["url"] == "https://video.twimg.com/hd.mp4"
    assert vids[0]["title"] == "cool clip"


def test_download_tries_anonymous_before_cookies(monkeypatch, tmp_path: Path):
    import sys
    import types
    import app.downloader as dl

    seen_cookies: list[object] = []
    out_file = tmp_path / "clip.mp4"
    out_file.write_bytes(b"fake")

    class FakeYDL:
        def __init__(self, opts):
            seen_cookies.append(opts.get("cookiesfrombrowser"))

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def extract_info(self, url, download=True):
            return {"title": "pub", "_filename": str(out_file), "webpage_url": url}

        def prepare_filename(self, entry):
            return str(out_file)

    fake_yt = types.SimpleNamespace(YoutubeDL=FakeYDL)
    monkeypatch.setitem(sys.modules, "yt_dlp", fake_yt)
    monkeypatch.setattr(dl, "is_direct_media_url", lambda url: (False, None))

    # Even with cookies_browser="chrome", anonymous succeeds first without touching cookies
    items = dl.download_from_url("https://x.com/user/status/999", str(tmp_path), cookies_browser="chrome")
    assert len(items) == 1
    assert seen_cookies == [None]


def test_download_retries_with_cookies_on_auth_failure(monkeypatch, tmp_path: Path):
    import sys
    import types
    import app.downloader as dl

    seen_cookies: list[object] = []
    out_file = tmp_path / "auth_clip.mp4"
    out_file.write_bytes(b"fake")

    class FakeYDL:
        def __init__(self, opts):
            self.cb = opts.get("cookiesfrombrowser")
            seen_cookies.append(self.cb)

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def extract_info(self, url, download=True):
            if not self.cb:
                raise RuntimeError("NSFW content requires log in")
            return {"title": "priv", "_filename": str(out_file), "webpage_url": url}

        def prepare_filename(self, entry):
            return str(out_file)

    fake_yt = types.SimpleNamespace(YoutubeDL=FakeYDL)
    monkeypatch.setitem(sys.modules, "yt_dlp", fake_yt)
    monkeypatch.setattr(dl, "is_direct_media_url", lambda url: (False, None))
    monkeypatch.setattr(dl, "_download_via_fxtwitter", lambda *a, **kw: [])

    items = dl.download_from_url("https://x.com/user/status/999", str(tmp_path), cookies_browser="firefox")
    assert len(items) == 1
    assert seen_cookies == [None, ("firefox",)]


def test_download_direct_gif_from_local_server(tmp_path: Path):
    gif_file = tmp_path / "source.gif"
    img1 = Image.new("RGB", (64, 48), (255, 0, 0))
    img2 = Image.new("RGB", (64, 48), (0, 255, 0))
    img1.save(gif_file, format="GIF", save_all=True, append_images=[img2], duration=100, loop=0)
    payload = gif_file.read_bytes()

    class _Handler(BaseHTTPRequestHandler):
        def log_message(self, format, *args):  # noqa: A002
            return

        def do_HEAD(self):  # noqa: N802
            self.send_response(200)
            self.send_header("Content-Type", "image/gif")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()

        def do_GET(self):  # noqa: N802
            self.send_response(200)
            self.send_header("Content-Type", "image/gif")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

    httpd = HTTPServer(("127.0.0.1", 0), _Handler)
    port = httpd.server_address[1]
    t = threading.Thread(target=httpd.serve_forever, daemon=True)
    t.start()
    try:
        dest_dir = tmp_path / "dl"
        items = download_from_url(f"http://127.0.0.1:{port}/clip.gif", str(dest_dir))
        assert len(items) == 1
        out = Path(items[0]["path"])
        assert out.is_file()
        assert out.suffix.lower() == ".gif"
        assert out.read_bytes() == payload
    finally:
        httpd.shutdown()
        httpd.server_close()
