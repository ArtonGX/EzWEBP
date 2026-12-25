"""Unit tests for app.library.LibraryManager."""

from __future__ import annotations

import os
import time
from pathlib import Path

import pytest
from PIL import Image

from app.library import LibraryManager, sanitize_file_stem, sanitize_folder_name


def _make_webp(path: Path, size: tuple[int, int] = (64, 48), color: tuple[int, int, int] = (200, 60, 60)) -> str:
    img = Image.new("RGB", size, color)
    img.save(path, format="WEBP", quality=75)
    img.close()
    return str(path)


@pytest.fixture()
def lib(tmp_path: Path):
    root = tmp_path / "EzWEBP_Lib"
    return LibraryManager(lambda: root)


def test_sanitize_names():
    assert sanitize_folder_name("  Reactions  ") == "Reactions"
    assert sanitize_folder_name("my-memes_2026") == "my-memes_2026"
    with pytest.raises(ValueError):
        sanitize_folder_name("../escape")
    with pytest.raises(ValueError):
        sanitize_folder_name("a/b")
    with pytest.raises(ValueError):
        sanitize_folder_name("CON")
    assert sanitize_file_stem("cool_clip.webp") == "cool_clip"
    assert sanitize_file_stem("bad:name*clip?") == "bad_name_clip_"


def test_folder_crud_and_keep_files(lib: LibraryManager, tmp_path: Path):
    src = _make_webp(tmp_path / "sample.webp")

    # Create folders
    f1 = lib.create_folder("Reactions")
    assert f1["name"] == "Reactions"
    lib.create_folder("Memes")
    with pytest.raises(ValueError):
        lib.create_folder("Reactions")

    # Save inside folder
    saved = lib.save_webp(src, "laugh", folder="Reactions")
    assert saved["item"]["folder"] == "Reactions"
    assert saved["item"]["name"] == "laugh.webp"

    # Rename folder
    renamed = lib.rename_folder("Reactions", "Funny")
    assert renamed["name"] == "Funny"
    assert renamed["count"] == 1

    # Delete folder keeping files -> moved to Unsorted root
    res = lib.delete_folder("Funny", keep_files=True)
    assert res["moved_files"] == 1
    root_items = lib.list_items(folder="")
    assert len(root_items) == 1
    assert root_items[0]["name"] == "laugh.webp"

    # Save into Memes and delete folder with keep_files=False
    lib.save_webp(src, "gone", folder="Memes")
    res2 = lib.delete_folder("Memes", keep_files=False)
    assert res2["deleted_files"] == 1
    meta = lib.list_folders()
    assert meta["folders"] == []
    assert meta["root_count"] == 1


def test_item_list_search_sort_rename_move_delete(lib: LibraryManager, tmp_path: Path):
    w_small = _make_webp(tmp_path / "s.webp", size=(32, 32), color=(0, 0, 0))
    w_large = _make_webp(tmp_path / "l.webp", size=(256, 256), color=(255, 120, 40))

    lib.create_folder("Cats")
    s1 = lib.save_webp(w_small, "alpha_tiny", folder="")
    # Ensure distinct mtime for ordering
    future = time.time() + 10
    os.utime(s1["saved_path"], (future - 5, future - 5))
    s2 = lib.save_webp(w_large, "beta_big", folder="Cats")
    os.utime(s2["saved_path"], (future, future))

    # All / Unsorted / Folder views
    assert len(lib.list_items("__all__")) == 2
    assert [i["name"] for i in lib.list_items("")] == ["alpha_tiny.webp"]
    assert [i["name"] for i in lib.list_items("Cats")] == ["beta_big.webp"]

    # Search & Sort
    assert len(lib.list_items("__all__", query="cat")) == 1
    assert [i["name"] for i in lib.list_items("__all__", sort="smallest")] == ["alpha_tiny.webp", "beta_big.webp"]
    assert [i["name"] for i in lib.list_items("__all__", sort="largest")] == ["beta_big.webp", "alpha_tiny.webp"]
    assert [i["name"] for i in lib.list_items("__all__", sort="name")] == ["alpha_tiny.webp", "beta_big.webp"]
    assert [i["name"] for i in lib.list_items("__all__", sort="newest")] == ["beta_big.webp", "alpha_tiny.webp"]

    # Rename
    ren = lib.rename_item("alpha_tiny.webp", "gamma_renamed")
    assert ren["name"] == "gamma_renamed.webp"

    # Move into Cats
    moved = lib.move_item("gamma_renamed.webp", "Cats")
    assert moved["folder"] == "Cats"
    assert moved["rel_path"] == "Cats/gamma_renamed.webp"

    # Path traversal protection
    with pytest.raises(ValueError):
        lib.resolve_item_path("../outside.webp")

    # Delete
    assert lib.delete_item("Cats/gamma_renamed.webp") is True
    assert len(lib.list_items("Cats")) == 1


def _make_anim_webp(path: Path, frame_count: int = 8) -> str:
    frames = []
    durations = [60 + i * 10 for i in range(frame_count)]
    for i in range(frame_count):
        frames.append(Image.new("RGBA", (64, 48), (30 * i % 255, 80, 180, 255)))
    frames[0].save(
        path,
        format="WEBP",
        save_all=True,
        append_images=frames[1:],
        duration=durations,
        loop=0,
        quality=75,
        method=4,
    )
    for f in frames:
        f.close()
    return str(path)


def test_inspect_render_and_trim_item(lib: LibraryManager, tmp_path: Path):
    src = _make_anim_webp(tmp_path / "anim.webp", frame_count=8)
    saved = lib.save_webp(src, "loop_clip", folder="")
    rel = saved["item"]["rel_path"]

    meta = lib.inspect_item_frames(rel)
    assert meta["frame_count"] == 8
    assert len(meta["durations_ms"]) == 8
    assert meta["durations_ms"][0] == 60
    assert meta["durations_ms"][7] == 130
    assert len(meta["filmstrip_indices"]) == 8

    # Render single thumbnail frame
    thumb_bytes = lib.render_item_frame(rel, 3, max_dim=40)
    assert thumb_bytes[:4] == b"RIFF"

    # Trim as copy [2..5] -> 4 frames with durations [80, 90, 100, 110]
    copy_res = lib.trim_item(rel, start_frame=2, end_frame=5, replace=False, new_name="clip_short")
    assert copy_res["item"]["name"] == "clip_short.webp"
    copy_meta = lib.inspect_item_frames(copy_res["item"]["rel_path"])
    assert copy_meta["frame_count"] == 4
    assert copy_meta["durations_ms"] == [80, 90, 100, 110]

    # Original unchanged
    assert lib.inspect_item_frames(rel)["frame_count"] == 8

    # Trim replacing original [1..3] -> 3 frames
    rep_res = lib.trim_item(rel, start_frame=1, end_frame=3, replace=True)
    assert rep_res["item"]["rel_path"] == rel
    rep_meta = lib.inspect_item_frames(rel)
    assert rep_meta["frame_count"] == 3
    assert rep_meta["durations_ms"] == [70, 80, 90]

    # Out-of-range validation
    with pytest.raises(ValueError):
        lib.trim_item(rel, start_frame=2, end_frame=1, replace=False)


def test_build_dropfiles_payload(tmp_path: Path):
    import struct
    from app.clipboard import build_dropfiles_payload

    target = tmp_path / "discord_meme.webp"
    target.write_bytes(b"RIFF")
    payload = build_dropfiles_payload(str(target))
    # 20-byte DROPFILES header: pFiles=20, x=0, y=0, fNC=0, fWide=1
    p_files, x, y, f_nc, f_wide = struct.unpack_from("<IiiII", payload, 0)
    assert (p_files, x, y, f_nc, f_wide) == (20, 0, 0, 0, 1)
    assert payload.endswith(b"\x00\x00\x00\x00")
    decoded = payload[20:-4].decode("utf-16-le")
    assert decoded == str(target.resolve())


def test_batch_move_create_folder_and_batch_delete(lib: LibraryManager, tmp_path: Path):
    src1 = _make_webp(tmp_path / "a.webp", color=(255, 0, 0))
    src2 = _make_webp(tmp_path / "b.webp", color=(0, 255, 0))
    src3 = _make_webp(tmp_path / "c.webp", color=(0, 0, 255))

    s1 = lib.save_webp(src1, "one", folder="")
    s2 = lib.save_webp(src2, "two", folder="")
    s3 = lib.save_webp(src3, "three", folder="")

    # Create brand-new folder during batch move
    res = lib.move_items(
        [s1["item"]["rel_path"], s2["item"]["rel_path"]],
        target_folder="Favorites",
        create_if_missing=True,
    )
    assert res["moved_count"] == 2
    assert res["target_folder"] == "Favorites"
    assert len(lib.list_items("Favorites")) == 2
    assert len(lib.list_items("")) == 1

    # Batch delete moved items
    del_res = lib.delete_items([it["rel_path"] for it in res["items"]])
    assert del_res["deleted_count"] == 2
    assert len(lib.list_items("Favorites")) == 0
    assert [i["name"] for i in lib.list_items("")] == [s3["item"]["name"]]


def test_library_edge_cases(lib: LibraryManager, tmp_path: Path):
    src = _make_anim_webp(tmp_path / "edge.webp", frame_count=5)
    s1 = lib.save_webp(src, "alpha", folder="")
    s2 = lib.save_webp(src, "beta", folder="")

    # Duplicate rename conflict must raise ValueError
    with pytest.raises(ValueError):
        lib.rename_item(s2["item"]["rel_path"], "alpha")

    # Moving to same folder is a safe no-op
    same = lib.move_item(s1["item"]["rel_path"], "")
    assert same["rel_path"] == s1["item"]["rel_path"]

    # Deleting missing item raises FileNotFoundError
    with pytest.raises(FileNotFoundError):
        lib.delete_item("does_not_exist.webp")

    # Single-frame trim slice [2..2] produces a valid 1-frame static WebP
    single = lib.trim_item(s1["item"]["rel_path"], start_frame=2, end_frame=2, replace=False, new_name="still_cut")
    single_meta = lib.inspect_item_frames(single["item"]["rel_path"])
    assert single_meta["frame_count"] == 1


def test_replace_webp_atomic(lib: LibraryManager, tmp_path: Path):
    orig = _make_webp(tmp_path / "orig.webp", size=(120, 90), color=(200, 40, 40))
    replacement = _make_webp(tmp_path / "new.webp", size=(64, 48), color=(40, 180, 90))
    saved = lib.save_webp(orig, "target", folder="Clips")
    rel = saved["item"]["rel_path"]

    res = lib.replace_webp(rel, replacement)
    assert res["item"]["rel_path"] == rel
    assert res["item"]["width"] == 64
    assert res["item"]["height"] == 48

    # Ensure no leftover temporary .replace_* files remain
    folder_path = Path(res["saved_path"]).parent
    leftover = [p.name for p in folder_path.iterdir() if p.name.startswith(".replace_")]
    assert leftover == []
    assert len(lib.list_items("Clips")) == 1


def test_gif_library_crud_trim_replace_and_thumb_cache(lib: LibraryManager, tmp_path: Path):
    gif_src = tmp_path / "loop.gif"
    frames = [Image.new("RGBA", (80, 60), (40 * i % 255, 120, 200, 255)) for i in range(5)]
    frames[0].save(
        gif_src,
        format="GIF",
        save_all=True,
        append_images=frames[1:],
        duration=[90, 90, 90, 90, 90],
        loop=0,
    )
    for f in frames:
        f.close()

    saved = lib.save_webp(str(gif_src), "my_gif.gif", folder="Gifs")
    assert saved["item"]["name"] == "my_gif.gif"
    assert saved["item"]["format"] == "gif"
    rel = saved["item"]["rel_path"]

    # Rename preserves .gif extension
    ren = lib.rename_item(rel, "cool_gif")
    assert ren["name"] == "cool_gif.gif"
    rel = ren["rel_path"]

    # Inspect frames and render cached card thumbnail
    meta = lib.inspect_item_frames(rel)
    assert meta["format"] == "gif"
    assert meta["frame_count"] == 5

    b1 = lib.render_item_frame(rel, 0, max_dim=420)
    b2 = lib.render_item_frame(rel, 0, max_dim=420)
    assert b1 == b2
    assert b1[:4] == b"RIFF"

    # Trim GIF as copy
    tr = lib.trim_item(rel, start_frame=1, end_frame=3, replace=False, new_name="short_gif")
    assert tr["item"]["name"] == "short_gif.gif"
    assert lib.inspect_item_frames(tr["item"]["rel_path"])["frame_count"] == 3

    # Replacing .gif with .webp switches extension cleanly and removes old file
    webp_rep = _make_webp(tmp_path / "converted.webp", size=(64, 48), color=(20, 200, 80))
    rep = lib.replace_webp(rel, webp_rep)
    assert rep["item"]["name"] == "cool_gif.webp"
    assert rep["item"]["format"] == "webp"
    names = {i["name"] for i in lib.list_items("Gifs")}
    assert names == {"cool_gif.webp", "short_gif.gif"}


def test_favorites_toggle_sync_on_rename_move_delete_and_folder_ops(lib: LibraryManager, tmp_path: Path):
    w1 = _make_webp(tmp_path / "f1.webp", color=(255, 80, 40))
    w2 = _make_webp(tmp_path / "f2.webp", color=(40, 180, 255))
    lib.create_folder("React")
    s1 = lib.save_webp(w1, "star_one", folder="React")
    s2 = lib.save_webp(w2, "star_two", folder="")

    # Star both items
    t1 = lib.toggle_favorite(s1["item"]["rel_path"])
    assert t1["favorite"] is True
    assert t1["favorites_count"] == 1
    lib.toggle_favorite(s2["item"]["rel_path"])
    assert lib.list_folders()["favorites_count"] == 2
    assert len(lib.list_items("__favorites__")) == 2

    # Rename item preserves favorite flag
    r1 = lib.rename_item(s1["item"]["rel_path"], "star_renamed")
    assert r1["rel_path"] == "React/star_renamed.webp"
    fav_rels = {it["rel_path"] for it in lib.list_items("__favorites__")}
    assert "React/star_renamed.webp" in fav_rels

    # Rename folder remaps favorite path
    lib.rename_folder("React", "Memes")
    fav_rels = {it["rel_path"] for it in lib.list_items("__favorites__")}
    assert "Memes/star_renamed.webp" in fav_rels

    # Delete folder with keep_files=True moves favorite to root
    lib.delete_folder("Memes", keep_files=True)
    fav_rels = {it["rel_path"] for it in lib.list_items("__favorites__")}
    assert "star_renamed.webp" in fav_rels

    # Delete item removes it from favorites
    lib.delete_item("star_renamed.webp")
    assert lib.list_folders()["favorites_count"] == 1

    # Unstar remaining item
    t2 = lib.toggle_favorite(s2["item"]["rel_path"])
    assert t2["favorite"] is False
    assert lib.list_folders()["favorites_count"] == 0
