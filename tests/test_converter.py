"""Tests for app.converter and app.media_info."""

from __future__ import annotations

import os
import subprocess
from pathlib import Path

import pytest
from PIL import Image, ImageDraw

from app.converter import (
    ConvertOptions,
    compute_target_dimensions,
    convert_to_webp,
    normalize_crop,
)
from app.media_info import probe_media, probe_sequence
from app.paths import SessionWorkspace, get_ffmpeg_path


@pytest.fixture()
def workspace():
    ws = SessionWorkspace(register_atexit=False)
    yield ws
    ws.cleanup()


def _make_test_mp4(dest: Path, duration: float = 2.0, width: int = 360, height: int = 240, fps: int = 15) -> str:
    ffmpeg = get_ffmpeg_path()
    cmd = [
        ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
        "-f", "lavfi",
        "-i", f"testsrc2=size={width}x{height}:rate={fps}:duration={duration}",
        "-c:v", "libx264",
        "-pix_fmt", "yuv420p",
        str(dest),
    ]
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
    assert proc.returncode == 0, f"ffmpeg failed to create test mp4: {proc.stderr}"
    return str(dest)


def _make_test_gif(dest: Path) -> str:
    frames = []
    durations = [80, 120, 100, 160, 90, 110]
    for i in range(6):
        img = Image.new("RGBA", (180, 120), (0, 0, 0, 0))
        draw = ImageDraw.Draw(img)
        x = 12 + i * 24
        draw.ellipse((x, 20, x + 60, 90), fill=(255, 80 + i * 25, 40, 255))
        draw.rectangle((10, 10, 40, 40), fill=(30, 140, 255, 180))
        frames.append(img)
    frames[0].save(
        dest,
        format="GIF",
        save_all=True,
        append_images=frames[1:],
        duration=durations,
        loop=0,
        disposal=2,
        transparency=0,
    )
    for f in frames:
        f.close()
    return str(dest)


def _make_png_sequence(folder: Path, count: int = 4) -> list[str]:
    folder.mkdir(parents=True, exist_ok=True)
    paths = []
    colors = [(220, 60, 60, 255), (60, 180, 90, 255), (60, 110, 230, 255), (240, 180, 40, 255)]
    for i in range(count):
        p = folder / f"frame_{i:02d}.png"
        w = 160 if i % 2 == 0 else 120
        h = 120 if i % 2 == 0 else 160
        img = Image.new("RGBA", (w, h), colors[i % len(colors)])
        draw = ImageDraw.Draw(img)
        draw.rectangle((10, 10, 40 + i * 10, 40 + i * 10), fill=(255, 255, 255, 220))
        img.save(p, format="PNG")
        img.close()
        paths.append(str(p))
    return paths


def test_compute_target_dimensions():
    assert compute_target_dimensions(640, 360, None, None, True) == (640, 360)
    assert compute_target_dimensions(640, 360, 320, None, True) == (320, 180)
    assert compute_target_dimensions(640, 360, None, 180, True) == (320, 180)
    assert compute_target_dimensions(640, 360, 200, 200, True) == (200, 112)
    assert compute_target_dimensions(640, 360, 200, 200, False) == (200, 200)
    # Clamping
    assert compute_target_dimensions(100, 100, 4, None, True) == (16, 16)


def test_video_to_webp_basic_resize_fps_trim_and_reverse(tmp_path: Path, workspace: SessionWorkspace):
    mp4_path = _make_test_mp4(tmp_path / "sample.mp4", duration=2.0, width=360, height=240, fps=15)
    info = probe_media(mp4_path)
    assert info.kind == "video"
    assert info.width == 360
    assert info.height == 240
    assert info.duration is not None and 1.8 <= info.duration <= 2.2

    opts = ConvertOptions(
        width=240,
        keep_aspect=True,
        fps=8.0,
        start_time=0.5,
        end_time=1.5,
        speed=1.25,
        reverse=True,
        quality=68,
        effort=3,
    )
    result = convert_to_webp(info, opts, workspace)
    assert os.path.isfile(result.output_path)
    assert result.width == 240
    assert result.height == 160
    assert result.frame_count > 1

    with Image.open(result.output_path) as im:
        assert im.format == "WEBP"
        assert getattr(im, "n_frames", 1) > 1
        assert im.size == (240, 160)


def test_video_to_webp_target_kb_optimizer(tmp_path: Path, workspace: SessionWorkspace):
    mp4_path = _make_test_mp4(tmp_path / "heavy.mp4", duration=2.0, width=360, height=240, fps=15)
    info = probe_media(mp4_path)

    # First measure default high quality size to ensure target is strictly smaller
    baseline = convert_to_webp(info, ConvertOptions(quality=95, effort=2), workspace)
    target_kb = max(25, int((baseline.file_size / 1024) * 0.45))

    result = convert_to_webp(
        info,
        ConvertOptions(quality=92, effort=4, target_kb=target_kb, auto_downscale=True),
        workspace,
    )
    assert result.file_size <= target_kb * 1024
    assert result.file_size < baseline.file_size


def test_video_drop_every_uses_pillow_fallback(tmp_path: Path, workspace: SessionWorkspace):
    mp4_path = _make_test_mp4(tmp_path / "drop.mp4", duration=1.2, width=200, height=120, fps=10)
    info = probe_media(mp4_path)
    result = convert_to_webp(info, ConvertOptions(drop_every=2, quality=65), workspace)
    assert result.encoder_used == "ffmpeg-pipe/libwebp"
    assert result.frame_count >= 2
    assert result.frame_count <= 8


def test_gif_to_webp_preserves_alpha_and_reoptimizes(tmp_path: Path, workspace: SessionWorkspace):
    gif_path = _make_test_gif(tmp_path / "anim.gif")
    info = probe_media(gif_path)
    assert info.kind == "gif"
    assert info.frame_count == 6
    assert info.has_alpha is True

    res = convert_to_webp(info, ConvertOptions(quality=72, effort=4, drop_every=0), workspace)
    assert os.path.isfile(res.output_path)
    with Image.open(res.output_path) as im:
        assert im.format == "WEBP"
        assert getattr(im, "n_frames", 1) == 6
        im.seek(0)
        rgba = im.convert("RGBA")
        # Corner pixel should remain transparent
        assert rgba.getpixel((0, 0))[3] == 0

    # Re-optimize the generated animated WebP at lower width & quality
    webp_info = probe_media(res.output_path)
    assert webp_info.kind == "webp"
    reopt = convert_to_webp(webp_info, ConvertOptions(width=96, keep_aspect=True, quality=35, effort=5), workspace)
    assert reopt.width == 96
    assert reopt.height == 64
    assert reopt.file_size > 0


def test_image_sequence_to_webp(tmp_path: Path, workspace: SessionWorkspace):
    paths = _make_png_sequence(tmp_path / "seq", count=4)
    info = probe_sequence(paths, default_delay_ms=120)
    assert info.kind == "sequence"
    assert info.frame_count == 4

    res = convert_to_webp(
        info,
        ConvertOptions(
            width=160,
            height=160,
            keep_aspect=False,
            fit_mode="contain",
            frame_order=[3, 2, 1, 0],
            frame_delays=[100, 150, 200, 250],
            quality=75,
        ),
        workspace,
    )
    assert res.width == 160
    assert res.height == 160
    assert res.frame_count == 4
    assert res.duration is not None and 0.65 <= res.duration <= 0.75


def test_video_speed_before_fps_filter(tmp_path: Path, workspace: SessionWorkspace):
    mp4_path = _make_test_mp4(tmp_path / "speed.mp4", duration=2.0, width=240, height=160, fps=15)
    info = probe_media(mp4_path)
    res = convert_to_webp(
        info,
        ConvertOptions(speed=2.0, fps=10.0, quality=65, effort=3),
        workspace,
    )
    # With setpts before fps: 2s / 2x = 1s timeline sampled at 10fps => ~10 frames
    assert res.frame_count is not None and 8 <= res.frame_count <= 12
    assert res.duration is not None and 0.75 <= res.duration <= 1.25


def test_video_drop_every_with_speed_no_double_speed(tmp_path: Path, workspace: SessionWorkspace):
    mp4_path = _make_test_mp4(tmp_path / "speed_drop.mp4", duration=2.0, width=200, height=120, fps=12)
    info = probe_media(mp4_path)
    res = convert_to_webp(
        info,
        ConvertOptions(speed=2.0, fps=10.0, drop_every=2, quality=60, effort=3),
        workspace,
    )
    assert res.encoder_used == "ffmpeg-pipe/libwebp"
    # Should stay ~1.0s (not 0.5s from double speed scaling)
    assert res.duration is not None and 0.7 <= res.duration <= 1.3


def test_static_png_to_webp_resize_and_lossless(tmp_path: Path, workspace: SessionWorkspace):
    png_path = tmp_path / "still.png"
    img = Image.new("RGBA", (300, 200), (40, 140, 220, 255))
    draw = ImageDraw.Draw(img)
    draw.rectangle((50, 50, 250, 150), fill=(255, 255, 255, 160))
    img.save(png_path, format="PNG")
    img.close()

    info = probe_media(str(png_path))
    assert info.kind == "image"
    assert info.is_animated is False

    res = convert_to_webp(info, ConvertOptions(width=150, keep_aspect=True, lossless=True, effort=4), workspace)
    assert res.width == 150
    assert res.height == 100
    assert res.frame_count == 1
    with Image.open(res.output_path) as out_im:
        assert out_im.format == "WEBP"
        assert out_im.size == (150, 100)


def test_gif_target_kb_and_custom_loop(tmp_path: Path, workspace: SessionWorkspace):
    gif_path = _make_test_gif(tmp_path / "loop.gif")
    info = probe_media(gif_path)
    res = convert_to_webp(
        info,
        ConvertOptions(quality=85, effort=4, loop=2, target_kb=25, auto_downscale=True),
        workspace,
    )
    assert os.path.isfile(res.output_path)
    assert res.file_size <= 25 * 1024
    with Image.open(res.output_path) as im:
        assert im.format == "WEBP"
        assert im.info.get("loop") == 2


def test_normalize_crop():
    # No crop or full frame returns None
    assert normalize_crop(360, 240, None, None, None, None) is None
    assert normalize_crop(360, 240, 0, 0, 360, 240) is None
    # Valid interior crop
    assert normalize_crop(360, 240, 80, 40, 160, 160) == (80, 40, 160, 160)
    # Out-of-bounds shifted inside source
    assert normalize_crop(360, 240, 300, 200, 120, 100) == (240, 140, 120, 100)
    # Oversized dimensions clamped to source
    assert normalize_crop(360, 240, 50, 50, 500, 500) is None
    # Minimum 16px enforced
    assert normalize_crop(360, 240, 10, 20, 4, 8) == (10, 20, 16, 16)


def test_video_crop_and_resize(tmp_path: Path, workspace: SessionWorkspace):
    mp4_path = _make_test_mp4(tmp_path / "crop.mp4", duration=1.0, width=360, height=240, fps=10)
    info = probe_media(mp4_path)
    opts = ConvertOptions(
        crop_x=80,
        crop_y=40,
        crop_w=160,
        crop_h=160,
        width=80,
        keep_aspect=True,
        quality=70,
        effort=3,
    )
    res = convert_to_webp(info, opts, workspace)
    assert res.width == 80
    assert res.height == 80
    assert res.frame_count > 1
    with Image.open(res.output_path) as im:
        assert im.format == "WEBP"
        assert im.size == (80, 80)

    # Also verify Pillow fallback path (drop_every=2)
    opts_fb = ConvertOptions(
        crop_x=80,
        crop_y=40,
        crop_w=160,
        crop_h=160,
        drop_every=2,
        quality=70,
        effort=3,
    )
    res_fb = convert_to_webp(info, opts_fb, workspace)
    assert res_fb.encoder_used == "ffmpeg-pipe/libwebp"
    assert res_fb.width == 160
    assert res_fb.height == 160


def test_gif_crop_and_sequence_crop(tmp_path: Path, workspace: SessionWorkspace):
    # Animated GIF crop (180x120 -> 100x80)
    gif_path = _make_test_gif(tmp_path / "crop_anim.gif")
    gif_info = probe_media(gif_path)
    gif_res = convert_to_webp(
        gif_info,
        ConvertOptions(crop_x=40, crop_y=20, crop_w=100, crop_h=80, quality=70, effort=3),
        workspace,
    )
    assert gif_res.width == 100
    assert gif_res.height == 80
    assert gif_res.frame_count == 6

    # Static image crop (300x200 -> 120x90)
    png_path = tmp_path / "crop_still.png"
    img = Image.new("RGBA", (300, 200), (20, 120, 220, 255))
    img.save(png_path, format="PNG")
    img.close()
    png_info = probe_media(str(png_path))
    png_res = convert_to_webp(
        png_info,
        ConvertOptions(crop_x=50, crop_y=30, crop_w=120, crop_h=90, quality=75),
        workspace,
    )
    assert png_res.width == 120
    assert png_res.height == 90
    assert png_res.frame_count == 1

    # Multi-image sequence crop (first frame 160x120 -> 80x60)
    paths = _make_png_sequence(tmp_path / "crop_seq", count=3)
    seq_info = probe_sequence(paths, default_delay_ms=100)
    seq_res = convert_to_webp(
        seq_info,
        ConvertOptions(crop_x=20, crop_y=15, crop_w=80, crop_h=60, quality=75),
        workspace,
    )
    assert seq_res.width == 80
    assert seq_res.height == 60
    assert seq_res.frame_count == 3


def test_boomerang_loop_video_and_gif(tmp_path: Path, workspace: SessionWorkspace):
    # Video boomerang via ffmpeg filter_complex: 10 frames -> 10 + 8 = 18 frames
    mp4_path = _make_test_mp4(tmp_path / "boom.mp4", duration=1.0, width=160, height=120, fps=10)
    v_info = probe_media(mp4_path)
    v_res = convert_to_webp(
        v_info,
        ConvertOptions(fps=10.0, boomerang=True, quality=70, effort=3),
        workspace,
    )
    assert v_res.output_format == "webp"
    assert v_res.frame_count >= 16 and v_res.frame_count <= 20

    # Animated GIF boomerang via Pillow: 6 frames -> 6 + 4 = 10 frames
    gif_path = _make_test_gif(tmp_path / "boom.gif")
    g_info = probe_media(gif_path)
    g_res = convert_to_webp(
        g_info,
        ConvertOptions(boomerang=True, quality=70, effort=3),
        workspace,
    )
    assert g_res.frame_count == 10


def test_gif_export_video_and_animated_source(tmp_path: Path, workspace: SessionWorkspace):
    # Video -> animated GIF with crop + resize + boomerang
    mp4_path = _make_test_mp4(tmp_path / "togif.mp4", duration=1.0, width=240, height=160, fps=10)
    v_info = probe_media(mp4_path)
    res_v = convert_to_webp(
        v_info,
        ConvertOptions(
            output_format="gif",
            crop_x=40,
            crop_y=20,
            crop_w=160,
            crop_h=120,
            width=120,
            keep_aspect=True,
            fps=8.0,
            boomerang=True,
            quality=70,
        ),
        workspace,
    )
    assert res_v.output_format == "gif"
    assert res_v.encoder_used == "ffmpeg/gif"
    assert res_v.output_path.lower().endswith(".gif")
    assert res_v.width == 120
    assert res_v.height == 90
    with Image.open(res_v.output_path) as im:
        assert im.format == "GIF"
        assert getattr(im, "n_frames", 1) > 8

    # Animated GIF -> GIF preserving transparency and frame count
    gif_path = _make_test_gif(tmp_path / "reexport.gif")
    g_info = probe_media(gif_path)
    res_g = convert_to_webp(
        g_info,
        ConvertOptions(output_format="gif", width=90, keep_aspect=True, quality=70),
        workspace,
    )
    assert res_g.output_format == "gif"
    assert res_g.encoder_used == "pillow/gif"
    assert res_g.width == 90
    assert res_g.height == 60
    assert res_g.frame_count == 6

    # Video -> GIF with drop_every uses ffmpeg+pillow/gif fallback
    res_fb = convert_to_webp(
        v_info,
        ConvertOptions(output_format="gif", drop_every=2, quality=65),
        workspace,
    )
    assert res_fb.encoder_used == "ffmpeg-pipe/gif"
    assert res_fb.output_path.lower().endswith(".gif")
    assert res_fb.frame_count >= 2


def test_convert_to_webp_respects_cancel_event(tmp_path: Path, workspace: SessionWorkspace):
    import threading

    from app.converter import ConversionCancelled

    gif_path = _make_test_gif(tmp_path / "cancel.gif")
    g_info = probe_media(gif_path)
    ev = threading.Event()
    ev.set()
    with pytest.raises(ConversionCancelled):
        convert_to_webp(g_info, ConvertOptions(quality=70), workspace, cancel_event=ev)


def _make_transparent_gif(path: Path, count: int = 10, size: tuple[int, int] = (96, 64)) -> Path:
    frames = []
    for i in range(count):
        im = Image.new("RGBA", size, (0, 0, 0, 0))
        for x in range(i * 6, min(size[0], i * 6 + 24)):
            for y in range(12, 44):
                im.putpixel((x, y), (30 + i * 20, 180, 120, 255))
        frames.append(im)
    frames[0].save(
        path,
        format="GIF",
        save_all=True,
        append_images=frames[1:],
        duration=[70 + (i % 3) * 10 for i in range(count)],
        loop=0,
        transparency=0,
        disposal=2,
    )
    return path


def test_parallel_webp_mux_preserves_alpha_durations_and_loop(tmp_path: Path, workspace: SessionWorkspace):
    gif_path = _make_transparent_gif(tmp_path / "par_alpha.gif", count=10)
    info = probe_media(gif_path)
    res = convert_to_webp(
        info,
        ConvertOptions(output_format="webp", quality=75, effort=4, loop=3, width=64, keep_aspect=True),
        workspace,
    )
    assert res.frame_count == 10
    assert res.width == 64
    with Image.open(res.output_path) as im:
        assert im.format == "WEBP"
        assert getattr(im, "n_frames", 1) == 10
        assert im.info.get("loop") == 3
        im.seek(0)
        px = im.convert("RGBA").getpixel((0, 0))
        assert px[3] < 20  # Top-left corner stays transparent


def test_parallel_gif_quantize_preserves_alpha_and_frames(tmp_path: Path, workspace: SessionWorkspace):
    gif_path = _make_transparent_gif(tmp_path / "par_gif.gif", count=10)
    info = probe_media(gif_path)
    res = convert_to_webp(
        info,
        ConvertOptions(output_format="gif", quality=70, width=64, keep_aspect=True),
        workspace,
    )
    assert res.output_format == "gif"
    assert res.frame_count == 10
    assert res.width == 64
    with Image.open(res.output_path) as im:
        assert im.format == "GIF"
        assert getattr(im, "n_frames", 1) == 10
        im.seek(0)
        px = im.convert("RGBA").getpixel((0, 0))
        assert px[3] < 20


def test_discord_full_nitro_target_kb_not_clamped():
    opts = ConvertOptions.from_dict({"target_kb": 972800, "target_label": "1 GB (Full Nitro)"})
    assert opts.target_kb == 972800
    assert opts.target_label == "1 GB (Full Nitro)"

    from app.paths import DISCORD_TIERS

    assert DISCORD_TIERS["free"]["target_kb"] * 1024 < 20_000_000
    assert DISCORD_TIERS["nitro_basic"]["target_kb"] * 1024 < 50_000_000
    assert DISCORD_TIERS["nitro"]["target_kb"] * 1024 < 1_000_000_000


def test_smart_target_kb_optimization_fits_tight_budget(tmp_path: Path, workspace: SessionWorkspace):
    # Noisy MP4 ensures pass-1 at high quality exceeds a tight target budget
    mp4_path = _make_test_mp4(tmp_path / "opt_limit.mp4", duration=1.5, width=480, height=320, fps=15)
    info = probe_media(mp4_path)

    # Fast pass-1 hit when budget is generous
    big = convert_to_webp(
        info,
        ConvertOptions(quality=75, effort=4, target_kb=19456, target_label="20 MB (Non-Nitro)"),
        workspace,
    )
    assert os.path.isfile(big.output_path)
    assert big.file_size <= 19456 * 1024
    assert big.used_scale_factor == 1.0

    # Multi-stage smart optimizer hits a very tight target
    tight = convert_to_webp(
        info,
        ConvertOptions(quality=90, effort=4, target_kb=20, target_label="20 KB (Test)", auto_downscale=True),
        workspace,
    )
    assert os.path.isfile(tight.output_path)
    assert tight.file_size <= 20 * 1024


def test_emote_stretch_to_fit_and_fit_modes(tmp_path: Path, workspace: SessionWorkspace):
    # Static square image stretched to 312x128
    png_path = tmp_path / "sq.png"
    Image.new("RGBA", (200, 200), (60, 180, 90, 255)).save(png_path, format="PNG")
    p_info = probe_media(str(png_path))
    p_res = convert_to_webp(
        p_info,
        ConvertOptions(width=312, height=128, keep_aspect=False, fit_mode="stretch", quality=85),
        workspace,
    )
    assert (p_res.width, p_res.height) == (312, 128)

    # Animated GIF stretched to 312x128
    gif_path = _make_test_gif(tmp_path / "wide_gif.gif")
    g_info = probe_media(gif_path)
    g_res = convert_to_webp(
        g_info,
        ConvertOptions(width=312, height=128, keep_aspect=False, fit_mode="stretch", quality=80),
        workspace,
    )
    assert (g_res.width, g_res.height) == (312, 128)

    # Video stretched to 312x128 (with setsar=1) + contain/cover to 128x128
    mp4_path = _make_test_mp4(tmp_path / "emote_vid.mp4", duration=0.8, width=240, height=160, fps=10)
    v_info = probe_media(mp4_path)
    for mode, dims in (("stretch", (312, 128)), ("contain", (128, 128)), ("cover", (128, 128))):
        v_res = convert_to_webp(
            v_info,
            ConvertOptions(width=dims[0], height=dims[1], keep_aspect=False, fit_mode=mode, quality=75, effort=3),
            workspace,
        )
        assert (v_res.width, v_res.height) == dims


def test_max_frames_cap(tmp_path: Path, workspace: SessionWorkspace):
    gif_path = tmp_path / "many.gif"
    frames = [Image.new("RGB", (64, 64), (i * 12 % 255, 80, 160)) for i in range(20)]
    frames[0].save(gif_path, save_all=True, append_images=frames[1:], duration=50, loop=0)
    for f in frames:
        f.close()
    info = probe_media(str(gif_path))
    res = convert_to_webp(
        info,
        ConvertOptions(width=128, height=128, keep_aspect=False, fit_mode="stretch", max_frames=8, quality=75),
        workspace,
    )
    assert res.frame_count <= 8
    assert res.width == 128 and res.height == 128
    assert res.duration is not None and 0.7 <= res.duration <= 1.3


def test_fast_header_probes_match_pillow(tmp_path: Path):
    from app.media_info import _probe_gif_fast, _probe_webp_fast

    # Static opaque WebP
    s_webp = tmp_path / "static_opaque.webp"
    Image.new("RGB", (97, 63), (20, 180, 90)).save(s_webp, format="WEBP", quality=80)
    fw = _probe_webp_fast(str(s_webp))
    assert fw is not None
    assert (fw.width, fw.height, fw.frame_count, fw.is_animated, fw.has_alpha) == (97, 63, 1, False, False)

    # Static alpha WebP
    a_webp = tmp_path / "static_alpha.webp"
    Image.new("RGBA", (64, 48), (20, 180, 90, 128)).save(a_webp, format="WEBP", lossless=True)
    fa = _probe_webp_fast(str(a_webp))
    assert fa is not None
    assert (fa.width, fa.height, fa.frame_count, fa.is_animated, fa.has_alpha) == (64, 48, 1, False, True)

    # Animated WebP (5 frames, variable delays)
    anim_webp = tmp_path / "anim.webp"
    wframes = [Image.new("RGBA", (80, 60), (i * 45, 100, 200, 255)) for i in range(5)]
    wframes[0].save(anim_webp, format="WEBP", save_all=True, append_images=wframes[1:], duration=[40, 60, 80, 50, 70], loop=0)
    for f in wframes:
        f.close()
    fan = _probe_webp_fast(str(anim_webp))
    assert fan is not None
    assert (fan.width, fan.height, fan.frame_count, fan.is_animated) == (80, 60, 5, True)
    assert fan.duration == pytest.approx(0.3, abs=0.02)

    # Animated GIF (4 frames, 50ms each)
    anim_gif = tmp_path / "anim.gif"
    gframes = [Image.new("RGB", (72, 54), (i * 50, 80, 180)) for i in range(4)]
    gframes[0].save(anim_gif, format="GIF", save_all=True, append_images=gframes[1:], duration=50, loop=0)
    for f in gframes:
        f.close()
    fg = _probe_gif_fast(str(anim_gif))
    assert fg is not None
    assert (fg.width, fg.height, fg.frame_count, fg.is_animated) == (72, 54, 4, True)
    assert fg.duration == pytest.approx(0.2, abs=0.02)


def test_lossless_webp_riff_trim_multi_and_single(tmp_path: Path):
    from app.converter import _save_pillow_webp
    from app.library import LibraryManager, _try_slice_webp_lossless

    src = tmp_path / "indep.webp"
    colors = [(220, 40, 40), (40, 220, 40), (40, 40, 220), (220, 220, 40), (220, 40, 220)]
    frames = [Image.new("RGB", (64, 48), c) for c in colors]
    try:
        _save_pillow_webp(frames, [50, 60, 70, 80, 90], str(src), quality=90, effort=3, lossless=False, loop=0)
    finally:
        for f in frames:
            f.close()

    # Multi-frame lossless slice (frames 1..3 => green, blue, yellow)
    sliced = _try_slice_webp_lossless(src, 1, 3)
    assert sliced is not None
    out_multi = tmp_path / "multi.webp"
    out_multi.write_bytes(sliced)
    info = probe_media(str(out_multi))
    assert info.frame_count == 3
    assert (info.width, info.height) == (64, 48)
    assert info.duration == pytest.approx(0.21, abs=0.01)

    # Single-frame lossless slice via LibraryManager.trim_item
    lib = LibraryManager(lambda: tmp_path / "lib")
    saved = lib.save_webp(str(src), "clip")
    trimmed = lib.trim_item(saved["item"]["rel_path"], 2, 2, replace=False, new_name="single")
    assert trimmed["item"]["frame_count"] == 1
    assert not trimmed["item"]["is_animated"]
    assert (trimmed["item"]["width"], trimmed["item"]["height"]) == (64, 48)


def test_rawvideo_pipe_video_to_webp_parity(tmp_path: Path, workspace: SessionWorkspace):
    mp4_path = _make_test_mp4(tmp_path / "pipe.mp4", duration=1.0, width=320, height=240, fps=15)
    v_info = probe_media(mp4_path)

    res_std = convert_to_webp(
        v_info,
        ConvertOptions(width=200, fps=10, quality=75, effort=4),
        workspace,
    )
    assert res_std.encoder_used == "ffmpeg-pipe/libwebp"
    assert (res_std.width, res_std.height) == (200, 150)
    assert 8 <= res_std.frame_count <= 12

    res_odd = convert_to_webp(
        v_info,
        ConvertOptions(width=199, height=133, keep_aspect=False, fit_mode="contain", quality=75, effort=4),
        workspace,
    )
    assert (res_odd.width, res_odd.height) == (199, 133)
    assert res_odd.frame_count >= 5


def test_target_kb_ram_guard_streaming_fallback(tmp_path: Path, workspace: SessionWorkspace, monkeypatch):
    import app.converter as conv

    mp4_path = _make_test_mp4(tmp_path / "guard.mp4", duration=1.5, width=320, height=240, fps=12)
    info = probe_media(mp4_path)
    est = conv._estimate_raw_cache_bytes(info, ConvertOptions(width=320, fps=12), 320, 240)
    assert est > 1_000_000

    # Force streaming fallback by lowering RAM ceiling to 1 KB
    monkeypatch.setattr(conv, "_MAX_OPT_CACHE_BYTES", 1024)
    baseline = convert_to_webp(info, ConvertOptions(quality=90, effort=2), workspace)
    target_kb = max(20, int((baseline.file_size / 1024) * 0.55))
    res = convert_to_webp(
        info,
        ConvertOptions(quality=90, effort=4, target_kb=target_kb),
        workspace,
    )
    assert os.path.isfile(res.output_path)
    assert res.file_size <= target_kb * 1024
    assert res.frame_count > 1
