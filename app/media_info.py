"""Media probing for videos, GIFs, WebP files, static images, and image sequences."""

from __future__ import annotations

import json
import os
import re
import struct
import subprocess
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Optional

from PIL import Image, ImageSequence

from app.paths import _subprocess_kwargs, get_ffmpeg_path, get_ffprobe_path

IMAGE_EXTENSIONS = {".png", ".jpg", ".jpeg", ".bmp", ".tif", ".tiff"}
ANIMATED_IMAGE_EXTENSIONS = {".gif", ".webp"}
VIDEO_EXTENSIONS = {
    ".mp4", ".webm", ".mov", ".mkv", ".avi", ".m4v",
    ".flv", ".wmv", ".mpeg", ".mpg", ".3gp", ".ts", ".ogv",
}

_DURATION_RE = re.compile(r"Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)")
_VIDEO_LINE_RE = re.compile(r"Stream\s+#\d+:\d+.*?Video:.*")
_DIM_RE = re.compile(r"\b(\d{2,5})x(\d{2,5})\b")
_FPS_RE = re.compile(r"(\d+(?:\.\d+)?)\s*(fps|tbr)\b")


@dataclass
class MediaInfo:
    path: str
    filename: str
    kind: str  # "video" | "gif" | "webp" | "image" | "sequence"
    width: int
    height: int
    fps: Optional[float]
    duration: Optional[float]
    frame_count: int
    file_size: int
    has_alpha: bool
    is_animated: bool
    format_name: str
    frames: Optional[list[dict]] = None

    def to_dict(self) -> dict:
        return asdict(self)


def is_image_ext(path: str) -> bool:
    return Path(path).suffix.lower() in (IMAGE_EXTENSIONS | ANIMATED_IMAGE_EXTENSIONS)


def is_video_ext(path: str) -> bool:
    return Path(path).suffix.lower() in VIDEO_EXTENSIONS


def _parse_ratio(ratio_str: str) -> Optional[float]:
    if not ratio_str or ratio_str in ("0/0", "N/A"):
        return None
    if "/" in ratio_str:
        num_s, den_s = ratio_str.split("/", 1)
        try:
            num, den = float(num_s), float(den_s)
            if den > 0:
                return round(num / den, 3)
        except ValueError:
            return None
    try:
        val = float(ratio_str)
        return round(val, 3) if val > 0 else None
    except ValueError:
        return None


def read_webp_frame_durations(path: str) -> list[int]:
    """Read per-frame durations (in ms) directly from WebP RIFF ANMF chunks."""
    durations: list[int] = []
    try:
        with open(path, "rb") as fh:
            header = fh.read(12)
            if len(header) < 12 or header[:4] != b"RIFF" or header[8:12] != b"WEBP":
                return []
            while True:
                chunk_hdr = fh.read(8)
                if len(chunk_hdr) < 8:
                    break
                chunk_id = chunk_hdr[:4]
                chunk_size = struct.unpack("<I", chunk_hdr[4:8])[0]
                if chunk_id == b"ANMF" and chunk_size >= 16:
                    anmf_hdr = fh.read(16)
                    if len(anmf_hdr) < 16:
                        break
                    dur_ms = int.from_bytes(anmf_hdr[12:15], "little")
                    durations.append(dur_ms if dur_ms > 0 else 100)
                    remaining = chunk_size - 16 + (chunk_size & 1)
                    if remaining > 0:
                        fh.seek(remaining, os.SEEK_CUR)
                else:
                    skip = chunk_size + (chunk_size & 1)
                    if skip > 0:
                        fh.seek(skip, os.SEEK_CUR)
    except Exception:
        return []
    return durations


def _probe_webp_fast(path: str) -> Optional[MediaInfo]:
    """Zero-decode RIFF WebP header probe: O(chunks) seek pass, never decompresses pixels."""
    try:
        file_size = os.path.getsize(path)
        filename = Path(path).name
        width = 0
        height = 0
        has_alpha = False
        is_animated = False
        durations_ms: list[int] = []

        with open(path, "rb") as fh:
            hdr = fh.read(12)
            if len(hdr) < 12 or hdr[:4] != b"RIFF" or hdr[8:12] != b"WEBP":
                return None
            while True:
                ch = fh.read(8)
                if len(ch) < 8:
                    break
                fourcc = ch[:4]
                chunk_size = struct.unpack("<I", ch[4:8])[0]
                if chunk_size > file_size:
                    return None
                if fourcc == b"VP8X" and chunk_size >= 10:
                    data = fh.read(10)
                    if len(data) < 10:
                        return None
                    flags = data[0]
                    if flags & 0x02:
                        is_animated = True
                    if flags & 0x10:
                        has_alpha = True
                    width = int.from_bytes(data[4:7], "little") + 1
                    height = int.from_bytes(data[7:10], "little") + 1
                    rem = chunk_size - 10 + (chunk_size & 1)
                    if rem > 0:
                        fh.seek(rem, os.SEEK_CUR)
                elif fourcc == b"ANIM":
                    is_animated = True
                    skip = chunk_size + (chunk_size & 1)
                    if skip > 0:
                        fh.seek(skip, os.SEEK_CUR)
                elif fourcc == b"ALPH":
                    has_alpha = True
                    skip = chunk_size + (chunk_size & 1)
                    if skip > 0:
                        fh.seek(skip, os.SEEK_CUR)
                elif fourcc == b"ANMF" and chunk_size >= 16:
                    is_animated = True
                    anmf_hdr = fh.read(16)
                    if len(anmf_hdr) < 16:
                        return None
                    dur = int.from_bytes(anmf_hdr[12:15], "little")
                    durations_ms.append(dur if dur > 0 else 100)
                    rem = chunk_size - 16 + (chunk_size & 1)
                    if rem > 0:
                        fh.seek(rem, os.SEEK_CUR)
                elif fourcc == b"VP8 " and chunk_size >= 10:
                    if width == 0 or height == 0:
                        vp8_hdr = fh.read(10)
                        if len(vp8_hdr) < 10:
                            return None
                        width = struct.unpack_from("<H", vp8_hdr, 6)[0] & 0x3FFF
                        height = struct.unpack_from("<H", vp8_hdr, 8)[0] & 0x3FFF
                        rem = chunk_size - 10 + (chunk_size & 1)
                        if rem > 0:
                            fh.seek(rem, os.SEEK_CUR)
                    else:
                        skip = chunk_size + (chunk_size & 1)
                        if skip > 0:
                            fh.seek(skip, os.SEEK_CUR)
                elif fourcc == b"VP8L" and chunk_size >= 5:
                    vp8l_hdr = fh.read(5)
                    if len(vp8l_hdr) < 5:
                        return None
                    b = struct.unpack_from("<I", vp8l_hdr, 1)[0]
                    if width == 0 or height == 0:
                        width = (b & 0x3FFF) + 1
                        height = ((b >> 14) & 0x3FFF) + 1
                    if vp8l_hdr[4] & 0x10:
                        has_alpha = True
                    rem = chunk_size - 5 + (chunk_size & 1)
                    if rem > 0:
                        fh.seek(rem, os.SEEK_CUR)
                else:
                    skip = chunk_size + (chunk_size & 1)
                    if skip > 0:
                        fh.seek(skip, os.SEEK_CUR)

        if width <= 0 or height <= 0:
            return None
        n_frames = len(durations_ms) if is_animated and durations_ms else 1
        animated = bool(is_animated and n_frames > 1)
        if animated:
            total_ms = sum(durations_ms)
            duration = round(total_ms / 1000.0, 3) if total_ms > 0 else None
            fps = round(n_frames / (total_ms / 1000.0), 2) if total_ms > 0 else None
        else:
            duration = None
            fps = None
        return MediaInfo(
            path=path,
            filename=filename,
            kind="webp",
            width=width,
            height=height,
            fps=fps,
            duration=duration,
            frame_count=n_frames,
            file_size=file_size,
            has_alpha=has_alpha,
            is_animated=animated,
            format_name="WEBP",
        )
    except Exception:
        return None


def _probe_gif_fast(path: str) -> Optional[MediaInfo]:
    """Zero-decode GIF87a/GIF89a header & block-skip probe: never runs LZW decompression."""
    try:
        file_size = os.path.getsize(path)
        filename = Path(path).name
        data = Path(path).read_bytes()
        n = len(data)
        if n < 13 or data[:6] not in (b"GIF87a", b"GIF89a"):
            return None
        width, height = struct.unpack_from("<HH", data, 6)
        if width <= 0 or height <= 0:
            return None
        packed = data[10]
        off = 13
        if packed & 0x80:
            off += 3 * (1 << ((packed & 0x07) + 1))

        durations_ms: list[int] = []
        pending_delay_ms = 100
        has_alpha = False
        frame_count = 0

        while off < n:
            block = data[off]
            off += 1
            if block == 0x3B:  # Trailer
                break
            if block == 0x21:  # Extension
                if off >= n:
                    return None
                label = data[off]
                off += 1
                if label == 0xF9:  # Graphic Control Extension
                    if off >= n:
                        return None
                    sz = data[off]
                    off += 1
                    if sz >= 4 and off + sz <= n:
                        gce_packed = data[off]
                        if gce_packed & 0x01:
                            has_alpha = True
                        delay_cs = struct.unpack_from("<H", data, off + 1)[0]
                        pending_delay_ms = delay_cs * 10 if delay_cs > 0 else 100
                    off += sz
                    # Skip block terminator(s)
                    while off < n:
                        sub_sz = data[off]
                        off += 1
                        if sub_sz == 0:
                            break
                        off += sub_sz
                else:
                    # Skip extension sub-blocks
                    while off < n:
                        sub_sz = data[off]
                        off += 1
                        if sub_sz == 0:
                            break
                        off += sub_sz
            elif block == 0x2C:  # Image Descriptor
                if off + 9 > n:
                    return None
                img_packed = data[off + 8]
                off += 9
                if img_packed & 0x80:
                    off += 3 * (1 << ((img_packed & 0x07) + 1))
                if off >= n:
                    return None
                off += 1  # LZW minimum code size
                while off < n:
                    sub_sz = data[off]
                    off += 1
                    if sub_sz == 0:
                        break
                    off += sub_sz
                frame_count += 1
                durations_ms.append(pending_delay_ms)
                pending_delay_ms = 100
            else:
                return None

        if frame_count <= 0:
            return None
        animated = frame_count > 1
        if animated:
            total_ms = sum(durations_ms)
            duration = round(total_ms / 1000.0, 3) if total_ms > 0 else None
            fps = round(frame_count / (total_ms / 1000.0), 2) if total_ms > 0 else None
        else:
            duration = None
            fps = None
        return MediaInfo(
            path=path,
            filename=filename,
            kind="gif",
            width=width,
            height=height,
            fps=fps,
            duration=duration,
            frame_count=frame_count,
            file_size=file_size,
            has_alpha=has_alpha,
            is_animated=animated,
            format_name="GIF",
        )
    except Exception:
        return None


def _probe_pillow(path: str) -> MediaInfo:
    file_size = os.path.getsize(path)
    filename = Path(path).name
    ext = Path(path).suffix.lower()

    if ext == ".webp":
        fast = _probe_webp_fast(path)
        if fast is not None:
            return fast
    elif ext == ".gif":
        fast = _probe_gif_fast(path)
        if fast is not None:
            return fast

    try:
        im_ctx = Image.open(path)
    except Exception as exc:
        raise ValueError(f"Unsupported or unreadable media file: {filename}") from exc

    with im_ctx as im:
        width, height = im.size
        fmt = (im.format or ext.lstrip(".") or "image").upper()
        n_frames = int(getattr(im, "n_frames", 1) or 1)
        is_animated = bool(getattr(im, "is_animated", False) or n_frames > 1)
        has_alpha = im.mode in ("RGBA", "LA", "PA") or ("transparency" in im.info)

        duration_ms = 0
        if is_animated:
            webp_durs = read_webp_frame_durations(path) if (fmt == "WEBP" or ext == ".webp") else []
            for idx, frame in enumerate(ImageSequence.Iterator(im)):
                if idx < len(webp_durs):
                    dur = webp_durs[idx]
                else:
                    dur = frame.info.get("duration", 100)
                    if not isinstance(dur, (int, float)) or dur <= 0:
                        dur = 100
                duration_ms += int(dur)
                if not has_alpha and (frame.mode in ("RGBA", "LA", "PA") or "transparency" in frame.info):
                    has_alpha = True
            duration = round(duration_ms / 1000.0, 3) if duration_ms > 0 else None
            fps = round(n_frames / (duration_ms / 1000.0), 2) if duration_ms > 0 else None
        else:
            duration = None
            fps = None

    if ext == ".gif" or fmt == "GIF":
        kind = "gif"
    elif ext == ".webp" or fmt == "WEBP":
        kind = "webp"
    else:
        kind = "image"

    return MediaInfo(
        path=path,
        filename=filename,
        kind=kind,
        width=width,
        height=height,
        fps=fps,
        duration=duration,
        frame_count=n_frames,
        file_size=file_size,
        has_alpha=has_alpha,
        is_animated=is_animated,
        format_name=fmt,
    )


def _probe_video_ffprobe(path: str, ffprobe: str) -> Optional[MediaInfo]:
    try:
        proc = subprocess.run(
            [
                ffprobe,
                "-v", "error",
                "-select_streams", "v:0",
                "-show_entries", "stream=width,height,r_frame_rate,avg_frame_rate,duration,nb_frames,pix_fmt",
                "-show_entries", "format=duration,format_name,size",
                "-of", "json",
                path,
            ],
            capture_output=True,
            text=True,
            timeout=15,
            **_subprocess_kwargs(),
        )
        if proc.returncode != 0:
            return None
        data = json.loads(proc.stdout or "{}")
        streams = data.get("streams") or []
        if not streams:
            return None
        st = streams[0]
        fmt_info = data.get("format") or {}
        width = int(st.get("width") or 0)
        height = int(st.get("height") or 0)
        if width <= 0 or height <= 0:
            return None
        fps = _parse_ratio(st.get("avg_frame_rate", "")) or _parse_ratio(st.get("r_frame_rate", ""))
        dur_raw = st.get("duration") or fmt_info.get("duration")
        duration = round(float(dur_raw), 3) if dur_raw not in (None, "N/A", "") else None
        nb_frames_raw = st.get("nb_frames")
        if nb_frames_raw and str(nb_frames_raw).isdigit():
            frame_count = int(nb_frames_raw)
        elif duration and fps:
            frame_count = max(1, round(duration * fps))
        else:
            frame_count = 1
        pix_fmt = str(st.get("pix_fmt") or "")
        has_alpha = any(tag in pix_fmt for tag in ("rgba", "bgra", "argb", "yuva", "ya"))
        fmt_name = str(fmt_info.get("format_name") or Path(path).suffix.lstrip(".")).upper()
        file_size = os.path.getsize(path)
        return MediaInfo(
            path=path,
            filename=Path(path).name,
            kind="video",
            width=width,
            height=height,
            fps=round(fps, 2) if fps else None,
            duration=duration,
            frame_count=frame_count,
            file_size=file_size,
            has_alpha=has_alpha,
            is_animated=True,
            format_name=fmt_name.split(",")[0],
        )
    except Exception:
        return None


def _probe_video_ffmpeg(path: str) -> MediaInfo:
    ffmpeg = get_ffmpeg_path()
    proc = subprocess.run(
        [ffmpeg, "-hide_banner", "-i", path],
        capture_output=True,
        text=True,
        timeout=20,
        **_subprocess_kwargs(),
    )
    stderr = proc.stderr or ""
    duration: Optional[float] = None
    dur_match = _DURATION_RE.search(stderr)
    if dur_match:
        hours, mins, secs = int(dur_match.group(1)), int(dur_match.group(2)), float(dur_match.group(3))
        duration = round(hours * 3600 + mins * 60 + secs, 3)

    width, height = 0, 0
    fps: Optional[float] = None
    has_alpha = False
    for line in stderr.splitlines():
        if _VIDEO_LINE_RE.search(line):
            dim_match = _DIM_RE.search(line)
            if dim_match:
                width, height = int(dim_match.group(1)), int(dim_match.group(2))
            fps_match = _FPS_RE.search(line)
            if fps_match:
                try:
                    fps = round(float(fps_match.group(1)), 2)
                except ValueError:
                    fps = None
            if any(tag in line.lower() for tag in ("rgba", "bgra", "argb", "yuva")):
                has_alpha = True
            if width > 0 and height > 0:
                break

    if width <= 0 or height <= 0:
        raise ValueError(f"Could not read video dimensions from '{Path(path).name}'.")

    frame_count = max(1, round(duration * fps)) if (duration and fps) else 1
    ext = Path(path).suffix.lstrip(".").upper() or "VIDEO"
    return MediaInfo(
        path=path,
        filename=Path(path).name,
        kind="video",
        width=width,
        height=height,
        fps=fps,
        duration=duration,
        frame_count=frame_count,
        file_size=os.path.getsize(path),
        has_alpha=has_alpha,
        is_animated=True,
        format_name=ext,
    )


def probe_media(path: str) -> MediaInfo:
    """Inspect a local image, GIF, WebP, or video file and return MediaInfo."""
    if not path or not os.path.isfile(path):
        raise FileNotFoundError(f"File not found: {path}")

    ext = Path(path).suffix.lower()
    if ext in (IMAGE_EXTENSIONS | ANIMATED_IMAGE_EXTENSIONS):
        return _probe_pillow(path)

    ffprobe = get_ffprobe_path()
    if ffprobe:
        info = _probe_video_ffprobe(path, ffprobe)
        if info is not None:
            return info

    try:
        return _probe_video_ffmpeg(path)
    except Exception:
        # Last resort: maybe it's an image with an unusual/missing extension
        try:
            return _probe_pillow(path)
        except Exception as exc:
            raise ValueError(f"Unsupported or unreadable media file: {Path(path).name}") from exc


def probe_sequence(paths: list[str], default_delay_ms: int = 100) -> MediaInfo:
    """Inspect a sequence of image files for multi-image animated WebP creation."""
    if not paths:
        raise ValueError("No image files provided for sequence.")

    frames: list[dict] = []
    max_w, max_h = 0, 0
    total_size = 0
    has_alpha = False

    for idx, path in enumerate(paths):
        if not os.path.isfile(path):
            raise FileNotFoundError(f"Frame file not found: {path}")
        total_size += os.path.getsize(path)
        with Image.open(path) as im:
            w, h = im.size
            max_w = max(max_w, w)
            max_h = max(max_h, h)
            if im.mode in ("RGBA", "LA", "PA") or "transparency" in im.info:
                has_alpha = True
        frames.append(
            {
                "index": idx,
                "path": path,
                "filename": Path(path).name,
                "width": w,
                "height": h,
                "delay_ms": int(default_delay_ms),
            }
        )

    total_duration = round((len(frames) * default_delay_ms) / 1000.0, 3)
    fps = round(1000.0 / default_delay_ms, 2) if default_delay_ms > 0 else None

    return MediaInfo(
        path=paths[0],
        filename=f"{len(frames)} images",
        kind="sequence",
        width=max_w,
        height=max_h,
        fps=fps,
        duration=total_duration,
        frame_count=len(frames),
        file_size=total_size,
        has_alpha=has_alpha,
        is_animated=len(frames) > 1,
        format_name="SEQ",
        frames=frames,
    )
