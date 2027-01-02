"""Localhost-only threaded HTTP server providing UI assets, REST API, and Range media streaming."""

from __future__ import annotations

import bisect
import io
import json
import mimetypes
import os
import re
import shutil
import subprocess
import tempfile
import threading
import time
import uuid
import webbrowser
from email import policy
from email.parser import BytesParser
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Optional
from urllib.parse import parse_qs, unquote, urlparse

from PIL import Image, ImageOps

from app import __version__
from app.clipboard import copy_file_to_clipboard
from app.converter import ConversionCancelled, ConvertOptions, ConvertResult, convert_to_webp
from app.downloader import download_from_url
from app.library import EMOTES_FOLDER, LibraryManager
from app.media_info import (
    IMAGE_EXTENSIONS,
    MediaInfo,
    is_image_ext,
    probe_media,
    probe_sequence,
)
from app.paths import (
    AppSettings,
    SessionWorkspace,
    ffmpeg_supports_libwebp,
    format_default_stem,
    get_ffmpeg_path,
    get_ui_dir,
    make_unique_save_path,
)
from app.updater import apply_update, check_for_updates, detect_github_repo, get_changelog_for_version

UI_DIR = get_ui_dir()

_RANGE_RE = re.compile(r"bytes=(\d*)-(\d*)")
_STATIC_MIME = {
    ".html": "text/html; charset=utf-8",
    ".css": "text/css; charset=utf-8",
    ".js": "application/javascript; charset=utf-8",
    ".svg": "image/svg+xml",
    ".png": "image/png",
    ".webp": "image/webp",
    ".ico": "image/x-icon",
}
_MEDIA_MIME = {
    ".mp4": "video/mp4",
    ".m4v": "video/mp4",
    ".webm": "video/webm",
    ".mov": "video/quicktime",
    ".mkv": "video/x-matroska",
    ".avi": "video/x-msvideo",
    ".gif": "image/gif",
    ".webp": "image/webp",
    ".png": "image/png",
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".bmp": "image/bmp",
}


class AppState:
    """Thread-safe application state owned by LocalMediaServer."""

    def __init__(
        self,
        workspace: Optional[SessionWorkspace] = None,
        settings: Optional[AppSettings] = None,
        desktop_mode: bool = False,
    ) -> None:
        self.lock = threading.RLock()
        self.workspace = workspace or SessionWorkspace()
        self.settings = settings or AppSettings.load()
        self.library = LibraryManager(lambda: Path(self.settings.library_dir))
        self.desktop_mode = desktop_mode
        self.clips: list[dict] = []  # [{"path", "title", "source_url"}]
        self.active_clip_index: int = 0
        self.source: Optional[MediaInfo] = None
        self.source_id: Optional[str] = None
        self.source_version: int = 0
        self.output: Optional[ConvertResult] = None
        self.output_version: int = 0
        self.editing_library_item: Optional[dict] = None
        self.emote_source: Optional[MediaInfo] = None
        self.emote_source_version: int = 0
        self.emote_output: Optional[ConvertResult] = None
        self.emote_output_version: int = 0
        self.jobs: dict[str, dict] = {}
        self._job_cancel_events: dict[str, threading.Event] = {}
        self.thumb_cache: dict[tuple[str, int], bytes] = {}
        self._anim_timeline_cache: dict[tuple[str, int, int], list[float]] = {}
        self._anim_frame_cache: dict[tuple[str, int, int, int, int], bytes] = {}
        self._anim_prewarm_inflight: set[tuple[str, int, int]] = set()
        self._filmstrip_cache: dict[tuple[str, int, int, int], bytes] = {}
        self._capabilities: Optional[dict] = None

    def prewarm_animated_source(self, path: str | Path, max_dim: int = 720) -> None:
        """Sequentially pre-decode an animated GIF/WebP source into RAM once for instant scrubbing."""
        p = Path(path)
        if not p.is_file():
            return
        try:
            stat = p.stat()
        except OSError:
            return
        tl_key = (str(p), stat.st_mtime_ns, stat.st_size)
        with self.lock:
            if tl_key in self._anim_prewarm_inflight or tl_key in self._anim_timeline_cache:
                return
            self._anim_prewarm_inflight.add(tl_key)

        def _worker() -> None:
            try:
                end_times: list[float] = []
                cached_frames: dict[tuple[str, int, int, int, int], bytes] = {}
                running = 0.0
                with Image.open(p) as im:
                    n_frames = max(1, int(getattr(im, "n_frames", 1) or 1))
                    max_cached = 160
                    if n_frames <= max_cached:
                        targets = set(range(n_frames))
                    else:
                        step = (n_frames - 1) / (max_cached - 1)
                        targets = {round(i * step) for i in range(max_cached)}
                        targets.add(0)
                        targets.add(n_frames - 1)
                    for idx in range(n_frames):
                        if n_frames > 1:
                            im.seek(idx)
                        raw_dur = im.info.get("duration", 100)
                        dur_ms = max(20, int(raw_dur) if raw_dur else 100)
                        running += dur_ms / 1000.0
                        end_times.append(running)
                        if idx not in targets:
                            continue
                        frame = im.convert("RGBA")
                        if max_dim > 0 and max(frame.size) > max_dim:
                            frame.thumbnail((max_dim, max_dim), Image.Resampling.BILINEAR)
                        buf = io.BytesIO()
                        frame.save(buf, format="WEBP", quality=72, method=0)
                        frame.close()
                        cached_frames[(str(p), stat.st_mtime_ns, stat.st_size, idx, max_dim)] = buf.getvalue()
                with self.lock:
                    if len(self._anim_timeline_cache) >= 8:
                        self._anim_timeline_cache.pop(next(iter(self._anim_timeline_cache)), None)
                    self._anim_timeline_cache[tl_key] = end_times or [0.1]
                    for fk, fb in cached_frames.items():
                        if len(self._anim_frame_cache) >= 220:
                            self._anim_frame_cache.pop(next(iter(self._anim_frame_cache)), None)
                        self._anim_frame_cache[fk] = fb
            except Exception:
                pass
            finally:
                with self.lock:
                    self._anim_prewarm_inflight.discard(tl_key)

        threading.Thread(target=_worker, daemon=True).start()

    def render_animated_frame_at_time(
        self,
        path: str | Path,
        t_sec: float,
        max_dim: int = 720,
        fast: bool = False,
    ) -> bytes:
        """Render the frame of an animated GIF/WebP (or image) at timestamp `t_sec` as WebP bytes."""
        p = Path(path)
        if not p.is_file():
            raise FileNotFoundError("Source file not found.")
        stat = p.stat()
        tl_key = (str(p), stat.st_mtime_ns, stat.st_size)

        with self.lock:
            end_times = self._anim_timeline_cache.get(tl_key)

        if end_times is None:
            computed: list[float] = []
            running = 0.0
            with Image.open(p) as im:
                n_frames = max(1, int(getattr(im, "n_frames", 1) or 1))
                for idx in range(n_frames):
                    if n_frames > 1:
                        im.seek(idx)
                    raw_dur = im.info.get("duration", 100)
                    dur_ms = max(20, int(raw_dur) if raw_dur else 100)
                    running += dur_ms / 1000.0
                    computed.append(running)
            end_times = computed or [0.1]
            with self.lock:
                if len(self._anim_timeline_cache) >= 8:
                    self._anim_timeline_cache.pop(next(iter(self._anim_timeline_cache)), None)
                self._anim_timeline_cache[tl_key] = end_times

        safe_t = max(0.0, float(t_sec))
        total_dur = end_times[-1] if end_times else 0.0
        if total_dur > 0 and safe_t >= total_dur:
            frame_idx = len(end_times) - 1
        else:
            frame_idx = min(len(end_times) - 1, bisect.bisect_right(end_times, safe_t))

        safe_max = max(0, int(max_dim or 0))
        frame_key = (str(p), stat.st_mtime_ns, stat.st_size, frame_idx, safe_max)
        with self.lock:
            cached = self._anim_frame_cache.get(frame_key)
            if cached is None and fast:
                # Try nearest pre-warmed frame within 3 frames for instant drag feedback
                best_k = None
                best_d = 4
                for k in self._anim_frame_cache:
                    if k[0] == str(p) and k[1] == stat.st_mtime_ns and k[2] == stat.st_size and k[4] == safe_max:
                        d = abs(k[3] - frame_idx)
                        if d < best_d:
                            best_d = d
                            best_k = k
                if best_k is not None:
                    cached = self._anim_frame_cache[best_k]
        if cached is not None:
            return cached

        with Image.open(p) as im:
            n_frames = max(1, int(getattr(im, "n_frames", 1) or 1))
            im.seek(max(0, min(frame_idx, n_frames - 1)))
            frame = im.copy().convert("RGBA")
        if safe_max > 0 and max(frame.size) > safe_max:
            resample = Image.Resampling.BILINEAR if fast else Image.Resampling.LANCZOS
            frame.thumbnail((safe_max, safe_max), resample)
        buf = io.BytesIO()
        frame.save(buf, format="WEBP", quality=72 if fast else 78, method=0 if fast else 1)
        frame.close()
        data = buf.getvalue()
        with self.lock:
            if len(self._anim_frame_cache) >= 220:
                self._anim_frame_cache.pop(next(iter(self._anim_frame_cache)), None)
            self._anim_frame_cache[frame_key] = data
        return data

    def render_filmstrip_sprite(
        self,
        path: str | Path,
        kind: str,
        duration: float,
        count: int = 12,
        tile_w: int = 128,
        tile_h: int = 72,
    ) -> bytes:
        """Build a single horizontal JPEG filmstrip sprite for any video or animated GIF/WebP."""
        p = Path(path)
        if not p.is_file():
            raise FileNotFoundError("Source file not found.")
        stat = p.stat()
        safe_count = max(2, min(16, int(count)))
        cache_key = (str(p), stat.st_mtime_ns, stat.st_size, safe_count)
        with self.lock:
            cached = self._filmstrip_cache.get(cache_key)
        if cached is not None:
            return cached

        data: bytes = b""
        if kind == "video":
            ffmpeg = get_ffmpeg_path()
            dur = max(0.25, float(duration or 1.0))
            fps_val = safe_count / dur
            with tempfile.NamedTemporaryFile(suffix=".jpg", delete=False) as tf:
                tmp_jpg = tf.name
            try:
                vf = (
                    f"fps={fps_val:.5f},"
                    f"scale={tile_w}:{tile_h}:force_original_aspect_ratio=increase,"
                    f"crop={tile_w}:{tile_h},"
                    f"tile={safe_count}x1"
                )
                cmd = [
                    ffmpeg, "-y",
                    "-threads", "0",
                    "-i", str(p),
                    "-vf", vf,
                    "-frames:v", "1",
                    "-q:v", "6",
                    tmp_jpg,
                ]
                kw: dict = {"stdout": subprocess.DEVNULL, "stderr": subprocess.DEVNULL, "timeout": 15}
                if os.name == "nt":
                    kw["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
                subprocess.run(cmd, check=True, **kw)
                if os.path.isfile(tmp_jpg) and os.path.getsize(tmp_jpg) > 100:
                    data = Path(tmp_jpg).read_bytes()
            except Exception:
                # Fallback: grab a single frame as a minimal 1-tile sprite
                with tempfile.NamedTemporaryFile(suffix=".jpg", delete=False) as tf2:
                    tmp2 = tf2.name
                try:
                    cmd2 = [
                        ffmpeg, "-y", "-i", str(p),
                        "-frames:v", "1",
                        "-vf", f"scale={tile_w}:{tile_h}:force_original_aspect_ratio=increase,crop={tile_w}:{tile_h}",
                        "-q:v", "6",
                        tmp2,
                    ]
                    kw2: dict = {"stdout": subprocess.DEVNULL, "stderr": subprocess.DEVNULL, "timeout": 10}
                    if os.name == "nt":
                        kw2["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
                    subprocess.run(cmd2, check=True, **kw2)
                    data = Path(tmp2).read_bytes()
                finally:
                    try:
                        os.unlink(tmp2)
                    except OSError:
                        pass
            finally:
                try:
                    os.unlink(tmp_jpg)
                except OSError:
                    pass
        else:
            with Image.open(p) as im:
                n_frames = max(1, int(getattr(im, "n_frames", 1) or 1))
                actual_count = min(safe_count, n_frames) if n_frames > 1 else 1
                if actual_count == 1:
                    indices = [0]
                else:
                    step = (n_frames - 1) / (actual_count - 1)
                    indices = [round(i * step) for i in range(actual_count)]
                sprite = Image.new("RGB", (tile_w * len(indices), tile_h), (16, 16, 20))
                for col, idx in enumerate(indices):
                    if n_frames > 1:
                        im.seek(max(0, min(idx, n_frames - 1)))
                    fr = im.copy().convert("RGB")
                    fitted = ImageOps.fit(fr, (tile_w, tile_h), method=Image.Resampling.BILINEAR)
                    fr.close()
                    sprite.paste(fitted, (col * tile_w, 0))
                    fitted.close()
                buf = io.BytesIO()
                sprite.save(buf, format="JPEG", quality=76, optimize=False)
                sprite.close()
                data = buf.getvalue()

        if not data:
            raise ValueError("Could not build filmstrip sprite.")
        with self.lock:
            if len(self._filmstrip_cache) >= 8:
                self._filmstrip_cache.pop(next(iter(self._filmstrip_cache)), None)
            self._filmstrip_cache[cache_key] = data
        return data

    def get_capabilities(self) -> dict:
        if self._capabilities is None:
            ffmpeg_ok = False
            libwebp_ok = False
            libwebp_encoder = ""
            try:
                get_ffmpeg_path()
                ffmpeg_ok = True
                libwebp_ok, libwebp_encoder = ffmpeg_supports_libwebp()
            except Exception:
                pass
            self._capabilities = {
                "ffmpeg": ffmpeg_ok,
                "libwebp": libwebp_ok,
                "libwebp_encoder": libwebp_encoder,
                "desktop_mode": self.desktop_mode,
            }
        return dict(self._capabilities)

    def _output_ext(self) -> str:
        with self.lock:
            if self.output and getattr(self.output, "output_format", "webp") == "gif":
                return ".gif"
            return ".webp"

    def _suggest_output_stem(self) -> str:
        with self.lock:
            if not self.source:
                raw_stem = "ezwebp"
            elif self.source.kind == "sequence":
                raw_stem = "animation"
            else:
                raw_stem = Path(self.source.filename).stem or "ezwebp"
            return format_default_stem(raw_stem, self.settings)

    def set_clips(self, clips: list[dict], active_index: int = 0) -> MediaInfo:
        if not clips:
            raise ValueError("No media items provided.")
        active_index = max(0, min(active_index, len(clips) - 1))
        info = probe_media(clips[active_index]["path"])
        with self.lock:
            self.clips = clips
            self.active_clip_index = active_index
            self.source = info
            self.source_id = uuid.uuid4().hex
            self.source_version += 1
            self.output = None
            self.output_version += 1
            self.editing_library_item = None
            self.thumb_cache.clear()
        if info.kind in ("gif", "webp") and info.is_animated:
            self.prewarm_animated_source(info.path)
        return info

    def select_clip(self, index: int) -> MediaInfo:
        with self.lock:
            if not self.clips:
                raise ValueError("No clips available.")
            if index < 0 or index >= len(self.clips):
                raise IndexError("Clip index out of range.")
            path = self.clips[index]["path"]
        info = probe_media(path)
        with self.lock:
            self.active_clip_index = index
            self.source = info
            self.source_id = uuid.uuid4().hex
            self.source_version += 1
            self.output = None
            self.output_version += 1
        return info

    def load_paths(self, paths: list[str], append: bool = False) -> MediaInfo:
        valid = [p for p in paths if p and os.path.isfile(p)]
        if not valid:
            raise ValueError("No valid files were selected.")

        # Appending frames to an existing sequence (or converting a single image into a sequence)
        if append:
            with self.lock:
                existing_paths: list[str] = []
                default_delay = 100
                if self.source and self.source.kind == "sequence" and self.source.frames:
                    existing_paths = [f["path"] for f in self.source.frames]
                    default_delay = int(self.source.frames[0].get("delay_ms") or 100)
                elif self.source and self.source.kind == "image":
                    existing_paths = [self.source.path]
            new_images = [p for p in valid if Path(p).suffix.lower() in IMAGE_EXTENSIONS]
            if existing_paths and new_images:
                seq = probe_sequence(existing_paths + new_images, default_delay_ms=default_delay)
                with self.lock:
                    self.clips = [{"path": seq.path, "title": seq.filename, "source_url": ""}]
                    self.active_clip_index = 0
                    self.source = seq
                    if not self.source_id:
                        self.source_id = uuid.uuid4().hex
                    self.source_version += 1
                    self.output = None
                    self.output_version += 1
                    self.editing_library_item = None
                return seq

        if len(valid) > 1 and all(is_image_ext(p) for p in valid):
            seq = probe_sequence(valid, default_delay_ms=100)
            with self.lock:
                self.clips = [{"path": seq.path, "title": seq.filename, "source_url": ""}]
                self.active_clip_index = 0
                self.source = seq
                self.source_id = uuid.uuid4().hex
                self.source_version += 1
                self.output = None
                self.output_version += 1
                self.editing_library_item = None
                self.thumb_cache.clear()
            return seq

        return self.set_clips(
            [{"path": valid[0], "title": Path(valid[0]).stem, "source_url": ""}],
            active_index=0,
        )

    def update_sequence(self, payload: dict) -> MediaInfo:
        with self.lock:
            if not self.source or self.source.kind != "sequence" or not self.source.frames:
                raise ValueError("No active image sequence.")
            frames = [dict(f) for f in self.source.frames]

        if "order" in payload and isinstance(payload["order"], list):
            order = [int(i) for i in payload["order"]]
            reordered = [frames[i] for i in order if 0 <= i < len(frames)]
            if reordered:
                frames = reordered

        if "remove_index" in payload and payload["remove_index"] is not None:
            rem = int(payload["remove_index"])
            if 0 <= rem < len(frames) and len(frames) > 1:
                frames.pop(rem)

        if "delay_ms" in payload and payload["delay_ms"] is not None:
            d = max(10, min(10000, int(round(float(payload["delay_ms"])))))
            for f in frames:
                f["delay_ms"] = d

        if "delays" in payload and isinstance(payload["delays"], list):
            for idx, d in enumerate(payload["delays"]):
                if idx < len(frames):
                    frames[idx]["delay_ms"] = max(10, min(10000, int(round(float(d)))))

        for idx, f in enumerate(frames):
            f["index"] = idx

        total_ms = sum(int(f.get("delay_ms") or 100) for f in frames)
        duration = round(total_ms / 1000.0, 3) if total_ms > 0 else None
        fps = round(len(frames) / (total_ms / 1000.0), 2) if total_ms > 0 else None
        max_w = max(int(f["width"]) for f in frames)
        max_h = max(int(f["height"]) for f in frames)
        total_size = sum(os.path.getsize(f["path"]) for f in frames if os.path.isfile(f["path"]))

        updated = MediaInfo(
            path=frames[0]["path"],
            filename=f"{len(frames)} images",
            kind="sequence",
            width=max_w,
            height=max_h,
            fps=fps,
            duration=duration,
            frame_count=len(frames),
            file_size=total_size,
            has_alpha=self.source.has_alpha,
            is_animated=len(frames) > 1,
            format_name="SEQ",
            frames=frames,
        )
        with self.lock:
            self.source = updated
            self.source_version += 1
            self.thumb_cache.clear()
        return updated

    def create_job(self, kind: str) -> str:
        job_id = uuid.uuid4().hex[:12]
        with self.lock:
            self.jobs[job_id] = {
                "job_id": job_id,
                "kind": kind,
                "status": "running",
                "progress": 0.0,
                "message": "Starting...",
                "result": None,
                "error": None,
                "created_at": time.time(),
            }
            self._job_cancel_events[job_id] = threading.Event()
        return job_id

    def get_cancel_event(self, job_id: str) -> Optional[threading.Event]:
        with self.lock:
            return self._job_cancel_events.get(job_id)

    def cancel_job(self, job_id: str) -> bool:
        with self.lock:
            ev = self._job_cancel_events.get(job_id)
            job = self.jobs.get(job_id)
            if ev is None or job is None:
                return False
            if job.get("status") != "running":
                return False
            ev.set()
            job["status"] = "cancelled"
            job["message"] = "Cancelled"
            return True

    def update_job(self, job_id: str, **kwargs) -> None:
        with self.lock:
            job = self.jobs.get(job_id)
            if job is not None:
                job.update(kwargs)

    def get_job(self, job_id: str) -> Optional[dict]:
        with self.lock:
            job = self.jobs.get(job_id)
            return dict(job) if job is not None else None

    def get_thumbnail(self, index: int) -> Optional[bytes]:
        with self.lock:
            if not self.source or self.source.kind != "sequence" or not self.source.frames:
                return None
            if index < 0 or index >= len(self.source.frames):
                return None
            path = self.source.frames[index]["path"]
            cache_key = (path, self.source_version)
            cached = self.thumb_cache.get(cache_key)
            if cached is not None:
                return cached

        if not os.path.isfile(path):
            return None
        with Image.open(path) as im:
            thumb = im.convert("RGBA")
            thumb.thumbnail((160, 160), Image.Resampling.LANCZOS)
            buf = io.BytesIO()
            thumb.save(buf, format="WEBP", quality=75, method=2)
            data = buf.getvalue()
        with self.lock:
            self.thumb_cache[(path, self.source_version)] = data
        return data

    def quick_save_output(
        self,
        custom_name: Optional[str] = None,
        folder: Optional[str] = None,
        destination: Optional[str] = None,
    ) -> dict:
        with self.lock:
            if not self.output or not os.path.isfile(self.output.output_path):
                raise ValueError("No converted output available to save yet.")
            src_path = self.output.output_path
            ext = ".gif" if (getattr(self.output, "output_format", "webp") == "gif" or src_path.lower().endswith(".gif")) else ".webp"
            save_dir = self.settings.save_dir
            default_stem = self._suggest_output_stem()
            target = (destination or self.settings.default_save_target or "library").lower()
            target_folder = self.settings.default_library_folder if folder is None else str(folder)

        stem = (custom_name or "").strip()
        if stem.lower().endswith(".webp"):
            stem = stem[:-5].strip()
        elif stem.lower().endswith(".gif"):
            stem = stem[:-4].strip()
        if not stem:
            stem = default_stem

        if target == "library":
            saved = self.library.save_webp(src_path, stem, folder=target_folder)
            return {
                "saved_path": saved["saved_path"],
                "destination": "library",
                "folder": saved["item"]["folder"],
                "item": saved["item"],
            }

        if not os.path.isdir(save_dir):
            os.makedirs(save_dir, exist_ok=True)
        dest_path = make_unique_save_path(save_dir, stem, ext)
        shutil.copy2(src_path, dest_path)
        return {"saved_path": dest_path, "destination": "custom"}

    def save_source_to_library(self, custom_name: Optional[str] = None, folder: Optional[str] = None) -> dict:
        with self.lock:
            if not self.source or self.source.kind == "sequence" or not os.path.isfile(self.source.path):
                raise ValueError("Only WebP source files can be added directly to the Library.")
            src_path = self.source.path
            if not src_path.lower().endswith(".webp"):
                raise ValueError("Only WebP source files can be added directly to the Library.")
            default_stem = self._suggest_output_stem()
            target_folder = self.settings.default_library_folder if folder is None else str(folder)

        stem = (custom_name or "").strip()
        if stem.lower().endswith(".webp"):
            stem = stem[:-5].strip()
        elif stem.lower().endswith(".gif"):
            stem = stem[:-4].strip()
        if not stem:
            stem = default_stem

        saved = self.library.save_webp(src_path, stem, folder=target_folder)
        return {
            "saved_path": saved["saved_path"],
            "destination": "library",
            "folder": saved["item"]["folder"],
            "item": saved["item"],
        }

    def import_files_to_library(
        self,
        entries: list[str] | list[tuple[str, str]],
        folder: str = "",
    ) -> dict:
        """Copy existing WebP/GIF files straight into the Library."""
        added: list[dict] = []
        skipped = 0
        target_folder = str(folder or "").strip()
        for entry in entries:
            if isinstance(entry, tuple):
                file_path, orig_name = entry
            else:
                file_path = str(entry)
                orig_name = Path(file_path).name
            lower_name = orig_name.lower()
            if not (lower_name.endswith(".webp") or lower_name.endswith(".gif")) or not os.path.isfile(file_path):
                skipped += 1
                continue
            stem = Path(orig_name).stem.strip() or "imported"
            saved = self.library.save_webp(file_path, stem, folder=target_folder)
            added.append(saved["item"])
        if not added:
            raise ValueError("Only WebP and GIF files can be added directly to the Library.")
        return {
            "added": added,
            "count": len(added),
            "skipped": skipped,
            "folder": added[0]["folder"],
        }

    def open_library_item(self, rel_path: str) -> MediaInfo:
        """Open a saved Library WebP via a workspace copy so edits can safely replace it."""
        fp = self.library.resolve_item_path(rel_path)
        root = self.library.ensure_root()
        folder_name = "" if fp.parent == root else fp.parent.name
        norm_rel = f"{folder_name}/{fp.name}" if folder_name else fp.name
        dest_dir = self.workspace.new_download_subdir()
        copy_path = os.path.join(dest_dir, fp.name)
        shutil.copy2(str(fp), copy_path)
        info = probe_media(copy_path)
        with self.lock:
            self.clips = [{"path": copy_path, "title": fp.stem, "source_url": ""}]
            self.active_clip_index = 0
            self.source = info
            self.source_id = uuid.uuid4().hex
            self.source_version += 1
            self.output = None
            self.output_version += 1
            self.editing_library_item = {
                "rel_path": norm_rel,
                "name": fp.name,
                "stem": fp.stem,
                "folder": folder_name,
            }
            self.thumb_cache.clear()
        if info.kind in ("gif", "webp") and info.is_animated:
            self.prewarm_animated_source(info.path)
        return info

    def save_output_to_editing_item(self) -> dict:
        """Atomically overwrite the currently edited Library item with the latest output."""
        with self.lock:
            if not self.output or not os.path.isfile(self.output.output_path):
                raise ValueError("No converted output available to save yet.")
            if not self.editing_library_item:
                raise ValueError("Not currently editing a Library item.")
            rel_path = self.editing_library_item["rel_path"]
            src_path = self.output.output_path
        saved = self.library.replace_webp(rel_path, src_path)
        new_item = saved["item"]
        with self.lock:
            if self.editing_library_item:
                self.editing_library_item = {
                    "rel_path": new_item["rel_path"],
                    "name": new_item["name"],
                    "stem": new_item["stem"],
                    "folder": new_item["folder"],
                }
        return {
            "saved_path": saved["saved_path"],
            "destination": "library_replace",
            "folder": new_item["folder"],
            "item": new_item,
        }

    def copy_output_to(self, dest_path: str) -> str:
        with self.lock:
            if not self.output or not os.path.isfile(self.output.output_path):
                raise ValueError("No converted output available to save yet.")
            src_path = self.output.output_path
            ext = ".gif" if (getattr(self.output, "output_format", "webp") == "gif" or src_path.lower().endswith(".gif")) else ".webp"
        if not dest_path.lower().endswith(ext):
            if dest_path.lower().endswith((".webp", ".gif")):
                dest_path = str(Path(dest_path).with_suffix(ext))
            else:
                dest_path = dest_path + ext
        os.makedirs(Path(dest_path).parent, exist_ok=True)
        shutil.copy2(src_path, dest_path)
        return dest_path

    def save_source_to(self, dest_path: str) -> str:
        """Copy the original loaded source file (e.g. MP4, GIF, PNG) without converting."""
        with self.lock:
            if not self.source or self.source.kind == "sequence" or not os.path.isfile(self.source.path):
                raise ValueError("No single original source file is loaded.")
            src_path = self.source.path
            ext = Path(src_path).suffix.lower()
        if ext and not dest_path.lower().endswith(ext):
            dest_path = dest_path + ext
        parent = Path(dest_path).parent
        if parent and str(parent) not in ("", "."):
            os.makedirs(parent, exist_ok=True)
        shutil.copy2(src_path, dest_path)
        return dest_path

    def clear(self) -> None:
        with self.lock:
            self.clips = []
            self.active_clip_index = 0
            self.source = None
            self.source_id = None
            self.source_version += 1
            self.output = None
            self.output_version += 1
            self.editing_library_item = None
            self.thumb_cache.clear()

    def load_emote_path(self, path: str) -> MediaInfo:
        if not path or not os.path.isfile(path):
            raise ValueError("Selected file was not found.")
        info = probe_media(path)
        with self.lock:
            self.emote_source = info
            self.emote_source_version += 1
            self.emote_output = None
            self.emote_output_version += 1
        if info.kind in ("gif", "webp") and info.is_animated:
            self.prewarm_animated_source(info.path)
        return info

    def load_emote_from_library(self, rel_path: str) -> MediaInfo:
        fp = self.library.resolve_item_path(rel_path)
        dest_dir = self.workspace.new_download_subdir()
        copy_path = os.path.join(dest_dir, fp.name)
        shutil.copy2(str(fp), copy_path)
        return self.load_emote_path(copy_path)

    def load_emote_from_converter(self, use_output: bool = False) -> MediaInfo:
        with self.lock:
            if use_output and self.output and os.path.isfile(self.output.output_path):
                src_path = self.output.output_path
                ext = Path(src_path).suffix.lower() or ".webp"
                base_stem = self._suggest_output_stem() if not self.source else (Path(self.source.filename).stem or "clip")
                dest_name = f"{base_stem}{ext}"
            elif self.source and self.source.kind != "sequence" and os.path.isfile(self.source.path):
                src_path = self.source.path
                dest_name = Path(self.source.filename or src_path).name
            else:
                raise ValueError("No single clip or output is loaded in Converter.")
        dest_dir = self.workspace.new_download_subdir()
        copy_path = os.path.join(dest_dir, dest_name)
        shutil.copy2(src_path, copy_path)
        return self.load_emote_path(copy_path)

    def clear_emote(self) -> None:
        with self.lock:
            self.emote_source = None
            self.emote_source_version += 1
            self.emote_output = None
            self.emote_output_version += 1

    def copy_emote_output_to(self, dest_path: str) -> str:
        with self.lock:
            if not self.emote_output or not os.path.isfile(self.emote_output.output_path):
                raise ValueError("No emote generated yet.")
            src_path = self.emote_output.output_path
            ext = ".gif" if (getattr(self.emote_output, "output_format", "webp") == "gif" or src_path.lower().endswith(".gif")) else ".webp"
        if not dest_path.lower().endswith(ext):
            if dest_path.lower().endswith((".webp", ".gif")):
                dest_path = str(Path(dest_path).with_suffix(ext))
            else:
                dest_path = dest_path + ext
        os.makedirs(Path(dest_path).parent, exist_ok=True)
        shutil.copy2(src_path, dest_path)
        return dest_path

    def save_emote_to_library(self, custom_name: Optional[str] = None, folder: str = "") -> dict:
        with self.lock:
            if not self.emote_output or not os.path.isfile(self.emote_output.output_path):
                raise ValueError("No emote generated yet.")
            src_path = self.emote_output.output_path
            default_stem = Path(self.emote_source.filename).stem if self.emote_source else "emote"
        stem = (custom_name or "").strip()
        if stem.lower().endswith(".webp"):
            stem = stem[:-5].strip()
        elif stem.lower().endswith(".gif"):
            stem = stem[:-4].strip()
        if not stem:
            stem = f"{default_stem}_emote"
        saved = self.library.save_webp(src_path, stem, folder=folder)
        return {
            "saved_path": saved["saved_path"],
            "destination": "library",
            "folder": saved["item"]["folder"],
            "item": saved["item"],
        }

    def emote_to_dict(self) -> dict:
        with self.lock:
            src = self.emote_source
            out = self.emote_output
            src_ver = self.emote_source_version
            out_ver = self.emote_output_version
            suggested = (Path(src.filename).stem if src else "emote") or "emote"
            out_ext = ".gif" if (out and getattr(out, "output_format", "webp") == "gif") else ".webp"
            return {
                "source": src.to_dict() if src else None,
                "source_url": f"/media/emote/source?v={src_ver}" if src else None,
                "source_version": src_ver,
                "output": out.to_dict() if out else None,
                "output_url": f"/media/emote/output?v={out_ver}" if out else None,
                "output_version": out_ver,
                "suggested_name": f"{suggested}_emote{out_ext}",
            }

    def to_dict(self) -> dict:
        with self.lock:
            clips_summary = [
                {
                    "index": i,
                    "title": c.get("title") or Path(c["path"]).stem,
                    "filename": Path(c["path"]).name,
                    "source_url": c.get("source_url") or "",
                }
                for i, c in enumerate(self.clips)
            ]
            source_dict = self.source.to_dict() if self.source else None
            output_dict = self.output.to_dict() if self.output else None
            try:
                lib_summary = self.library.list_folders()
                lib_folders = [f["name"] for f in lib_summary["folders"]]
                lib_total = lib_summary["total_count"]
            except Exception:
                lib_folders = []
                lib_total = 0
            return {
                "version": __version__,
                "changelog": get_changelog_for_version(__version__),
                "github_repo": detect_github_repo(),
                "source": source_dict,
                "source_id": self.source_id,
                "source_version": self.source_version,
                "source_url": f"/media/source?v={self.source_version}" if source_dict else None,
                "clips": clips_summary,
                "active_clip_index": self.active_clip_index,
                "output": output_dict,
                "output_version": self.output_version,
                "output_url": f"/media/output?v={self.output_version}" if output_dict else None,
                "editing_library_item": dict(self.editing_library_item) if self.editing_library_item else None,
                "suggested_name": f"{self._suggest_output_stem()}{self._output_ext()}",
                "settings": self.settings.to_dict(),
                "library_folders": lib_folders,
                "library_total": lib_total,
                "capabilities": self.get_capabilities(),
            }


def _parse_multipart(content_type: str, body: bytes) -> list[tuple[str, bytes]]:
    """Parse multipart/form-data file uploads using stdlib email.parser (Python 3.12+ clean)."""
    raw_msg = f"Content-Type: {content_type}\r\nMIME-Version: 1.0\r\n\r\n".encode("latin-1") + body
    msg = BytesParser(policy=policy.default).parsebytes(raw_msg)
    files: list[tuple[str, bytes]] = []
    if msg.is_multipart():
        for part in msg.iter_parts():
            filename = part.get_filename()
            if filename:
                payload = part.get_payload(decode=True) or b""
                files.append((Path(filename).name, payload))
    return files


def _parse_multipart_with_fields(content_type: str, body: bytes) -> tuple[list[tuple[str, bytes]], dict[str, str]]:
    """Parse multipart/form-data file uploads and text form fields using stdlib email.parser."""
    raw_msg = f"Content-Type: {content_type}\r\nMIME-Version: 1.0\r\n\r\n".encode("latin-1") + body
    msg = BytesParser(policy=policy.default).parsebytes(raw_msg)
    files: list[tuple[str, bytes]] = []
    fields: dict[str, str] = {}
    if msg.is_multipart():
        for part in msg.iter_parts():
            filename = part.get_filename()
            name = part.get_param("name", header="content-disposition")
            if filename:
                payload = part.get_payload(decode=True) or b""
                files.append((Path(filename).name, payload))
            elif name:
                payload = part.get_payload(decode=True) or b""
                fields[str(name)] = payload.decode("utf-8", errors="replace").strip()
    return files, fields


def _make_handler(state: AppState):
    class WebPStudioHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        disable_nagle_algorithm = True

        def log_message(self, format: str, *args) -> None:  # noqa: A002
            # Silence default per-request stderr noise
            return

        def _send_json(self, data: dict, status: int = 200) -> None:
            raw = json.dumps(data).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(raw)

        def _send_error_json(self, message: str, status: int = 400) -> None:
            self._send_json({"error": message}, status=status)

        def _read_json_body(self) -> dict:
            length = int(self.headers.get("Content-Length") or 0)
            if length <= 0:
                return {}
            raw = self.rfile.read(length)
            return json.loads(raw.decode("utf-8"))

        def _serve_file_with_range(
            self, file_path: str, content_type: str, download_name: Optional[str] = None
        ) -> None:
            if not file_path or not os.path.isfile(file_path):
                self._send_error_json("Media not found.", 404)
                return

            file_size = os.path.getsize(file_path)
            range_header = self.headers.get("Range")
            start, end = 0, max(0, file_size - 1)
            status = HTTPStatus.OK

            if range_header and file_size > 0:
                match = _RANGE_RE.match(range_header.strip())
                if match:
                    s_raw, e_raw = match.group(1), match.group(2)
                    if s_raw == "" and e_raw != "":
                        suffix = int(e_raw)
                        start = max(0, file_size - suffix)
                        end = file_size - 1
                    else:
                        start = int(s_raw) if s_raw else 0
                        end = int(e_raw) if e_raw else file_size - 1
                    if start >= file_size or start > end:
                        self.send_response(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                        self.send_header("Content-Range", f"bytes */{file_size}")
                        self.send_header("Content-Length", "0")
                        self.end_headers()
                        return
                    end = min(end, file_size - 1)
                    status = HTTPStatus.PARTIAL_CONTENT

            length = (end - start + 1) if file_size > 0 else 0
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(length))
            self.send_header("Cache-Control", "no-store")
            if status == HTTPStatus.PARTIAL_CONTENT:
                self.send_header("Content-Range", f"bytes {start}-{end}/{file_size}")
            if download_name:
                safe_name = download_name.replace('"', "_")
                self.send_header("Content-Disposition", f'attachment; filename="{safe_name}"')
            self.end_headers()

            if self.command == "HEAD" or length == 0:
                return

            try:
                with open(file_path, "rb") as fh:
                    fh.seek(start)
                    remaining = length
                    while remaining > 0:
                        chunk = fh.read(min(65536, remaining))
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        remaining -= len(chunk)
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                pass

        def _serve_static(self, rel_path: str) -> None:
            if not rel_path or rel_path == "/":
                rel_path = "index.html"
            else:
                rel_path = rel_path.lstrip("/")
            candidate = (UI_DIR / rel_path).resolve()
            try:
                candidate.relative_to(UI_DIR.resolve())
            except ValueError:
                self._send_error_json("Forbidden", 403)
                return
            if not candidate.is_file():
                self._send_error_json("Not found", 404)
                return
            mime = _STATIC_MIME.get(candidate.suffix.lower()) or mimetypes.guess_type(str(candidate))[0] or "application/octet-stream"
            data = candidate.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", mime)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store, no-cache, must-revalidate")
            self.send_header("Pragma", "no-cache")
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(data)

        def do_HEAD(self) -> None:  # noqa: N802
            self.do_GET()

        def do_GET(self) -> None:  # noqa: N802
            parsed = urlparse(self.path)
            path = unquote(parsed.path)
            qs = parse_qs(parsed.query)

            if path == "/api/state":
                self._send_json(state.to_dict())
                return

            if path == "/api/emote/state":
                self._send_json(state.emote_to_dict())
                return

            if path == "/media/emote/source":
                with state.lock:
                    src = state.emote_source
                if not src or not os.path.isfile(src.path):
                    self._send_error_json("No emote source loaded.", 404)
                    return
                ext = Path(src.path).suffix.lower()
                ctype = _MEDIA_MIME.get(ext) or mimetypes.guess_type(src.path)[0] or "application/octet-stream"
                self._serve_file_with_range(src.path, ctype)
                return

            if path == "/media/emote/source-frame":
                with state.lock:
                    src = state.emote_source
                if not src or not os.path.isfile(src.path):
                    self._send_error_json("No emote source loaded.", 404)
                    return
                try:
                    t_sec = max(0.0, float(qs.get("t", ["0"])[0] or "0"))
                except ValueError:
                    t_sec = 0.0
                fast_mode = qs.get("fast", ["0"])[0] == "1"
                has_ver = bool((qs.get("v", [""])[0] or "").strip())
                try:
                    data = state.render_animated_frame_at_time(src.path, t_sec, max_dim=720, fast=fast_mode)
                except Exception as exc:
                    self._send_error_json(str(exc), 400)
                    return
                self.send_response(200)
                self.send_header("Content-Type", "image/webp")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "private, max-age=300" if has_ver else "no-store")
                self.end_headers()
                if self.command != "HEAD":
                    try:
                        self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                        pass
                return

            if path == "/media/emote/source-filmstrip":
                with state.lock:
                    src = state.emote_source
                if not src or not os.path.isfile(src.path):
                    self._send_error_json("No emote source loaded.", 404)
                    return
                try:
                    data = state.render_filmstrip_sprite(src.path, src.kind, src.duration or 1.0, count=12)
                except Exception as exc:
                    self._send_error_json(str(exc), 400)
                    return
                self.send_response(200)
                self.send_header("Content-Type", "image/jpeg")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                if self.command != "HEAD":
                    try:
                        self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                        pass
                return

            if path == "/media/emote/output":
                with state.lock:
                    out = state.emote_output
                    src = state.emote_source
                    ext = ".gif" if (out and getattr(out, "output_format", "webp") == "gif") else ".webp"
                    base_stem = (Path(src.filename).stem if src else "emote") or "emote"
                    suggested = f"{base_stem}_emote{ext}"
                if not out or not os.path.isfile(out.output_path):
                    self._send_error_json("No generated emote yet.", 404)
                    return
                dl = qs.get("download", ["0"])[0] == "1"
                custom_name = (qs.get("name", [""])[0] or "").strip()
                if dl and custom_name:
                    safe_stem = "".join(ch if ch not in '<>:"/\\|?*' else "_" for ch in custom_name).strip(" .")
                    if safe_stem.lower().endswith((".webp", ".gif")):
                        safe_stem = safe_stem.rsplit(".", 1)[0].strip(" .")
                    if safe_stem:
                        suggested = f"{safe_stem[:80]}{ext}"
                self._serve_file_with_range(
                    out.output_path,
                    "image/gif" if ext == ".gif" else "image/webp",
                    download_name=suggested if dl else None,
                )
                return

            if path == "/api/update/check":
                self._send_json(check_for_updates())
                return

            if path == "/api/library":
                folder = qs.get("folder", ["__all__"])[0]
                query = qs.get("q", [""])[0]
                sort = qs.get("sort", ["newest"])[0]
                include_emotes = qs.get("include_emotes", ["0"])[0] == "1"
                try:
                    meta = state.library.list_folders()
                    items = state.library.list_items(
                        folder=folder,
                        query=query,
                        sort=sort,
                        include_emotes=include_emotes,
                    )
                    self._send_json({**meta, "folder": folder, "items": items})
                except Exception as exc:
                    self._send_error_json(str(exc), 400)
                return

            if path == "/api/library/items/frames":
                rel_path = qs.get("rel_path", [""])[0]
                try:
                    data = state.library.inspect_item_frames(rel_path)
                    self._send_json(data)
                except FileNotFoundError:
                    self._send_error_json("Library item not found.", 404)
                except Exception as exc:
                    self._send_error_json(str(exc), 400)
                return

            if path.startswith("/media/library-frame/"):
                raw_idx = path.split("/media/library-frame/", 1)[1].strip("/")
                rel_path = qs.get("rel_path", [""])[0]
                thumb_mode = qs.get("thumb", ["0"])[0]
                if thumb_mode == "1":
                    max_dim = 180
                elif thumb_mode == "card":
                    max_dim = 420
                else:
                    max_dim = 720
                fast_mode = qs.get("fast", ["0"])[0] == "1"
                try:
                    idx = int(raw_idx)
                    data = state.library.render_item_frame(rel_path, idx, max_dim=max_dim, fast=fast_mode)
                except FileNotFoundError:
                    self._send_error_json("Library item not found.", 404)
                    return
                except Exception as exc:
                    self._send_error_json(str(exc), 400)
                    return
                self.send_response(200)
                self.send_header("Content-Type", "image/webp")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                if self.command != "HEAD":
                    try:
                        self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                        pass
                return

            if path.startswith("/media/library/"):
                rel_path = path.split("/media/library/", 1)[1]
                try:
                    file_path = state.library.resolve_item_path(rel_path)
                    # Read bytes and immediately close handle so Windows never locks files on rename/delete
                    data = file_path.read_bytes()
                except FileNotFoundError:
                    self._send_error_json("Library item not found.", 404)
                    return
                except ValueError as exc:
                    self._send_error_json(str(exc), 400)
                    return
                dl = qs.get("download", ["0"])[0] == "1"
                lib_mime = "image/gif" if file_path.suffix.lower() == ".gif" else "image/webp"
                self.send_response(200)
                self.send_header("Content-Type", lib_mime)
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                if dl:
                    safe_name = file_path.name.replace('"', "_")
                    self.send_header("Content-Disposition", f'attachment; filename="{safe_name}"')
                self.end_headers()
                if self.command != "HEAD":
                    try:
                        self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                        pass
                return

            if path.startswith("/api/job/"):
                job_id = path.split("/api/job/", 1)[1].strip("/")
                job = state.get_job(job_id)
                if job is None:
                    self._send_error_json("Job not found.", 404)
                else:
                    self._send_json(job)
                return

            if path == "/media/source":
                with state.lock:
                    src = state.source
                if not src:
                    self._send_error_json("No source loaded.", 404)
                    return
                ext = Path(src.path).suffix.lower()
                ctype = _MEDIA_MIME.get(ext) or mimetypes.guess_type(src.path)[0] or "application/octet-stream"
                dl = qs.get("download", ["0"])[0] == "1"
                dl_name: Optional[str] = None
                if dl:
                    raw_name = (qs.get("name", [""])[0] or src.filename or Path(src.path).name).strip()
                    safe_name = "".join(ch if ch not in '<>:"/\\|?*' else "_" for ch in raw_name).strip(" .")
                    if ext and not safe_name.lower().endswith(ext):
                        safe_stem = Path(safe_name).stem.strip(" .") if safe_name else Path(src.path).stem
                        safe_name = f"{(safe_stem or 'original')[:80]}{ext}"
                    dl_name = safe_name[:96] if safe_name else Path(src.path).name
                self._serve_file_with_range(src.path, ctype, download_name=dl_name)
                return

            if path == "/media/source-frame":
                with state.lock:
                    src = state.source
                if not src or not os.path.isfile(src.path):
                    self._send_error_json("No source loaded.", 404)
                    return
                try:
                    t_sec = max(0.0, float(qs.get("t", ["0"])[0] or "0"))
                except ValueError:
                    t_sec = 0.0
                fast_mode = qs.get("fast", ["0"])[0] == "1"
                has_ver = bool((qs.get("v", [""])[0] or "").strip())
                try:
                    data = state.render_animated_frame_at_time(src.path, t_sec, max_dim=720, fast=fast_mode)
                except Exception as exc:
                    self._send_error_json(str(exc), 400)
                    return
                self.send_response(200)
                self.send_header("Content-Type", "image/webp")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "private, max-age=300" if has_ver else "no-store")
                self.end_headers()
                if self.command != "HEAD":
                    try:
                        self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                        pass
                return

            if path == "/media/source-filmstrip":
                with state.lock:
                    src = state.source
                if not src or not os.path.isfile(src.path):
                    self._send_error_json("No source loaded.", 404)
                    return
                try:
                    data = state.render_filmstrip_sprite(src.path, src.kind, src.duration or 1.0, count=12)
                except Exception as exc:
                    self._send_error_json(str(exc), 400)
                    return
                self.send_response(200)
                self.send_header("Content-Type", "image/jpeg")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                if self.command != "HEAD":
                    try:
                        self.wfile.write(data)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                        pass
                return

            if path == "/media/output":
                with state.lock:
                    out = state.output
                    ext = ".gif" if (out and getattr(out, "output_format", "webp") == "gif") else ".webp"
                    suggested = f"{state._suggest_output_stem()}{ext}"
                if not out or not os.path.isfile(out.output_path):
                    self._send_error_json("No converted output yet.", 404)
                    return
                dl = qs.get("download", ["0"])[0] == "1"
                custom_name = (qs.get("name", [""])[0] or "").strip()
                if dl and custom_name:
                    safe_stem = "".join(ch if ch not in '<>:"/\\|?*' else "_" for ch in custom_name).strip(" .")
                    if safe_stem.lower().endswith(".webp"):
                        safe_stem = safe_stem[:-5].strip(" .")
                    elif safe_stem.lower().endswith(".gif"):
                        safe_stem = safe_stem[:-4].strip(" .")
                    if safe_stem:
                        suggested = f"{safe_stem[:80]}{ext}"
                self._serve_file_with_range(
                    out.output_path,
                    "image/gif" if ext == ".gif" else "image/webp",
                    download_name=suggested if dl else None,
                )
                return

            if path.startswith("/media/frame/"):
                raw_idx = path.split("/media/frame/", 1)[1].strip("/")
                try:
                    idx = int(raw_idx)
                except ValueError:
                    self._send_error_json("Invalid frame index.", 400)
                    return
                with state.lock:
                    src = state.source
                    frame_path = (
                        src.frames[idx]["path"]
                        if (src and src.kind == "sequence" and src.frames and 0 <= idx < len(src.frames))
                        else None
                    )
                if not frame_path or not os.path.isfile(frame_path):
                    self._send_error_json("Frame not found.", 404)
                    return
                ext = Path(frame_path).suffix.lower()
                ctype = _MEDIA_MIME.get(ext) or mimetypes.guess_type(frame_path)[0] or "application/octet-stream"
                self._serve_file_with_range(frame_path, ctype)
                return

            if path.startswith("/media/thumb/"):
                raw_idx = path.split("/media/thumb/", 1)[1].strip("/")
                try:
                    idx = int(raw_idx)
                except ValueError:
                    self._send_error_json("Invalid frame index.", 400)
                    return
                data = state.get_thumbnail(idx)
                if data is None:
                    self._send_error_json("Thumbnail not found.", 404)
                    return
                self.send_response(200)
                self.send_header("Content-Type", "image/webp")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(data)
                return

            self._serve_static(path)

        def do_POST(self) -> None:  # noqa: N802
            parsed = urlparse(self.path)
            path = unquote(parsed.path)
            qs = parse_qs(parsed.query)

            try:
                if path == "/api/download":
                    body = self._read_json_body()
                    url = str(body.get("url") or "").strip()
                    if not url:
                        self._send_error_json("Please paste a video or GIF URL.", 400)
                        return
                    cookies_browser = body.get("cookies_browser")
                    if cookies_browser is None:
                        with state.lock:
                            cookies_browser = state.settings.cookies_browser
                    job_id = state.create_job("download")

                    def _run_download() -> None:
                        try:
                            dest_dir = state.workspace.new_download_subdir()
                            items = download_from_url(
                                url,
                                dest_dir,
                                cookies_browser=str(cookies_browser or ""),
                                progress_cb=lambda pct, msg: state.update_job(
                                    job_id, progress=round(pct, 1), message=msg
                                ),
                            )
                            state.set_clips(items, active_index=0)
                            state.update_job(
                                job_id,
                                status="done",
                                progress=100.0,
                                message="Ready",
                                result=state.to_dict(),
                            )
                        except Exception as exc:
                            state.update_job(
                                job_id,
                                status="error",
                                progress=0.0,
                                message="Download failed",
                                error=str(exc),
                            )

                    threading.Thread(target=_run_download, daemon=True).start()
                    self._send_json({"job_id": job_id}, 202)
                    return

                if path == "/api/load-local":
                    body = self._read_json_body()
                    paths = body.get("paths") or []
                    append = bool(body.get("append", False))
                    if not isinstance(paths, list):
                        self._send_error_json("paths must be a list.", 400)
                        return
                    state.load_paths([str(p) for p in paths], append=append)
                    self._send_json(state.to_dict())
                    return

                if path == "/api/upload":
                    ctype = self.headers.get("Content-Type") or ""
                    length = int(self.headers.get("Content-Length") or 0)
                    if "multipart/form-data" not in ctype.lower() or length <= 0:
                        self._send_error_json("Expected multipart/form-data upload.", 400)
                        return
                    raw_body = self.rfile.read(length)
                    files = _parse_multipart(ctype, raw_body)
                    if not files:
                        self._send_error_json("No files received.", 400)
                        return
                    saved_paths: list[str] = []
                    for orig_name, content in files:
                        dest = state.workspace.safe_upload_path(orig_name)
                        with open(dest, "wb") as fh:
                            fh.write(content)
                        saved_paths.append(dest)
                    append = qs.get("append", ["0"])[0] == "1"
                    state.load_paths(saved_paths, append=append)
                    self._send_json(state.to_dict())
                    return

                if path == "/api/select-clip":
                    body = self._read_json_body()
                    idx = int(body.get("index", 0))
                    state.select_clip(idx)
                    self._send_json(state.to_dict())
                    return

                if path == "/api/sequence/update":
                    body = self._read_json_body()
                    state.update_sequence(body)
                    self._send_json(state.to_dict())
                    return

                if path == "/api/convert":
                    body = self._read_json_body()
                    with state.lock:
                        source = state.source
                        editing_item = dict(state.editing_library_item) if state.editing_library_item else None
                    if source is None:
                        self._send_error_json("Load a video, GIF, or image first.", 400)
                        return
                    apply_to_library = str(body.get("apply_to_library") or "").lower()
                    save_name = body.get("save_name")
                    save_folder = body.get("save_folder") if "save_folder" in body else None
                    opts = ConvertOptions.from_dict(body)
                    job_id = state.create_job("convert")
                    cancel_event = state.get_cancel_event(job_id)

                    def _run_convert() -> None:
                        try:
                            result = convert_to_webp(
                                source,
                                opts,
                                state.workspace,
                                progress_cb=lambda pct, msg: state.update_job(
                                    job_id, progress=round(pct, 1), message=msg
                                ),
                                cancel_event=cancel_event,
                            )
                            if cancel_event is not None and cancel_event.is_set():
                                raise ConversionCancelled("Conversion cancelled.")
                            with state.lock:
                                state.output = result
                                state.output_version += 1
                                auto_save = state.settings.auto_save_on_convert
                                current_edit = dict(state.editing_library_item) if state.editing_library_item else None
                            auto_saved = None
                            saved_edit = None
                            if current_edit:
                                if apply_to_library == "replace":
                                    saved_edit = state.save_output_to_editing_item()
                                elif apply_to_library == "copy":
                                    target_folder = (
                                        str(save_folder)
                                        if save_folder is not None
                                        else current_edit["folder"]
                                    )
                                    saved_edit = state.quick_save_output(
                                        custom_name=str(save_name) if save_name else f"{current_edit['stem']}_edited",
                                        folder=target_folder,
                                        destination="library",
                                    )
                            elif auto_save:
                                try:
                                    auto_saved = state.quick_save_output()
                                except Exception:
                                    auto_saved = None
                            payload = state.to_dict()
                            if auto_saved:
                                payload["last_auto_saved"] = auto_saved
                            if saved_edit:
                                payload["saved_edit"] = saved_edit
                            state.update_job(
                                job_id,
                                status="done",
                                progress=100.0,
                                message="Done",
                                result=payload,
                            )
                        except ConversionCancelled:
                            state.update_job(
                                job_id,
                                status="cancelled",
                                progress=0.0,
                                message="Cancelled",
                            )
                        except Exception as exc:
                            state.update_job(
                                job_id,
                                status="error",
                                progress=0.0,
                                message="Conversion failed",
                                error=str(exc),
                            )

                    threading.Thread(target=_run_convert, daemon=True).start()
                    self._send_json({"job_id": job_id}, 202)
                    return

                if path.startswith("/api/jobs/") and path.endswith("/cancel"):
                    job_id = path[len("/api/jobs/"):-len("/cancel")].strip("/")
                    cancelled = state.cancel_job(job_id)
                    self._send_json({"ok": True, "cancelled": cancelled})
                    return

                if path == "/api/settings":
                    body = self._read_json_body()
                    with state.lock:
                        state.settings.update(body)
                    self._send_json(state.to_dict())
                    return

                if path == "/api/output/copy":
                    with state.lock:
                        out = state.output
                    if not out or not os.path.isfile(out.output_path):
                        self._send_error_json("No converted WebP available to copy yet.", 400)
                        return
                    copy_file_to_clipboard(out.output_path)
                    self._send_json({"copied": True})
                    return

                if path == "/api/quick-save":
                    body = self._read_json_body()
                    custom_name = body.get("filename") if isinstance(body, dict) else None
                    folder = body.get("folder") if isinstance(body, dict) and "folder" in body else None
                    destination = body.get("destination") if isinstance(body, dict) else None
                    saved = state.quick_save_output(
                        custom_name=str(custom_name) if custom_name else None,
                        folder=str(folder) if folder is not None else None,
                        destination=str(destination) if destination else None,
                    )
                    self._send_json({**saved, "state": state.to_dict()})
                    return

                if path == "/api/source/save-library":
                    body = self._read_json_body()
                    custom_name = body.get("filename") if isinstance(body, dict) else None
                    folder = body.get("folder") if isinstance(body, dict) and "folder" in body else None
                    saved = state.save_source_to_library(
                        custom_name=str(custom_name) if custom_name else None,
                        folder=str(folder) if folder is not None else None,
                    )
                    self._send_json({**saved, "state": state.to_dict()})
                    return

                if path == "/api/library/import":
                    ctype = (self.headers.get("Content-Type") or "").lower()
                    if "multipart/form-data" in ctype:
                        length = int(self.headers.get("Content-Length") or 0)
                        if length <= 0:
                            self._send_error_json("No files received.", 400)
                            return
                        raw_body = self.rfile.read(length)
                        files, fields = _parse_multipart_with_fields(self.headers.get("Content-Type") or "", raw_body)
                        if not files:
                            self._send_error_json("No files received.", 400)
                            return
                        folder = fields.get("folder", "")
                        temp_entries: list[tuple[str, str]] = []
                        try:
                            for orig_name, content in files:
                                dest = state.workspace.safe_upload_path(orig_name)
                                with open(dest, "wb") as fh:
                                    fh.write(content)
                                temp_entries.append((dest, orig_name))
                            result = state.import_files_to_library(temp_entries, folder=folder)
                        finally:
                            for dest, _ in temp_entries:
                                try:
                                    if os.path.isfile(dest):
                                        os.remove(dest)
                                except OSError:
                                    pass
                        self._send_json({**result, "state": state.to_dict()})
                        return
                    body = self._read_json_body()
                    paths = body.get("paths") if isinstance(body, dict) else None
                    if not isinstance(paths, list) or not paths:
                        self._send_error_json("paths must be a non-empty list.", 400)
                        return
                    folder = str(body.get("folder") or "")
                    result = state.import_files_to_library([str(p) for p in paths], folder=folder)
                    self._send_json({**result, "state": state.to_dict()})
                    return

                if path == "/api/library/folders":
                    body = self._read_json_body()
                    created = state.library.create_folder(str(body.get("name") or ""))
                    self._send_json({"folder": created, "state": state.to_dict()}, 201)
                    return

                if path == "/api/library/folders/rename":
                    body = self._read_json_body()
                    old_name = str(body.get("old_name") or "")
                    new_name = str(body.get("new_name") or "")
                    renamed = state.library.rename_folder(old_name, new_name)
                    with state.lock:
                        if state.settings.default_library_folder == old_name:
                            state.settings.update({"default_library_folder": renamed["name"]})
                        if state.editing_library_item and state.editing_library_item["folder"] == old_name:
                            name = state.editing_library_item["name"]
                            state.editing_library_item["folder"] = renamed["name"]
                            state.editing_library_item["rel_path"] = f"{renamed['name']}/{name}"
                    self._send_json({"folder": renamed, "state": state.to_dict()})
                    return

                if path == "/api/library/folders/delete":
                    body = self._read_json_body()
                    name = str(body.get("name") or "")
                    keep_files = bool(body.get("keep_files", True))
                    res = state.library.delete_folder(name, keep_files=keep_files)
                    with state.lock:
                        if state.settings.default_library_folder == name:
                            state.settings.update({"default_library_folder": ""})
                        if state.editing_library_item and state.editing_library_item["folder"] == name:
                            if keep_files:
                                item_name = state.editing_library_item["name"]
                                state.editing_library_item["folder"] = ""
                                state.editing_library_item["rel_path"] = item_name
                            else:
                                state.editing_library_item = None
                    self._send_json({**res, "state": state.to_dict()})
                    return

                if path == "/api/library/items/rename":
                    body = self._read_json_body()
                    old_rel = str(body.get("rel_path") or "")
                    item = state.library.rename_item(
                        old_rel,
                        str(body.get("new_name") or ""),
                    )
                    with state.lock:
                        if state.editing_library_item and state.editing_library_item["rel_path"] == old_rel:
                            state.editing_library_item = {
                                "rel_path": item["rel_path"],
                                "name": item["name"],
                                "stem": item["stem"],
                                "folder": item["folder"],
                            }
                    self._send_json({"item": item, "state": state.to_dict()})
                    return

                if path == "/api/library/items/move-batch":
                    body = self._read_json_body()
                    rel_paths = body.get("rel_paths") or []
                    if not isinstance(rel_paths, list):
                        self._send_error_json("rel_paths must be a list.", 400)
                        return
                    rel_list = [str(p) for p in rel_paths]
                    res = state.library.move_items(
                        rel_paths=rel_list,
                        target_folder=str(body.get("target_folder") or ""),
                        create_if_missing=bool(body.get("create_if_missing", False)),
                    )
                    with state.lock:
                        if state.editing_library_item and state.editing_library_item["rel_path"] in rel_list:
                            ed_stem = state.editing_library_item["stem"]
                            match = next((it for it in res["items"] if it["stem"] == ed_stem), None)
                            if match:
                                state.editing_library_item = {
                                    "rel_path": match["rel_path"],
                                    "name": match["name"],
                                    "stem": match["stem"],
                                    "folder": match["folder"],
                                }
                    self._send_json({**res, "state": state.to_dict()})
                    return

                if path == "/api/library/items/delete-batch":
                    body = self._read_json_body()
                    rel_paths = body.get("rel_paths") or []
                    if not isinstance(rel_paths, list):
                        self._send_error_json("rel_paths must be a list.", 400)
                        return
                    rel_list = [str(p) for p in rel_paths]
                    res = state.library.delete_items(rel_list)
                    with state.lock:
                        if state.editing_library_item and state.editing_library_item["rel_path"] in rel_list:
                            state.editing_library_item = None
                    self._send_json({**res, "state": state.to_dict()})
                    return

                if path == "/api/library/items/move":
                    body = self._read_json_body()
                    old_rel = str(body.get("rel_path") or "")
                    item = state.library.move_item(
                        old_rel,
                        str(body.get("target_folder") or ""),
                    )
                    with state.lock:
                        if state.editing_library_item and state.editing_library_item["rel_path"] == old_rel:
                            state.editing_library_item = {
                                "rel_path": item["rel_path"],
                                "name": item["name"],
                                "stem": item["stem"],
                                "folder": item["folder"],
                            }
                    self._send_json({"item": item, "state": state.to_dict()})
                    return

                if path == "/api/library/items/favorite":
                    body = self._read_json_body()
                    res = state.library.toggle_favorite(str(body.get("rel_path") or ""))
                    self._send_json({**res, "state": state.to_dict()})
                    return

                if path == "/api/library/items/delete":
                    body = self._read_json_body()
                    rel = str(body.get("rel_path") or "")
                    state.library.delete_item(rel)
                    with state.lock:
                        if state.editing_library_item and state.editing_library_item["rel_path"] == rel:
                            state.editing_library_item = None
                    self._send_json({"deleted": True, "state": state.to_dict()})
                    return

                if path == "/api/library/items/copy":
                    body = self._read_json_body()
                    try:
                        fp = state.library.resolve_item_path(str(body.get("rel_path") or ""))
                    except FileNotFoundError as exc:
                        self._send_error_json(str(exc), 404)
                        return
                    copy_file_to_clipboard(str(fp))
                    self._send_json({"copied": True, "name": fp.name})
                    return

                if path == "/api/library/items/open":
                    body = self._read_json_body()
                    state.open_library_item(str(body.get("rel_path") or ""))
                    self._send_json(state.to_dict())
                    return

                if path == "/api/library/items/replace":
                    res = state.save_output_to_editing_item()
                    self._send_json({**res, "state": state.to_dict()})
                    return

                if path == "/api/library/items/trim":
                    body = self._read_json_body()
                    res = state.library.trim_item(
                        rel_path=str(body.get("rel_path") or ""),
                        start_frame=int(body.get("start_frame", 0)),
                        end_frame=int(body.get("end_frame", 0)),
                        replace=bool(body.get("replace", False)),
                        new_name=str(body["new_name"]) if body.get("new_name") else None,
                    )
                    self._send_json({**res, "state": state.to_dict()})
                    return

                if path == "/api/clear":
                    state.clear()
                    self._send_json(state.to_dict())
                    return

                if path == "/api/emote/upload":
                    ctype = self.headers.get("Content-Type") or ""
                    length = int(self.headers.get("Content-Length") or 0)
                    if "multipart/form-data" not in ctype.lower() or length <= 0:
                        self._send_error_json("Expected multipart/form-data upload.", 400)
                        return
                    raw_body = self.rfile.read(length)
                    files = _parse_multipart(ctype, raw_body)
                    if not files:
                        self._send_error_json("No file received.", 400)
                        return
                    orig_name, content = files[0]
                    dest = state.workspace.safe_upload_path(orig_name)
                    with open(dest, "wb") as fh:
                        fh.write(content)
                    state.load_emote_path(dest)
                    self._send_json(state.emote_to_dict())
                    return

                if path == "/api/emote/load-local":
                    body = self._read_json_body()
                    raw_path = body.get("path")
                    if not raw_path and isinstance(body.get("paths"), list) and body["paths"]:
                        raw_path = body["paths"][0]
                    state.load_emote_path(str(raw_path or ""))
                    self._send_json(state.emote_to_dict())
                    return

                if path == "/api/emote/from-library":
                    body = self._read_json_body()
                    state.load_emote_from_library(str(body.get("rel_path") or ""))
                    self._send_json(state.emote_to_dict())
                    return

                if path == "/api/emote/from-converter":
                    body = self._read_json_body()
                    state.load_emote_from_converter(use_output=bool(body.get("use_output", False)))
                    self._send_json(state.emote_to_dict())
                    return

                if path == "/api/emote/clear":
                    state.clear_emote()
                    self._send_json(state.emote_to_dict())
                    return

                if path == "/api/emote/generate":
                    body = self._read_json_body()
                    with state.lock:
                        source = state.emote_source
                    if source is None:
                        self._send_error_json("Load an image, GIF, WebP, or video first.", 400)
                        return
                    gen_payload = dict(body)
                    save_name = str(gen_payload.pop("save_name", "") or "").strip() or None
                    # Force exact emote dimensions — never shrink dimensions to hit file size
                    gen_payload["keep_aspect"] = False
                    gen_payload["auto_downscale"] = False
                    opts = ConvertOptions.from_dict(gen_payload)
                    job_id = state.create_job("emote")
                    cancel_event = state.get_cancel_event(job_id)

                    def _run_emote() -> None:
                        try:
                            result = convert_to_webp(
                                source,
                                opts,
                                state.workspace,
                                progress_cb=lambda pct, msg: state.update_job(
                                    job_id, progress=round(pct, 1), message=msg
                                ),
                                cancel_event=cancel_event,
                            )
                            if cancel_event is not None and cancel_event.is_set():
                                raise ConversionCancelled("Cancelled.")
                            with state.lock:
                                state.emote_output = result
                                state.emote_output_version += 1
                            auto_saved = None
                            try:
                                auto_saved = state.save_emote_to_library(
                                    custom_name=save_name,
                                    folder=EMOTES_FOLDER,
                                )
                            except Exception:
                                auto_saved = None
                            payload = state.emote_to_dict()
                            if auto_saved:
                                payload["auto_saved"] = auto_saved
                            payload["app_state"] = state.to_dict()
                            state.update_job(
                                job_id,
                                status="done",
                                progress=100.0,
                                message="Emote ready & saved to Emotes" if auto_saved else "Emote ready",
                                result=payload,
                            )
                        except ConversionCancelled:
                            state.update_job(job_id, status="cancelled", progress=0.0, message="Cancelled")
                        except Exception as exc:
                            state.update_job(
                                job_id,
                                status="error",
                                progress=0.0,
                                message="Emote generation failed",
                                error=str(exc),
                            )

                    threading.Thread(target=_run_emote, daemon=True).start()
                    self._send_json({"job_id": job_id}, 202)
                    return

                if path == "/api/emote/save-library":
                    body = self._read_json_body()
                    saved = state.save_emote_to_library(
                        custom_name=str(body.get("filename") or "") or None,
                        folder=str(body.get("folder") or EMOTES_FOLDER),
                    )
                    self._send_json({**saved, "state": state.to_dict(), "emote": state.emote_to_dict()})
                    return

                if path == "/api/emote/copy":
                    with state.lock:
                        out = state.emote_output
                    if not out or not os.path.isfile(out.output_path):
                        self._send_error_json("No emote generated yet.", 400)
                        return
                    copy_file_to_clipboard(out.output_path)
                    self._send_json({"copied": True})
                    return

                if path == "/api/update/apply":
                    job_id = state.create_job("update")

                    def _run_update() -> None:
                        try:
                            res = apply_update(
                                progress_cb=lambda pct, msg: state.update_job(
                                    job_id, progress=round(pct, 1), message=msg
                                )
                            )
                            state.update_job(
                                job_id,
                                status="done",
                                progress=100.0,
                                message=res["message"],
                                result=res,
                            )
                            if res.get("will_restart"):
                                timer = threading.Timer(1.5, lambda: os._exit(0))
                                timer.daemon = True
                                timer.start()
                        except Exception as exc:
                            state.update_job(
                                job_id,
                                status="error",
                                progress=0.0,
                                message="Update failed",
                                error=str(exc),
                            )

                    threading.Thread(target=_run_update, daemon=True).start()
                    self._send_json({"job_id": job_id}, 202)
                    return

                if path == "/api/open-external":
                    body = self._read_json_body()
                    url = str(body.get("url") or "").strip()
                    if not url.startswith("https://"):
                        self._send_error_json("Only HTTPS links can be opened externally.", 400)
                        return
                    webbrowser.open(url)
                    self._send_json({"opened": True})
                    return

                self._send_error_json("Not found", 404)
            except Exception as exc:
                self._send_error_json(str(exc), 400)

    return WebPStudioHandler


class LocalMediaServer:
    """Runs the local threaded HTTP server on 127.0.0.1."""

    def __init__(
        self,
        host: str = "127.0.0.1",
        port: int = 0,
        desktop_mode: bool = False,
        workspace: Optional[SessionWorkspace] = None,
        settings: Optional[AppSettings] = None,
    ) -> None:
        self.state = AppState(workspace=workspace, settings=settings, desktop_mode=desktop_mode)
        self.host = host
        self._httpd = ThreadingHTTPServer((host, port), _make_handler(self.state))
        self.port = self._httpd.server_address[1]
        self._thread: Optional[threading.Thread] = None

    @property
    def url(self) -> str:
        return f"http://{self.host}:{self.port}/"

    def start(self) -> str:
        if self._thread is None or not self._thread.is_alive():
            self._thread = threading.Thread(target=self._httpd.serve_forever, daemon=True)
            self._thread.start()
        return self.url

    def serve_forever(self) -> None:
        self._httpd.serve_forever()

    def stop(self) -> None:
        try:
            self._httpd.shutdown()
            self._httpd.server_close()
        except Exception:
            pass
