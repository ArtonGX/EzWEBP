"""Video, GIF, WebP, image, and image-sequence to optimized WebP converter."""

from __future__ import annotations

import concurrent.futures
import io
import os
import shutil
import struct
import subprocess
import threading
import time
import uuid
from dataclasses import asdict, dataclass, field, replace
from pathlib import Path
from typing import Callable, Optional

from PIL import Image, ImageOps

from app.media_info import MediaInfo, probe_media, read_webp_frame_durations
from app.paths import (
    SessionWorkspace,
    _subprocess_kwargs,
    ffmpeg_supports_libwebp,
    get_ffmpeg_path,
)

ProgressCallback = Callable[[float, str], None]

MIN_DIM = 16
MAX_DIM = 16383


class ConversionCancelled(Exception):
    """Raised when a conversion job is cancelled by the user."""


def _check_cancel(cancel_event: Optional[threading.Event]) -> None:
    if cancel_event is not None and cancel_event.is_set():
        raise ConversionCancelled("Conversion cancelled.")


def _run_ffmpeg_cancelable(
    cmd: list[str],
    cancel_event: Optional[threading.Event] = None,
    timeout: float = 300.0,
) -> tuple[int, str]:
    _check_cancel(cancel_event)
    proc = subprocess.Popen(
        cmd,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.PIPE,
        text=True,
        **_subprocess_kwargs(),
    )
    deadline = time.monotonic() + timeout
    try:
        while True:
            rc = proc.poll()
            if rc is not None:
                err = proc.stderr.read() if proc.stderr else ""
                return rc, err
            if cancel_event is not None and cancel_event.is_set():
                proc.terminate()
                try:
                    proc.wait(timeout=2.0)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=2.0)
                raise ConversionCancelled("Conversion cancelled.")
            if time.monotonic() > deadline:
                proc.kill()
                proc.wait(timeout=2.0)
                raise subprocess.TimeoutExpired(cmd, timeout)
            time.sleep(0.1)
    except BaseException:
        if proc.poll() is None:
            proc.kill()
        raise


@dataclass
class ConvertOptions:
    # Resizing
    width: Optional[int] = None
    height: Optional[int] = None
    keep_aspect: bool = True
    fit_mode: str = "contain"  # "contain" | "stretch" | "cover"

    # Cropping (in source pixel coordinates)
    crop_x: Optional[int] = None
    crop_y: Optional[int] = None
    crop_w: Optional[int] = None
    crop_h: Optional[int] = None

    # Optimization
    quality: int = 75
    effort: int = 4  # 0..6 (UI: Fast=2, Balanced=4, Max=6)
    lossless: bool = False
    fps: Optional[float] = None
    drop_every: int = 0  # 0=off, 2=drop every 2nd, 3=drop every 3rd
    target_kb: Optional[int] = None
    target_label: str = ""
    auto_downscale: bool = True

    # Timing & Playback
    start_time: Optional[float] = None
    end_time: Optional[float] = None
    speed: float = 1.0
    loop: int = 0
    reverse: bool = False
    boomerang: bool = False
    output_format: str = "webp"  # "webp" | "gif"
    max_frames: Optional[int] = None
    frame_delay_ms: int = 100
    frame_order: Optional[list[int]] = None
    frame_delays: Optional[list[int]] = None

    @classmethod
    def from_dict(cls, data: dict) -> "ConvertOptions":
        def _opt_int(val, minimum=None, maximum=None) -> Optional[int]:
            if val is None or val == "":
                return None
            n = int(round(float(val)))
            if minimum is not None:
                n = max(minimum, n)
            if maximum is not None:
                n = min(maximum, n)
            return n

        def _opt_float(val, minimum=None, maximum=None) -> Optional[float]:
            if val is None or val == "":
                return None
            f = float(val)
            if minimum is not None:
                f = max(minimum, f)
            if maximum is not None:
                f = min(maximum, f)
            return f

        fit_mode = str(data.get("fit_mode") or "contain").lower()
        if fit_mode not in ("contain", "stretch", "cover"):
            fit_mode = "contain"

        output_format = str(data.get("output_format") or "webp").lower()
        if output_format not in ("webp", "gif"):
            output_format = "webp"

        drop_every = _opt_int(data.get("drop_every"), 0, 10) or 0
        if drop_every == 1:
            drop_every = 0

        frame_order_raw = data.get("frame_order")
        frame_order = [int(x) for x in frame_order_raw] if isinstance(frame_order_raw, list) else None
        frame_delays_raw = data.get("frame_delays")
        frame_delays = (
            [max(10, int(round(float(x)))) for x in frame_delays_raw]
            if isinstance(frame_delays_raw, list)
            else None
        )

        return cls(
            width=_opt_int(data.get("width"), MIN_DIM, MAX_DIM),
            height=_opt_int(data.get("height"), MIN_DIM, MAX_DIM),
            keep_aspect=bool(data.get("keep_aspect", True)),
            fit_mode=fit_mode,
            crop_x=_opt_int(data.get("crop_x"), 0, MAX_DIM),
            crop_y=_opt_int(data.get("crop_y"), 0, MAX_DIM),
            crop_w=_opt_int(data.get("crop_w"), MIN_DIM, MAX_DIM),
            crop_h=_opt_int(data.get("crop_h"), MIN_DIM, MAX_DIM),
            quality=_opt_int(data.get("quality", 75), 1, 100) or 75,
            effort=_opt_int(data.get("effort", 4), 0, 6) if data.get("effort") is not None else 4,
            lossless=bool(data.get("lossless", False)),
            fps=_opt_float(data.get("fps"), 1.0, 60.0),
            drop_every=drop_every,
            target_kb=_opt_int(data.get("target_kb"), 10, 1024 * 1024),
            target_label=str(data.get("target_label") or "").strip()[:60],
            auto_downscale=bool(data.get("auto_downscale", True)),
            start_time=_opt_float(data.get("start_time"), 0.0),
            end_time=_opt_float(data.get("end_time"), 0.0),
            speed=_opt_float(data.get("speed", 1.0), 0.1, 8.0) or 1.0,
            loop=max(0, _opt_int(data.get("loop", 0), 0, 65535) or 0),
            reverse=bool(data.get("reverse", False)),
            boomerang=bool(data.get("boomerang", False)),
            output_format=output_format,
            max_frames=_opt_int(data.get("max_frames"), 2, 10000),
            frame_delay_ms=_opt_int(data.get("frame_delay_ms", 100), 10, 10000) or 100,
            frame_order=frame_order,
            frame_delays=frame_delays,
        )


@dataclass
class ConvertResult:
    output_path: str
    width: int
    height: int
    file_size: int
    original_size: int
    savings_pct: float
    duration: Optional[float]
    fps: Optional[float]
    frame_count: int
    final_quality: int
    used_scale_factor: float
    encoder_used: str
    warnings: list[str] = field(default_factory=list)
    output_format: str = "webp"

    def to_dict(self) -> dict:
        return asdict(self)


def _clamp_dim(val: int) -> int:
    return max(MIN_DIM, min(MAX_DIM, int(val)))


def normalize_crop(
    src_w: int,
    src_h: int,
    crop_x: Optional[int],
    crop_y: Optional[int],
    crop_w: Optional[int],
    crop_h: Optional[int],
) -> Optional[tuple[int, int, int, int]]:
    """Return clamped (x, y, w, h) crop rectangle, or None for full frame / no crop."""
    if src_w <= 0 or src_h <= 0:
        return None
    if crop_w is None or crop_h is None:
        return None

    min_w = min(MIN_DIM, src_w)
    min_h = min(MIN_DIM, src_h)

    x = max(0, min(src_w - 1, int(crop_x or 0)))
    y = max(0, min(src_h - 1, int(crop_y or 0)))
    w = max(min_w, min(src_w, int(crop_w)))
    h = max(min_h, min(src_h, int(crop_h)))

    if x + w > src_w:
        x = max(0, src_w - w)
    if y + h > src_h:
        y = max(0, src_h - h)

    if x == 0 and y == 0 and w == src_w and h == src_h:
        return None
    return (x, y, w, h)


def compute_target_dimensions(
    src_w: int,
    src_h: int,
    req_w: Optional[int],
    req_h: Optional[int],
    keep_aspect: bool = True,
) -> tuple[int, int]:
    """Compute target (width, height) clamped to WebP limits (16..16383)."""
    if src_w <= 0 or src_h <= 0:
        return (MIN_DIM, MIN_DIM)

    if req_w is None and req_h is None:
        return (_clamp_dim(src_w), _clamp_dim(src_h))

    if not keep_aspect:
        w = _clamp_dim(req_w if req_w is not None else src_w)
        h = _clamp_dim(req_h if req_h is not None else src_h)
        return (w, h)

    aspect = src_w / src_h
    if req_w is not None and req_h is not None:
        # Fit inside the requested bounding box preserving aspect ratio
        scale = min(req_w / src_w, req_h / src_h)
        w = _clamp_dim(round(src_w * scale))
        h = _clamp_dim(round(src_h * scale))
        return (w, h)
    if req_w is not None:
        w = _clamp_dim(req_w)
        h = _clamp_dim(round(w / aspect))
        return (w, h)
    assert req_h is not None
    h = _clamp_dim(req_h)
    w = _clamp_dim(round(h * aspect))
    return (w, h)


def _fit_frame(img: Image.Image, target_w: int, target_h: int, fit_mode: str) -> Image.Image:
    """Resize/crop/pad an RGBA frame to `(target_w, target_h)`."""
    if img.mode != "RGBA":
        img = img.convert("RGBA")
    if img.size == (target_w, target_h):
        return img
    if fit_mode == "stretch":
        return img.resize((target_w, target_h), Image.Resampling.LANCZOS)
    if fit_mode == "cover":
        return ImageOps.fit(img, (target_w, target_h), method=Image.Resampling.LANCZOS)
    # "contain": preserve aspect ratio and pad with transparency
    contained = ImageOps.contain(img, (target_w, target_h), method=Image.Resampling.LANCZOS)
    if contained.size == (target_w, target_h):
        return contained
    canvas = Image.new("RGBA", (target_w, target_h), (0, 0, 0, 0))
    offset_x = (target_w - contained.width) // 2
    offset_y = (target_h - contained.height) // 2
    canvas.paste(contained, (offset_x, offset_y), contained)
    return canvas


def _apply_drop_every(
    frames: list[Image.Image], durations: list[int], drop_every: int
) -> tuple[list[Image.Image], list[int]]:
    """Drop every Nth frame while adding its duration to the preceding kept frame."""
    if drop_every < 2 or len(frames) <= 1:
        return frames, durations
    kept_frames: list[Image.Image] = []
    kept_durations: list[int] = []
    for idx, (frame, dur) in enumerate(zip(frames, durations)):
        if idx > 0 and ((idx + 1) % drop_every == 0):
            kept_durations[-1] += dur
        else:
            kept_frames.append(frame)
            kept_durations.append(dur)
    return kept_frames, kept_durations


def _apply_fps_cap(
    frames: list[Image.Image], durations: list[int], target_fps: Optional[float]
) -> tuple[list[Image.Image], list[int]]:
    """Thin out frames to roughly match target_fps while preserving total duration."""
    if not target_fps or target_fps <= 0 or len(frames) <= 1:
        return frames, durations
    min_frame_ms = 1000.0 / target_fps
    kept_frames: list[Image.Image] = [frames[0]]
    kept_durations: list[int] = [durations[0]]
    accum_since_keep = float(durations[0])

    for frame, dur in zip(frames[1:], durations[1:]):
        if accum_since_keep + 0.5 < min_frame_ms:
            kept_durations[-1] += dur
            accum_since_keep += dur
        else:
            kept_frames.append(frame)
            kept_durations.append(dur)
            accum_since_keep = float(dur)

    if len(kept_frames) < 1:
        return [frames[0]], [sum(durations)]
    return kept_frames, kept_durations


def _apply_boomerang(
    frames: list[Image.Image], durations: list[int]
) -> tuple[list[Image.Image], list[int]]:
    """Append reversed interior frames so playback loops smoothly forward then back."""
    if len(frames) <= 2:
        return frames, durations
    rev_frames = [f.copy() for f in frames[-2:0:-1]]
    rev_durations = list(durations[-2:0:-1])
    return frames + rev_frames, durations + rev_durations


def _apply_max_frames(
    frames: list[Image.Image], durations: list[int], max_frames: Optional[int]
) -> tuple[list[Image.Image], list[int]]:
    """Evenly downsample frames to <= max_frames while preserving total playback duration."""
    if not max_frames or max_frames < 2 or len(frames) <= max_frames:
        return frames, durations
    n = len(frames)
    keep_indices = {round(i * (n - 1) / (max_frames - 1)) for i in range(max_frames)}
    kept_frames: list[Image.Image] = []
    kept_durations: list[int] = []
    for idx, (frame, dur) in enumerate(zip(frames, durations)):
        if idx in keep_indices or not kept_frames:
            kept_frames.append(frame)
            kept_durations.append(dur)
        else:
            kept_durations[-1] += dur
            frame.close()
    return kept_frames, kept_durations


def _ffmpeg_scale_filter(
    in_w: int,
    in_h: int,
    target_w: int,
    target_h: int,
    keep_aspect: bool,
    fit_mode: str,
) -> Optional[str]:
    """Return FFmpeg scale/crop/pad filter honoring stretch/contain/cover with setsar=1."""
    if target_w == in_w and target_h == in_h:
        return None
    if not keep_aspect and fit_mode == "cover":
        return (
            f"scale={target_w}:{target_h}:force_original_aspect_ratio=increase:flags=lanczos,"
            f"crop={target_w}:{target_h},setsar=1"
        )
    if not keep_aspect and fit_mode == "contain":
        return (
            f"scale={target_w}:{target_h}:force_original_aspect_ratio=decrease:flags=lanczos,"
            f"pad={target_w}:{target_h}:(ow-iw)/2:(oh-ih)/2:color=0x00000000,setsar=1"
        )
    return f"scale={target_w}:{target_h}:flags=lanczos,setsar=1"


def _effective_video_fps_for_max_frames(
    source: MediaInfo,
    opts: ConvertOptions,
    trim_dur: Optional[float],
    use_boomerang: bool,
) -> Optional[float]:
    base_fps = float(opts.fps) if opts.fps else None
    if not opts.max_frames:
        return base_fps
    eff_dur = trim_dur if trim_dur is not None else source.duration
    if not eff_dur or eff_dur <= 0:
        return base_fps
    cur_fps = float(opts.fps or source.fps or 15.0)
    est_frames = eff_dur * cur_fps * (2.0 if use_boomerang else 1.0)
    if est_frames > opts.max_frames:
        budget = opts.max_frames * (0.48 if use_boomerang else 0.96)
        capped = max(1.0, min(60.0, budget / eff_dur))
        return capped if base_fps is None else min(base_fps, capped)
    return base_fps


def _quality_to_gif_colors(quality: int) -> int:
    if quality >= 85:
        return 256
    if quality >= 65:
        return 192
    if quality >= 45:
        return 128
    if quality >= 25:
        return 64
    return 32


def _write_u24le(value: int) -> bytes:
    return bytes((value & 0xFF, (value >> 8) & 0xFF, (value >> 16) & 0xFF))


def _write_riff_chunk(fourcc: bytes, payload: bytes) -> bytes:
    pad = b"\x00" if (len(payload) & 1) else b""
    return fourcc + struct.pack("<I", len(payload)) + payload + pad


def _extract_webp_frame_chunks(blob: bytes) -> tuple[Optional[memoryview], bytes, memoryview, bool]:
    """Return (alph_view_or_None, bitstream_fourcc, bitstream_view, has_alpha) without payload copies."""
    if len(blob) < 12 or blob[:4] != b"RIFF" or blob[8:12] != b"WEBP":
        raise ValueError("Invalid single-frame WebP blob")
    mv = memoryview(blob)
    alph: Optional[memoryview] = None
    bs_cc: Optional[bytes] = None
    bs_data: Optional[memoryview] = None
    vp8x_alpha = False
    off = 12
    n = len(blob)
    while off + 8 <= n:
        fourcc = blob[off:off + 4]
        sz = struct.unpack_from("<I", blob, off + 4)[0]
        start = off + 8
        end = min(n, start + sz)
        if fourcc == b"VP8X" and (end - start) >= 1:
            vp8x_alpha = bool(blob[start] & 0x10)
        elif fourcc == b"ALPH":
            alph = mv[start:end]
        elif fourcc in (b"VP8 ", b"VP8L"):
            bs_cc = fourcc
            bs_data = mv[start:end]
        off = start + sz + (sz & 1)
    if bs_cc is None or bs_data is None:
        raise ValueError("WebP blob missing VP8/VP8L bitstream")
    vp8l_alpha = bs_cc == b"VP8L" and len(bs_data) >= 5 and bool(bs_data[4] & 0x10)
    return alph, bs_cc, bs_data, bool(alph is not None or vp8x_alpha or vp8l_alpha)


def _write_riff_chunk_into(dst: bytearray, fourcc: bytes, payload) -> None:
    plen = len(payload)
    dst.extend(fourcc)
    dst.extend(struct.pack("<I", plen))
    dst.extend(payload)
    if plen & 1:
        dst.append(0)


def _mux_animated_webp(
    canvas_w: int,
    canvas_h: int,
    encoded_frames: list[bytes],
    durations: list[int],
    loop: int,
) -> bytes:
    """Mux independent single-frame WebP blobs into a valid animated RIFF WebP (zero-copy views)."""
    parsed = [_extract_webp_frame_chunks(b) for b in encoded_frames]
    any_alpha = any(p[3] for p in parsed)

    body_size = 18 + 14  # VP8X (8+10) + ANIM (8+6)
    for alph, _, bs_data, _ in parsed:
        anmf_len = 16 + 8 + len(bs_data) + (len(bs_data) & 1)
        if alph is not None:
            anmf_len += 8 + len(alph) + (len(alph) & 1)
        body_size += 8 + anmf_len + (anmf_len & 1)

    out = bytearray(12 + body_size)
    out[0:4] = b"RIFF"
    struct.pack_into("<I", out, 4, 4 + body_size)
    out[8:12] = b"WEBP"
    del out[12:]

    vp8x_flags = 0x02 | (0x10 if any_alpha else 0x00)
    vp8x_payload = bytes([vp8x_flags, 0, 0, 0]) + _write_u24le(canvas_w - 1) + _write_u24le(canvas_h - 1)
    _write_riff_chunk_into(out, b"VP8X", vp8x_payload)

    anim_payload = b"\x00\x00\x00\x00" + struct.pack("<H", max(0, min(65535, int(loop))))
    _write_riff_chunk_into(out, b"ANIM", anim_payload)

    wh_tail = _write_u24le(0) + _write_u24le(0) + _write_u24le(canvas_w - 1) + _write_u24le(canvas_h - 1)
    for (alph, bs_cc, bs_data, _), dur in zip(parsed, durations):
        anmf_len = 16 + 8 + len(bs_data) + (len(bs_data) & 1)
        if alph is not None:
            anmf_len += 8 + len(alph) + (len(alph) & 1)
        out.extend(b"ANMF")
        out.extend(struct.pack("<I", anmf_len))
        out.extend(wh_tail)
        out.extend(_write_u24le(max(10, int(round(dur)))))
        out.append(0x03)  # dispose-to-background + do-not-blend (no ghosting)
        if alph is not None:
            _write_riff_chunk_into(out, b"ALPH", alph)
        _write_riff_chunk_into(out, bs_cc, bs_data)
        if anmf_len & 1:
            out.append(0)

    return bytes(out)


def _parallel_workers() -> int:
    return max(2, min(os.cpu_count() or 4, 16))


def _ffmpeg_input_cmd(
    source: MediaInfo,
    start: Optional[float],
    trim_dur: Optional[float],
) -> list[str]:
    ffmpeg = get_ffmpeg_path()
    cmd: list[str] = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-threads", "0"]
    if start is not None:
        cmd.extend(["-ss", f"{start:.3f}"])
    cmd.extend(["-i", source.path])
    if trim_dur is not None:
        cmd.extend(["-t", f"{trim_dur:.3f}"])
    return cmd


def _save_pillow_gif(
    frames: list[Image.Image],
    durations: list[int],
    output_path: str,
    quality: int,
    loop: int,
    cancel_event: Optional[threading.Event] = None,
) -> None:
    if not frames:
        raise ValueError("No frames to encode.")

    os.makedirs(Path(output_path).parent, exist_ok=True)
    max_colors = _quality_to_gif_colors(int(quality))
    dither = Image.Dither.FLOYDSTEINBERG if int(quality) >= 40 else Image.Dither.NONE

    def _quantize_one(frame: Image.Image) -> tuple[Image.Image, bool]:
        _check_cancel(cancel_event)
        rgba = frame.convert("RGBA") if frame.mode != "RGBA" else frame
        alpha = rgba.getchannel("A")
        min_alpha = alpha.getextrema()[0]
        if min_alpha < 128:
            rgb = rgba.convert("RGB")
            q_img = rgb.quantize(
                colors=max(2, min(max_colors - 1, 255)),
                method=Image.Quantize.MEDIANCUT,
                dither=dither,
            )
            rgb.close()
            mask = alpha.point(lambda a: 255 if a < 128 else 0)
            q_img.paste(255, mask)
            mask.close()
            q_img.info["transparency"] = 255
            if rgba is not frame:
                rgba.close()
            return q_img, True
        rgb = rgba.convert("RGB")
        q_img = rgb.quantize(
            colors=max_colors,
            method=Image.Quantize.MEDIANCUT,
            dither=dither,
        )
        rgb.close()
        if rgba is not frame:
            rgba.close()
        return q_img, False

    has_transparency = False
    p_frames: list[Image.Image] = []
    try:
        if len(frames) >= 4:
            with concurrent.futures.ThreadPoolExecutor(max_workers=_parallel_workers()) as pool:
                results = list(pool.map(_quantize_one, frames))
            for q_img, trans in results:
                p_frames.append(q_img)
                if trans:
                    has_transparency = True
        else:
            for frame in frames:
                q_img, trans = _quantize_one(frame)
                p_frames.append(q_img)
                if trans:
                    has_transparency = True

        _check_cancel(cancel_event)
        if len(p_frames) == 1:
            save_kwargs = {"format": "GIF", "optimize": True}
            if has_transparency:
                save_kwargs["transparency"] = 255
                save_kwargs["disposal"] = 2
            p_frames[0].save(output_path, **save_kwargs)
            return

        safe_durations = [max(20, int(round(d))) for d in durations]
        save_kwargs = {
            "format": "GIF",
            "save_all": True,
            "append_images": p_frames[1:],
            "duration": safe_durations,
            "loop": int(loop),
            "optimize": True,
        }
        if has_transparency:
            save_kwargs["transparency"] = 255
            save_kwargs["disposal"] = 2
        p_frames[0].save(output_path, **save_kwargs)
    finally:
        for pf in p_frames:
            pf.close()


def _save_pillow_webp(
    frames: list[Image.Image],
    durations: list[int],
    output_path: str,
    quality: int,
    effort: int,
    lossless: bool,
    loop: int,
    cancel_event: Optional[threading.Event] = None,
) -> None:
    if not frames:
        raise ValueError("No frames to encode.")

    os.makedirs(Path(output_path).parent, exist_ok=True)
    if len(frames) == 1:
        save_kwargs = {
            "format": "WEBP",
            "quality": int(quality),
            "method": int(effort),
            "lossless": bool(lossless),
        }
        frames[0].save(output_path, **save_kwargs)
        return

    safe_durations = [max(10, int(round(d))) for d in durations]

    # Multi-core parallel single-frame WebP encode + pure-Python RIFF muxing.
    # Pillow's C libwebp encoder releases the GIL, giving ~4x-8x speedups on multi-core CPUs.
    if len(frames) >= 4 and int(effort) < 6:
        canvas_w, canvas_h = frames[0].size

        def _encode_one(frame: Image.Image) -> bytes:
            _check_cancel(cancel_event)
            img = frame if frame.size == (canvas_w, canvas_h) else frame.resize((canvas_w, canvas_h), Image.Resampling.LANCZOS)
            buf = io.BytesIO()
            img.save(
                buf,
                format="WEBP",
                quality=int(quality),
                method=int(effort),
                lossless=bool(lossless),
            )
            if img is not frame:
                img.close()
            return buf.getvalue()

        with concurrent.futures.ThreadPoolExecutor(max_workers=_parallel_workers()) as pool:
            encoded_blobs = list(pool.map(_encode_one, frames))
        _check_cancel(cancel_event)
        muxed = _mux_animated_webp(canvas_w, canvas_h, encoded_blobs, safe_durations, int(loop))
        with open(output_path, "wb") as fh:
            fh.write(muxed)
        return

    save_kwargs = {
        "format": "WEBP",
        "save_all": True,
        "append_images": frames[1:],
        "duration": safe_durations,
        "loop": int(loop),
        "quality": int(quality),
        "method": int(effort),
        "lossless": bool(lossless),
        "minimize_size": bool(effort >= 6),
    }
    if not lossless:
        save_kwargs["allow_mixed"] = True
    frames[0].save(output_path, **save_kwargs)


def _trim_args(source: MediaInfo, opts: ConvertOptions) -> tuple[Optional[float], Optional[float]]:
    start = opts.start_time if (opts.start_time is not None and opts.start_time > 0) else None
    end = opts.end_time if (opts.end_time is not None and opts.end_time > 0) else None
    if source.duration and start is not None and start >= source.duration:
        start = None
    if start is not None and end is not None and end <= start:
        end = None
    if source.duration and end is not None and end >= source.duration - 0.02:
        end = None
    duration = None
    if end is not None:
        duration = end - (start or 0.0)
        if duration <= 0.05:
            duration = None
    return start, duration


def _encode_video_ffmpeg(
    source: MediaInfo,
    opts: ConvertOptions,
    output_path: str,
    target_w: int,
    target_h: int,
    quality: int,
    effort: int,
    lossless: bool,
    encoder: str,
    cancel_event: Optional[threading.Event] = None,
) -> None:
    start, trim_dur = _trim_args(source, opts)

    tail: list[str] = []
    crop_box = normalize_crop(
        source.width, source.height, opts.crop_x, opts.crop_y, opts.crop_w, opts.crop_h
    )
    in_w = crop_box[2] if crop_box else source.width
    in_h = crop_box[3] if crop_box else source.height

    effective_dur = trim_dur if trim_dur is not None else source.duration
    use_boomerang = bool(opts.boomerang and (effective_dur is None or effective_dur >= 0.2))
    capped_fps = _effective_video_fps_for_max_frames(source, opts, trim_dur, use_boomerang)

    filters: list[str] = []
    if abs(opts.speed - 1.0) > 0.01:
        filters.append(f"setpts=(PTS-STARTPTS)/{opts.speed:.4f}")
    elif start is not None:
        filters.append("setpts=PTS-STARTPTS")
    if capped_fps:
        filters.append(f"fps={capped_fps:.3f}")
    if crop_box:
        cx, cy, cw, ch = crop_box
        filters.append(f"crop={cw}:{ch}:{cx}:{cy}")
    scale_f = _ffmpeg_scale_filter(in_w, in_h, target_w, target_h, opts.keep_aspect, opts.fit_mode)
    if scale_f:
        filters.append(scale_f)
    if opts.reverse:
        filters.append("reverse")

    if use_boomerang:
        base_str = ",".join(filters)
        if base_str:
            fc = (
                f"[0:v]{base_str},split[fwd][rev];"
                "[rev]reverse,trim=start_frame=1,setpts=PTS-STARTPTS[revt];"
                "[fwd][revt]concat=n=2:v=1:a=0[out]"
            )
        else:
            fc = (
                "[0:v]split[fwd][rev];"
                "[rev]reverse,trim=start_frame=1,setpts=PTS-STARTPTS[revt];"
                "[fwd][revt]concat=n=2:v=1:a=0[out]"
            )
        tail.extend(["-filter_complex", fc, "-map", "[out]"])
    elif filters:
        tail.extend(["-vf", ",".join(filters)])

    tail.extend(
        [
            "-an",
            "-vcodec", encoder,
            "-lossless", "1" if lossless else "0",
            "-compression_level", str(int(effort)),
            "-q:v", str(int(quality)),
            "-loop", str(int(opts.loop)),
            "-f", "webp",
            output_path,
        ]
    )

    cmd = _ffmpeg_input_cmd(source, start, trim_dur) + tail
    rc, stderr_text = _run_ffmpeg_cancelable(cmd, cancel_event=cancel_event, timeout=300.0)
    if rc == 0 and os.path.isfile(output_path) and os.path.getsize(output_path) > 0:
        return
    last_err = (stderr_text or "").strip()
    raise RuntimeError(f"ffmpeg WebP encoding failed: {last_err or 'unknown error'}")


def _encode_video_gif_ffmpeg(
    source: MediaInfo,
    opts: ConvertOptions,
    output_path: str,
    target_w: int,
    target_h: int,
    quality: int,
    cancel_event: Optional[threading.Event] = None,
) -> None:
    start, trim_dur = _trim_args(source, opts)

    crop_box = normalize_crop(
        source.width, source.height, opts.crop_x, opts.crop_y, opts.crop_w, opts.crop_h
    )
    in_w = crop_box[2] if crop_box else source.width
    in_h = crop_box[3] if crop_box else source.height

    effective_dur = trim_dur if trim_dur is not None else source.duration
    use_boomerang = bool(opts.boomerang and (effective_dur is None or effective_dur >= 0.2))
    capped_fps = _effective_video_fps_for_max_frames(source, opts, trim_dur, use_boomerang)

    filters: list[str] = []
    if abs(opts.speed - 1.0) > 0.01:
        filters.append(f"setpts=(PTS-STARTPTS)/{opts.speed:.4f}")
    elif start is not None:
        filters.append("setpts=PTS-STARTPTS")
    if capped_fps:
        filters.append(f"fps={capped_fps:.3f}")
    if crop_box:
        cx, cy, cw, ch = crop_box
        filters.append(f"crop={cw}:{ch}:{cx}:{cy}")
    scale_f = _ffmpeg_scale_filter(in_w, in_h, target_w, target_h, opts.keep_aspect, opts.fit_mode)
    if scale_f:
        filters.append(scale_f)
    if opts.reverse:
        filters.append("reverse")

    colors = _quality_to_gif_colors(int(quality))
    dither = "floyd_steinberg" if int(quality) >= 40 else "bayer:bayer_scale=3"

    base_str = ",".join(filters)
    prefix = f"[0:v]{base_str}," if base_str else "[0:v]"
    if use_boomerang:
        fc = (
            f"{prefix}split[fwd][rev];"
            "[rev]reverse,trim=start_frame=1,setpts=PTS-STARTPTS[revt];"
            "[fwd][revt]concat=n=2:v=1:a=0,split[s0][s1];"
            f"[s0]palettegen=max_colors={colors}:stats_mode=diff[p];"
            f"[s1][p]paletteuse=dither={dither}[out]"
        )
    else:
        fc = (
            f"{prefix}split[s0][s1];"
            f"[s0]palettegen=max_colors={colors}:stats_mode=diff[p];"
            f"[s1][p]paletteuse=dither={dither}[out]"
        )

    tail = ["-filter_complex", fc, "-map", "[out]", "-an", "-loop", str(int(opts.loop)), output_path]
    cmd = _ffmpeg_input_cmd(source, start, trim_dur) + tail
    rc, stderr_text = _run_ffmpeg_cancelable(cmd, cancel_event=cancel_event, timeout=300.0)
    if rc == 0 and os.path.isfile(output_path) and os.path.getsize(output_path) > 0:
        return
    last_err = (stderr_text or "").strip()
    raise RuntimeError(f"ffmpeg GIF encoding failed: {last_err or 'unknown error'}")


def _extract_video_frames(
    source: MediaInfo,
    opts: ConvertOptions,
    frame_dir: str,
    target_w: int,
    target_h: int,
    cancel_event: Optional[threading.Event] = None,
) -> tuple[list[str], float]:
    start, trim_dur = _trim_args(source, opts)
    effective_fps = float(opts.fps or source.fps or 15.0)
    capped_fps = _effective_video_fps_for_max_frames(source, opts, trim_dur, bool(opts.boomerang))
    if capped_fps:
        effective_fps = min(effective_fps, capped_fps)
    effective_fps = max(1.0, min(60.0, effective_fps))

    crop_box = normalize_crop(
        source.width, source.height, opts.crop_x, opts.crop_y, opts.crop_w, opts.crop_h
    )
    in_w = crop_box[2] if crop_box else source.width
    in_h = crop_box[3] if crop_box else source.height

    filters: list[str] = []
    if abs(opts.speed - 1.0) > 0.01:
        filters.append(f"setpts=(PTS-STARTPTS)/{opts.speed:.4f}")
    elif start is not None:
        filters.append("setpts=PTS-STARTPTS")
    filters.append(f"fps={effective_fps:.3f}")
    if crop_box:
        cx, cy, cw, ch = crop_box
        filters.append(f"crop={cw}:{ch}:{cx}:{cy}")
    scale_f = _ffmpeg_scale_filter(in_w, in_h, target_w, target_h, opts.keep_aspect, opts.fit_mode)
    if scale_f:
        filters.append(scale_f)
    if opts.reverse:
        filters.append("reverse")

    tail = ["-vf", ",".join(filters), "-an", os.path.join(frame_dir, "frame_%05d.png")]
    cmd = _ffmpeg_input_cmd(source, start, trim_dur) + tail
    rc, stderr_text = _run_ffmpeg_cancelable(cmd, cancel_event=cancel_event, timeout=300.0)
    if rc != 0:
        last_err = (stderr_text or "").strip()
        raise RuntimeError(f"ffmpeg frame extraction failed: {last_err or 'unknown error'}")

    frame_paths = sorted(str(p) for p in Path(frame_dir).glob("frame_*.png"))
    if not frame_paths:
        raise RuntimeError("No frames could be extracted from the video.")
    return frame_paths, effective_fps


_MAX_OPT_CACHE_BYTES = 512 * 1024 * 1024


def _needs_alpha_channel(source: MediaInfo, opts: ConvertOptions) -> bool:
    return bool(source.has_alpha or (not opts.keep_aspect and opts.fit_mode == "contain"))


def _estimate_raw_cache_bytes(
    source: MediaInfo,
    opts: ConvertOptions,
    base_w: int,
    base_h: int,
) -> int:
    """Estimate uncompressed RAM needed to cache all decoded frames once for optimization."""
    channels = 4 if _needs_alpha_channel(source, opts) else 3
    if not source.is_animated or source.frame_count <= 1:
        return base_w * base_h * channels
    start, trim_dur = _trim_args(source, opts)
    if source.kind == "video":
        eff_dur = trim_dur if trim_dur is not None else (source.duration or (source.frame_count / max(1.0, source.fps or 15.0)))
        eff_fps = float(opts.fps or source.fps or 15.0)
        capped = _effective_video_fps_for_max_frames(source, opts, trim_dur, bool(opts.boomerang))
        if capped:
            eff_fps = min(eff_fps, capped)
        est_frames = max(1, int(round(eff_dur * eff_fps)))
    else:
        total_dur = source.duration or 0.0
        if trim_dur is not None and total_dur > 0:
            est_frames = max(1, int(round(source.frame_count * (trim_dur / total_dur))))
        else:
            est_frames = source.frame_count
        if opts.fps and source.fps and opts.fps < source.fps:
            est_frames = max(1, int(round(est_frames * (opts.fps / source.fps))))
    if opts.drop_every >= 2:
        est_frames = max(1, int(round(est_frames * ((opts.drop_every - 1) / opts.drop_every))))
    if opts.boomerang:
        est_frames = max(1, est_frames * 2 - 2)
    if opts.max_frames:
        est_frames = min(est_frames, opts.max_frames)
    return est_frames * base_w * base_h * channels


def _build_video_pipe_cmd(
    source: MediaInfo,
    opts: ConvertOptions,
    target_w: int,
    target_h: int,
) -> tuple[list[str], float, str, int]:
    start, trim_dur = _trim_args(source, opts)
    effective_fps = float(opts.fps or source.fps or 15.0)
    capped_fps = _effective_video_fps_for_max_frames(source, opts, trim_dur, bool(opts.boomerang))
    if capped_fps:
        effective_fps = min(effective_fps, capped_fps)
    effective_fps = max(1.0, min(60.0, effective_fps))

    crop_box = normalize_crop(
        source.width, source.height, opts.crop_x, opts.crop_y, opts.crop_w, opts.crop_h
    )
    in_w = crop_box[2] if crop_box else source.width
    in_h = crop_box[3] if crop_box else source.height

    filters: list[str] = []
    if abs(opts.speed - 1.0) > 0.01:
        filters.append(f"setpts=(PTS-STARTPTS)/{opts.speed:.4f}")
    elif start is not None:
        filters.append("setpts=PTS-STARTPTS")
    filters.append(f"fps={effective_fps:.3f}")
    if crop_box:
        cx, cy, cw, ch = crop_box
        filters.append(f"crop={cw}:{ch}:{cx}:{cy}")
    scale_f = _ffmpeg_scale_filter(in_w, in_h, target_w, target_h, opts.keep_aspect, opts.fit_mode)
    if scale_f:
        filters.append(scale_f)
    if opts.reverse:
        filters.append("reverse")

    use_alpha = _needs_alpha_channel(source, opts)
    pix_fmt = "rgba" if use_alpha else "rgb24"
    pil_mode = "RGBA" if use_alpha else "RGB"
    channels = 4 if use_alpha else 3

    ffmpeg = get_ffmpeg_path()
    cmd: list[str] = [ffmpeg, "-hide_banner", "-loglevel", "error", "-threads", "0"]
    if start is not None:
        cmd.extend(["-ss", f"{start:.3f}"])
    cmd.extend(["-i", source.path])
    if trim_dur is not None:
        cmd.extend(["-t", f"{trim_dur:.3f}"])
    cmd.extend([
        "-vf", ",".join(filters),
        "-an",
        "-f", "rawvideo",
        "-pix_fmt", pix_fmt,
        "pipe:1",
    ])
    return cmd, effective_fps, pil_mode, channels


def _read_exact_pipe(stream, size: int) -> Optional[bytes]:
    if stream is None:
        return None
    buf = bytearray(size)
    view = memoryview(buf)
    got = 0
    while got < size:
        chunk = stream.read(size - got)
        if not chunk:
            if got == 0:
                return None
            return None
        n = len(chunk)
        view[got:got + n] = chunk
        got += n
    return bytes(buf)


def _stream_video_raw_frames(
    source: MediaInfo,
    opts: ConvertOptions,
    target_w: int,
    target_h: int,
    cancel_event: Optional[threading.Event] = None,
) -> tuple[list[Image.Image], list[int], float]:
    """Stream raw RGB24/RGBA frames from FFmpeg straight into RAM (zero disk I/O, zero PNG overhead)."""
    cmd, effective_fps, pil_mode, channels = _build_video_pipe_cmd(source, opts, target_w, target_h)
    frame_bytes = target_w * target_h * channels
    base_dur_ms = max(10, int(round(1000.0 / effective_fps)))
    frames: list[Image.Image] = []
    durations: list[int] = []
    stderr_chunks: list[bytes] = []

    proc = subprocess.Popen(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        bufsize=max(frame_bytes * 2, 1 << 20),
        **_subprocess_kwargs(),
    )

    def _drain_stderr() -> None:
        if proc.stderr:
            try:
                stderr_chunks.append(proc.stderr.read())
            except Exception:
                pass

    err_thread = threading.Thread(target=_drain_stderr, daemon=True)
    err_thread.start()
    try:
        while True:
            _check_cancel(cancel_event)
            raw = _read_exact_pipe(proc.stdout, frame_bytes)
            if raw is None:
                break
            frames.append(Image.frombytes(pil_mode, (target_w, target_h), raw))
            durations.append(base_dur_ms)
        rc = proc.wait(timeout=30.0)
        err_thread.join(timeout=2.0)
        if rc != 0:
            err_txt = b"".join(stderr_chunks).decode("utf-8", errors="replace").strip()
            raise RuntimeError(f"ffmpeg rawvideo stream failed: {err_txt or 'unknown error'}")
        if not frames:
            raise RuntimeError("No frames could be extracted from the video.")
        return frames, durations, effective_fps
    except BaseException:
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=2.0)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=2.0)
        for im in frames:
            im.close()
        raise


def _encode_video_parallel_pipe(
    source: MediaInfo,
    opts: ConvertOptions,
    output_path: str,
    target_w: int,
    target_h: int,
    quality: int,
    effort: int,
    lossless: bool,
    cancel_event: Optional[threading.Event] = None,
) -> None:
    """Overlapped FFmpeg rawvideo decode + multi-core libwebp encode + zero-copy RIFF mux."""
    cmd, effective_fps, pil_mode, channels = _build_video_pipe_cmd(source, opts, target_w, target_h)
    frame_bytes = target_w * target_h * channels
    base_dur_ms = max(10, int(round(1000.0 / effective_fps)))
    stderr_chunks: list[bytes] = []
    futures: list[concurrent.futures.Future[bytes]] = []
    os.makedirs(Path(output_path).parent, exist_ok=True)

    proc = subprocess.Popen(
        cmd,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        bufsize=max(frame_bytes * 2, 1 << 20),
        **_subprocess_kwargs(),
    )

    def _drain_stderr() -> None:
        if proc.stderr:
            try:
                stderr_chunks.append(proc.stderr.read())
            except Exception:
                pass

    err_thread = threading.Thread(target=_drain_stderr, daemon=True)
    err_thread.start()

    workers = _parallel_workers()
    in_flight_sem = threading.Semaphore(workers * 2)

    def _encode_raw(raw: bytes) -> bytes:
        try:
            _check_cancel(cancel_event)
            im = Image.frombytes(pil_mode, (target_w, target_h), raw)
            try:
                buf = io.BytesIO()
                im.save(
                    buf,
                    format="WEBP",
                    quality=int(quality),
                    method=int(effort),
                    lossless=bool(lossless),
                )
                return buf.getvalue()
            finally:
                im.close()
        finally:
            in_flight_sem.release()

    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
            while True:
                _check_cancel(cancel_event)
                raw = _read_exact_pipe(proc.stdout, frame_bytes)
                if raw is None:
                    break
                in_flight_sem.acquire()
                try:
                    futures.append(pool.submit(_encode_raw, raw))
                except BaseException:
                    in_flight_sem.release()
                    raise
            rc = proc.wait(timeout=30.0)
            err_thread.join(timeout=2.0)
            if rc != 0:
                err_txt = b"".join(stderr_chunks).decode("utf-8", errors="replace").strip()
                raise RuntimeError(f"ffmpeg rawvideo stream failed: {err_txt or 'unknown error'}")
            if not futures:
                raise RuntimeError("No frames could be extracted from the video.")
            encoded_blobs = [f.result() for f in futures]
        _check_cancel(cancel_event)
        if len(encoded_blobs) == 1:
            with open(output_path, "wb") as fh:
                fh.write(encoded_blobs[0])
        else:
            muxed = _mux_animated_webp(
                target_w,
                target_h,
                encoded_blobs,
                [base_dur_ms] * len(encoded_blobs),
                int(opts.loop),
            )
            with open(output_path, "wb") as fh:
                fh.write(muxed)
    except BaseException:
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=2.0)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=2.0)
        raise


def _encode_video_via_pillow(
    source: MediaInfo,
    opts: ConvertOptions,
    output_path: str,
    target_w: int,
    target_h: int,
    quality: int,
    effort: int,
    lossless: bool,
    workspace: SessionWorkspace,
    cancel_event: Optional[threading.Event] = None,
) -> None:
    frames, durations, _ = _stream_video_raw_frames(
        source, opts, target_w, target_h, cancel_event=cancel_event
    )
    try:
        if opts.drop_every >= 2:
            frames, durations = _apply_drop_every(frames, durations, opts.drop_every)
        if opts.boomerang:
            frames, durations = _apply_boomerang(frames, durations)
        if opts.max_frames:
            frames, durations = _apply_max_frames(frames, durations, opts.max_frames)
        _check_cancel(cancel_event)
        if opts.output_format == "gif":
            _save_pillow_gif(frames, durations, output_path, quality, opts.loop, cancel_event=cancel_event)
        else:
            _save_pillow_webp(frames, durations, output_path, quality, effort, lossless, opts.loop, cancel_event=cancel_event)
    finally:
        for im in frames:
            im.close()


def _load_animated_pillow_frames(
    source: MediaInfo,
    opts: ConvertOptions,
    target_w: int,
    target_h: int,
    progress_cb: Optional[ProgressCallback] = None,
    cancel_event: Optional[threading.Event] = None,
) -> tuple[list[Image.Image], list[int]]:
    frames: list[Image.Image] = []
    durations: list[int] = []

    crop_box = normalize_crop(
        source.width, source.height, opts.crop_x, opts.crop_y, opts.crop_w, opts.crop_h
    )
    use_mode = "RGBA" if _needs_alpha_channel(source, opts) else "RGB"

    with Image.open(source.path) as im:
        n_frames = int(getattr(im, "n_frames", 1) or 1)
        if progress_cb:
            progress_cb(
                15.0,
                f"Reading {n_frames} frames..." if n_frames > 1 else "Reading frame...",
            )
        if n_frames <= 1:
            converted = im.convert(use_mode)
            if crop_box:
                cx, cy, cw, ch = crop_box
                cropped = converted.crop((cx, cy, cx + cw, cy + ch))
                converted.close()
                converted = cropped
            resized = _fit_frame(converted, target_w, target_h, opts.fit_mode if not opts.keep_aspect else "stretch")
            if resized is not converted:
                converted.close()
            if use_mode == "RGB" and resized.mode != "RGB":
                rgb = resized.convert("RGB")
                resized.close()
                resized = rgb
            return [resized], [100]

        webp_durs = read_webp_frame_durations(source.path) if source.kind == "webp" else []
        for idx in range(n_frames):
            _check_cancel(cancel_event)
            im.seek(idx)
            if idx < len(webp_durs):
                dur = webp_durs[idx]
            else:
                dur = im.info.get("duration", 100)
                if not isinstance(dur, (int, float)) or dur <= 0:
                    dur = 100
            frames.append(im.convert(use_mode))
            durations.append(int(dur))

    # Optional trim by cumulative time (seconds)
    start_s = opts.start_time if (opts.start_time is not None and opts.start_time > 0) else 0.0
    end_s = opts.end_time if (opts.end_time is not None and opts.end_time > 0) else None
    if start_s > 0 or end_s is not None:
        trimmed_f: list[Image.Image] = []
        trimmed_d: list[int] = []
        t_ms = 0.0
        for f, d in zip(frames, durations):
            t_start = t_ms / 1000.0
            t_end = (t_ms + d) / 1000.0
            t_ms += d
            if t_end <= start_s:
                f.close()
                continue
            if end_s is not None and t_start >= end_s:
                f.close()
                continue
            trimmed_f.append(f)
            trimmed_d.append(d)
        if trimmed_f:
            frames, durations = trimmed_f, trimmed_d

    # Speed scaling
    if abs(opts.speed - 1.0) > 0.01:
        durations = [max(10, int(round(d / opts.speed))) for d in durations]

    # FPS capping (duration-compensated)
    if opts.fps:
        frames, durations = _apply_fps_cap(frames, durations, opts.fps)

    # Frame skipping (duration-compensated)
    if opts.drop_every >= 2:
        frames, durations = _apply_drop_every(frames, durations, opts.drop_every)

    if opts.reverse:
        frames.reverse()
        durations.reverse()

    if opts.boomerang:
        frames, durations = _apply_boomerang(frames, durations)

    if opts.max_frames:
        frames, durations = _apply_max_frames(frames, durations, opts.max_frames)

    # Crop & Resize (parallel across CPU cores when >= 8 frames)
    if progress_cb:
        progress_cb(45.0, f"Cropping & resizing {len(frames)} frames...")
    fit_mode = opts.fit_mode if not opts.keep_aspect else "stretch"

    def _crop_resize_one(f: Image.Image) -> Image.Image:
        _check_cancel(cancel_event)
        if crop_box:
            cx, cy, cw, ch = crop_box
            cropped = f.crop((cx, cy, cx + cw, cy + ch))
            f.close()
            f = cropped
        if f.size != (target_w, target_h):
            if f.mode == "RGB" and fit_mode == "stretch":
                r = f.resize((target_w, target_h), Image.Resampling.LANCZOS)
            elif f.mode == "RGB" and fit_mode == "cover":
                r = ImageOps.fit(f, (target_w, target_h), method=Image.Resampling.LANCZOS)
            else:
                r = _fit_frame(f, target_w, target_h, fit_mode)
            f.close()
            return r
        return f

    if len(frames) >= 8:
        with concurrent.futures.ThreadPoolExecutor(max_workers=_parallel_workers()) as pool:
            resized_frames = list(pool.map(_crop_resize_one, frames))
    else:
        resized_frames = [_crop_resize_one(f) for f in frames]

    if progress_cb:
        fmt_label = "GIF" if opts.output_format == "gif" else "WebP"
        progress_cb(70.0, f"Encoding {fmt_label} ({len(resized_frames)} frames)...")

    return resized_frames, durations


def _load_sequence_frames(
    source: MediaInfo,
    opts: ConvertOptions,
    target_w: int,
    target_h: int,
) -> tuple[list[Image.Image], list[int]]:
    src_frames = source.frames or []
    if not src_frames:
        raise ValueError("Image sequence has no frames.")

    if opts.frame_order:
        ordered = [src_frames[i] for i in opts.frame_order if 0 <= i < len(src_frames)]
        if not ordered:
            ordered = list(src_frames)
    else:
        ordered = list(src_frames)

    crop_box = normalize_crop(
        source.width, source.height, opts.crop_x, opts.crop_y, opts.crop_w, opts.crop_h
    )
    frames: list[Image.Image] = []
    durations: list[int] = []
    for idx, meta in enumerate(ordered):
        with Image.open(meta["path"]) as im:
            frame = im.convert("RGBA")
            if crop_box:
                if frame.size != (source.width, source.height):
                    aligned = _fit_frame(frame, source.width, source.height, opts.fit_mode)
                    frame.close()
                    frame = aligned
                cx, cy, cw, ch = crop_box
                cropped = frame.crop((cx, cy, cx + cw, cy + ch))
                frame.close()
                frame = cropped
            resized = _fit_frame(frame, target_w, target_h, opts.fit_mode)
            if resized is not frame:
                frame.close()
            frames.append(resized)
        if opts.frame_delays and idx < len(opts.frame_delays):
            dur = opts.frame_delays[idx]
        else:
            dur = meta.get("delay_ms") or opts.frame_delay_ms
        durations.append(max(10, int(round(dur / opts.speed))))

    if opts.drop_every >= 2:
        frames, durations = _apply_drop_every(frames, durations, opts.drop_every)

    if opts.reverse:
        frames.reverse()
        durations.reverse()

    if opts.boomerang:
        frames, durations = _apply_boomerang(frames, durations)

    return frames, durations


def _run_single_pass(
    source: MediaInfo,
    opts: ConvertOptions,
    output_path: str,
    target_w: int,
    target_h: int,
    quality: int,
    effort: int,
    lossless: bool,
    workspace: SessionWorkspace,
    progress_cb: Optional[ProgressCallback] = None,
    cancel_event: Optional[threading.Event] = None,
) -> str:
    """Execute one encode pass (WebP or GIF) and return the encoder name used."""
    _check_cancel(cancel_event)
    fmt = "gif" if opts.output_format == "gif" else "webp"
    if source.kind == "video":
        if fmt == "gif":
            if opts.drop_every < 2:
                _encode_video_gif_ffmpeg(source, opts, output_path, target_w, target_h, quality, cancel_event=cancel_event)
                return "ffmpeg/gif"
            _encode_video_via_pillow(
                source, opts, output_path, target_w, target_h,
                quality, effort, lossless, workspace, cancel_event=cancel_event,
            )
            return "ffmpeg-pipe/gif"
        # Pipelined multi-core rawvideo decode + parallel libwebp encode for Fast/Balanced (effort < 6).
        # Effort 6 (Max) uses ffmpeg/libwebp_anim for inter-frame bounding-box minimization.
        if effort < 6:
            if opts.drop_every < 2 and not opts.reverse and not opts.boomerang and not opts.max_frames:
                _encode_video_parallel_pipe(
                    source, opts, output_path, target_w, target_h,
                    quality, effort, lossless, cancel_event=cancel_event,
                )
                return "ffmpeg-pipe/libwebp"
            _encode_video_via_pillow(
                source, opts, output_path, target_w, target_h,
                quality, effort, lossless, workspace, cancel_event=cancel_event,
            )
            return "ffmpeg-pipe/libwebp"
        has_libwebp, encoder_name = ffmpeg_supports_libwebp()
        if has_libwebp and opts.drop_every < 2:
            _encode_video_ffmpeg(
                source, opts, output_path, target_w, target_h,
                quality, effort, lossless, encoder_name, cancel_event=cancel_event,
            )
            return f"ffmpeg/{encoder_name}"
        _encode_video_via_pillow(
            source, opts, output_path, target_w, target_h,
            quality, effort, lossless, workspace, cancel_event=cancel_event,
        )
        return "ffmpeg-pipe/webp"

    if source.kind == "sequence":
        if progress_cb:
            progress_cb(15.0, "Reading sequence frames...")
        frames, durations = _load_sequence_frames(source, opts, target_w, target_h)
        _check_cancel(cancel_event)
        if progress_cb:
            progress_cb(70.0, f"Encoding {'GIF' if fmt == 'gif' else 'WebP'} ({len(frames)} frames)...")
        try:
            if fmt == "gif":
                _save_pillow_gif(frames, durations, output_path, quality, opts.loop, cancel_event=cancel_event)
            else:
                _save_pillow_webp(frames, durations, output_path, quality, effort, lossless, opts.loop, cancel_event=cancel_event)
        finally:
            for f in frames:
                f.close()
        return f"pillow/{fmt}"

    # GIF, WebP, or static image
    frames, durations = _load_animated_pillow_frames(
        source, opts, target_w, target_h, progress_cb=progress_cb, cancel_event=cancel_event
    )
    try:
        _check_cancel(cancel_event)
        if fmt == "gif":
            _save_pillow_gif(frames, durations, output_path, quality, opts.loop, cancel_event=cancel_event)
        else:
            _save_pillow_webp(frames, durations, output_path, quality, effort, lossless, opts.loop, cancel_event=cancel_event)
    finally:
        for f in frames:
            f.close()
    return f"pillow/{fmt}"


def _build_result(
    source: MediaInfo,
    output_path: str,
    final_quality: int,
    scale_factor: float,
    encoder_used: str,
    warnings: list[str],
    output_format: str = "webp",
) -> ConvertResult:
    out_info = probe_media(output_path)
    orig_size = source.file_size
    out_size = out_info.file_size
    savings_pct = round((1.0 - (out_size / orig_size)) * 100.0, 1) if orig_size > 0 else 0.0
    return ConvertResult(
        output_path=output_path,
        width=out_info.width,
        height=out_info.height,
        file_size=out_size,
        original_size=orig_size,
        savings_pct=savings_pct,
        duration=out_info.duration,
        fps=out_info.fps,
        frame_count=out_info.frame_count,
        final_quality=int(final_quality),
        used_scale_factor=round(scale_factor, 2),
        encoder_used=encoder_used,
        warnings=warnings,
        output_format=output_format,
    )


def _safe_remove(path: Optional[str]) -> None:
    if path and os.path.isfile(path):
        try:
            os.remove(path)
        except Exception:
            pass


def _fmt_target(opts: ConvertOptions) -> str:
    if opts.target_label:
        return opts.target_label
    kb = opts.target_kb or 0
    if kb >= 1024 * 1024:
        return f"{kb / (1024 * 1024):g} GB"
    if kb >= 1024:
        val = kb / 1024.0
        return f"{val:.1f} MB".replace(".0 MB", " MB")
    return f"{kb} KB"


def convert_to_webp(
    source: MediaInfo,
    opts: ConvertOptions,
    workspace: SessionWorkspace,
    progress_cb: Optional[ProgressCallback] = None,
    cancel_event: Optional[threading.Event] = None,
) -> ConvertResult:
    """Convert `source` to an optimized WebP inside `workspace`."""
    _check_cancel(cancel_event)
    crop_box = normalize_crop(
        source.width, source.height, opts.crop_x, opts.crop_y, opts.crop_w, opts.crop_h
    )
    eff_w = crop_box[2] if crop_box else source.width
    eff_h = crop_box[3] if crop_box else source.height
    base_w, base_h = compute_target_dimensions(
        eff_w, eff_h, opts.width, opts.height, opts.keep_aspect
    )
    warnings: list[str] = []

    def _report(pct: float, msg: str) -> None:
        if progress_cb:
            progress_cb(pct, msg)

    fmt = "gif" if opts.output_format == "gif" else "webp"
    fmt_label = "GIF" if fmt == "gif" else "WebP"

    # Standard single-pass conversion when no target size is set
    if not opts.target_kb:
        _report(10.0, f"Encoding {fmt_label}...")
        out_path = workspace.new_output_path(fmt, ext=fmt)
        try:
            encoder_used = _run_single_pass(
                source, opts, out_path, base_w, base_h,
                opts.quality, opts.effort, opts.lossless, workspace,
                progress_cb=_report,
                cancel_event=cancel_event,
            )
        except ConversionCancelled:
            _safe_remove(out_path)
            raise
        _report(100.0, "Conversion complete")
        return _build_result(source, out_path, opts.quality, 1.0, encoder_used, warnings, output_format=fmt)

    # Decode-once, physics-guided multi-core Target-KB optimizer:
    # Decodes source frames ONCE into RAM (zero redundant FFmpeg/GIF/WebP spawns)
    # and runs parallel probes with analytical ratio jumps.
    target_bytes = opts.target_kb * 1024
    tlabel = _fmt_target(opts)
    best_under_path: Optional[str] = None
    best_under_meta: Optional[tuple[int, float, str]] = None  # (quality, scale, encoder)
    smallest_path: Optional[str] = None
    smallest_size = float("inf")
    smallest_meta: tuple[int, float, str] = (opts.quality, 1.0, "")

    def _cleanup_temps() -> None:
        if best_under_path:
            _safe_remove(best_under_path)
        if smallest_path and smallest_path != best_under_path:
            _safe_remove(smallest_path)

    def _record_attempt(path: str, q: int, scale: float, enc: str) -> int:
        nonlocal best_under_path, best_under_meta, smallest_path, smallest_size, smallest_meta
        sz = os.path.getsize(path)
        if sz < smallest_size:
            if smallest_path and smallest_path != best_under_path:
                _safe_remove(smallest_path)
            smallest_size = sz
            smallest_path = path
            smallest_meta = (q, scale, enc)
        if sz <= target_bytes:
            if best_under_path and best_under_path != path:
                _safe_remove(best_under_path)
            best_under_path = path
            best_under_meta = (q, scale, enc)
        elif path != smallest_path and path != best_under_path:
            _safe_remove(path)
        return sz

    def _finish_best(note: Optional[str], status_msg: str) -> ConvertResult:
        assert best_under_path is not None and best_under_meta is not None
        if smallest_path and smallest_path != best_under_path:
            _safe_remove(smallest_path)
        if note:
            warnings.append(note)
        _report(100.0, status_msg)
        return _build_result(
            source, best_under_path, best_under_meta[0], best_under_meta[1], best_under_meta[2], warnings, output_format=fmt
        )

    # RAM safety guard (~50 ns): decode once into RAM for normal clips (<= 512 MB raw);
    # for massive untrimmed clips (e.g., long 4K 60fps), stream each probe with bounded memory.
    use_ram_cache = _estimate_raw_cache_bytes(source, opts, base_w, base_h) <= _MAX_OPT_CACHE_BYTES
    base_frames: list[Image.Image] = []
    base_durations: list[int] = []
    base_enc = f"ffmpeg-pipe/{fmt}" if source.kind == "video" else f"pillow/{fmt}"

    if use_ram_cache:
        _report(8.0, f"Decoding source for {tlabel} optimization...")
        if source.kind == "video":
            base_frames, base_durations, _ = _stream_video_raw_frames(
                source, opts, base_w, base_h, cancel_event=cancel_event
            )
            if opts.drop_every >= 2:
                base_frames, base_durations = _apply_drop_every(base_frames, base_durations, opts.drop_every)
            if opts.boomerang:
                base_frames, base_durations = _apply_boomerang(base_frames, base_durations)
            if opts.max_frames:
                base_frames, base_durations = _apply_max_frames(base_frames, base_durations, opts.max_frames)
        elif source.kind == "sequence":
            base_frames, base_durations = _load_sequence_frames(source, opts, base_w, base_h)
        else:
            base_frames, base_durations = _load_animated_pillow_frames(
                source, opts, base_w, base_h, progress_cb=_report, cancel_event=cancel_event
            )

    def _resize_batch_parallel(src_frames: list[Image.Image], sw: int, sh: int) -> list[Image.Image]:
        if not src_frames or src_frames[0].size == (sw, sh):
            return src_frames
        def _rz(im: Image.Image) -> Image.Image:
            _check_cancel(cancel_event)
            return im.resize((sw, sh), Image.Resampling.LANCZOS)
        if len(src_frames) >= 8:
            with concurrent.futures.ThreadPoolExecutor(max_workers=_parallel_workers()) as pool:
                return list(pool.map(_rz, src_frames))
        return [_rz(im) for im in src_frames]

    def _probe(
        run_opts: ConvertOptions,
        frames_list: list[Image.Image],
        durs_list: list[int],
        tag: str,
        sw: int,
        sh: int,
        q: int,
        scale: float,
        effort: int,
        lossless: bool,
    ) -> int:
        cand_path = workspace.new_output_path(tag, ext=fmt)
        try:
            if use_ram_cache:
                if fmt == "gif":
                    _save_pillow_gif(frames_list, durs_list, cand_path, q, opts.loop, cancel_event=cancel_event)
                else:
                    _save_pillow_webp(frames_list, durs_list, cand_path, q, effort, lossless, opts.loop, cancel_event=cancel_event)
                enc = base_enc
            else:
                enc = _run_single_pass(
                    source, run_opts, cand_path, sw, sh,
                    q, effort, lossless, workspace,
                    cancel_event=cancel_event,
                )
        except ConversionCancelled:
            _safe_remove(cand_path)
            _cleanup_temps()
            raise
        return _record_attempt(cand_path, q, scale, enc)

    # Keep effort <= 4 during search so all probes stay multi-core & sub-second!
    probe_effort = min(max(opts.effort, 3), 4)
    try:
        _report(18.0, f"Optimizing for {tlabel} (pass 1)...")
        first_sz = _probe(opts, base_frames, base_durations, "opt", base_w, base_h, opts.quality, 1.0, probe_effort, opts.lossless)
        if first_sz <= target_bytes and best_under_path:
            return _finish_best(None, f"Fits {tlabel} limit")

        if opts.lossless and fmt == "webp":
            warnings.append("Switched from lossless to lossy compression to meet the target file size.")

        ratio = target_bytes / max(1, first_sz)
        skip_full_res_search = bool(opts.auto_downscale and ratio < 0.35)

        # Stage 1: Analytical-seed full-resolution quality search (floor 35)
        if not skip_full_res_search:
            lo, hi = 35, max(35, min(opts.quality, 95) - 1)
            q_probe = max(lo, min(hi, int(round(opts.quality * (ratio ** 0.85)))))
            for step in range(4):
                _check_cancel(cancel_event)
                if lo > hi:
                    break
                mid = q_probe if step == 0 else (lo + hi) // 2
                mid = max(lo, min(hi, mid))
                _report(28.0 + step * 9.0, f"Optimizing for {tlabel} (q={mid})...")
                sz = _probe(opts, base_frames, base_durations, f"opt_q{mid}", base_w, base_h, mid, 1.0, probe_effort, False)
                if sz <= target_bytes:
                    lo = mid + 1
                else:
                    hi = mid - 1

            if best_under_path and best_under_meta:
                return _finish_best(None, f"Fits {tlabel} limit (q={best_under_meta[0]})")

        # Stage 2: Physics-seeded progressive downscale + quality tuning
        last_scale = 1.0
        last_dims = (base_w, base_h)
        if opts.auto_downscale:
            base_scales = [0.85, 0.70, 0.55, 0.42, 0.30]
            if ratio < 0.35:
                est_scale = max(0.30, min(0.85, (ratio / 0.45) ** 0.55))
                scale_factors = [s for s in base_scales if s <= est_scale + 0.08] or [0.30]
            else:
                scale_factors = base_scales
            seen_dims: set[tuple[int, int]] = {(base_w, base_h)}
            for s_idx, scale in enumerate(scale_factors):
                _check_cancel(cancel_event)
                sw = _clamp_dim(round(base_w * scale / 2) * 2)
                sh = _clamp_dim(round(base_h * scale / 2) * 2)
                if (sw, sh) in seen_dims:
                    continue
                seen_dims.add((sw, sh))
                last_scale = scale
                last_dims = (sw, sh)
                pct = 64.0 + s_idx * 5.0
                _report(min(92.0, pct), f"Optimizing for {tlabel} ({int(scale * 100)}%, q=65)...")
                shrunk = _resize_batch_parallel(base_frames, sw, sh) if use_ram_cache else []
                try:
                    sz = _probe(opts, shrunk, base_durations, f"opt_s{int(scale*100)}_q65", sw, sh, 65, scale, probe_effort, False)
                    if sz <= target_bytes:
                        if opts.quality >= 75:
                            _report(min(94.0, pct + 2.0), f"Refining quality for {tlabel} ({int(scale * 100)}%, q=78)...")
                            _probe(opts, shrunk, base_durations, f"opt_s{int(scale*100)}_q78", sw, sh, 78, scale, probe_effort, False)
                        return _finish_best(
                            f"Auto-optimized to {sw}×{sh} ({int(scale * 100)}%) and quality {best_under_meta[0]} to fit {tlabel}.",
                            f"Fits {tlabel} limit ({int(scale * 100)}% scale)",
                        )

                    _report(min(93.0, pct + 2.0), f"Optimizing for {tlabel} ({int(scale * 100)}%, q=42)...")
                    sz = _probe(opts, shrunk, base_durations, f"opt_s{int(scale*100)}_q42", sw, sh, 42, scale, probe_effort, False)
                    if sz <= target_bytes and best_under_path and best_under_meta:
                        return _finish_best(
                            f"Auto-optimized to {sw}×{sh} ({int(scale * 100)}%) and quality {best_under_meta[0]} to fit {tlabel}.",
                            f"Fits {tlabel} limit ({int(scale * 100)}% scale)",
                        )
                finally:
                    if shrunk is not base_frames:
                        for im in shrunk:
                            im.close()

            # Stage 3: Animated FPS step-down fallback
            if source.is_animated and source.kind != "sequence" and (not use_ram_cache or len(base_frames) > 4):
                if use_ram_cache:
                    total_ms = sum(base_durations)
                    cur_fps = (len(base_frames) * 1000.0 / total_ms) if total_ms > 0 else float(opts.fps or source.fps or 24.0)
                else:
                    cur_fps = float(opts.fps or source.fps or 24.0)
                for cand_fps in (15.0, 10.0):
                    if cand_fps >= cur_fps - 0.5:
                        continue
                    fps_opts = replace(opts, fps=cand_fps)
                    fps_frames, fps_durs = _apply_fps_cap(base_frames, base_durations, cand_fps) if use_ram_cache else ([], [])
                    for f_scale in (0.55, 0.42):
                        _check_cancel(cancel_event)
                        sw = _clamp_dim(round(base_w * f_scale / 2) * 2)
                        sh = _clamp_dim(round(base_h * f_scale / 2) * 2)
                        shrunk_f = _resize_batch_parallel(fps_frames, sw, sh) if use_ram_cache else []
                        try:
                            for fq in (52, 38):
                                _report(94.0, f"Optimizing for {tlabel} ({int(cand_fps)} fps, {int(f_scale * 100)}%)...")
                                sz = _probe(
                                    fps_opts, shrunk_f, fps_durs, f"opt_f{int(cand_fps)}_s{int(f_scale*100)}_q{fq}",
                                    sw, sh, fq, f_scale, probe_effort, False,
                                )
                                if sz <= target_bytes and best_under_path and best_under_meta:
                                    return _finish_best(
                                        f"Auto-optimized to {sw}×{sh}, {int(cand_fps)} fps, and quality {best_under_meta[0]} to fit {tlabel}.",
                                        f"Fits {tlabel} limit ({int(cand_fps)} fps)",
                                    )
                        finally:
                            if shrunk_f is not fps_frames:
                                for im in shrunk_f:
                                    im.close()

        # Stage 4: Ultra-low quality fallback
        fb_w, fb_h = last_dims if opts.auto_downscale else (base_w, base_h)
        fb_scale = last_scale if opts.auto_downscale else 1.0
        fb_frames = _resize_batch_parallel(base_frames, fb_w, fb_h) if (use_ram_cache and opts.auto_downscale) else base_frames
        try:
            for low_q in (24, 12):
                _check_cancel(cancel_event)
                _report(96.0, f"Finalizing for {tlabel} (q={low_q})...")
                sz = _probe(opts, fb_frames, base_durations, f"opt_low_q{low_q}", fb_w, fb_h, low_q, fb_scale, probe_effort, False)
                if sz <= target_bytes and best_under_path and best_under_meta:
                    return _finish_best(
                        f"Auto-optimized to {fb_w}×{fb_h} and quality {best_under_meta[0]} to fit {tlabel}.",
                        f"Fits {tlabel} limit",
                    )
        finally:
            if fb_frames is not base_frames:
                for im in fb_frames:
                    im.close()
    finally:
        for im in base_frames:
            im.close()

    assert smallest_path is not None
    warnings.append(
        f"Could not reach {tlabel} limit; saved smallest output ({round(smallest_size / 1024)} KB)."
    )
    _report(100.0, "Saved smallest possible result")
    return _build_result(
        source, smallest_path, smallest_meta[0], smallest_meta[1], smallest_meta[2], warnings, output_format=fmt
    )
