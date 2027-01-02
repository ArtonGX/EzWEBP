"""End-to-end API and Range-streaming tests for app.server."""

from __future__ import annotations

import io
import time
from pathlib import Path

import pytest
import requests
from PIL import Image

from app import __version__
from app.paths import AppSettings, SessionWorkspace
from app.server import LocalMediaServer


@pytest.fixture()
def server(tmp_path: Path):
    ws = SessionWorkspace(register_atexit=False)
    saves = tmp_path / "saves"
    lib_dir = tmp_path / "library"
    saves.mkdir(parents=True, exist_ok=True)
    lib_dir.mkdir(parents=True, exist_ok=True)
    settings = AppSettings(
        theme="light",
        cookies_browser="",
        save_dir=str(saves),
        library_dir=str(lib_dir),
        default_save_target="custom",
        _config_path=tmp_path / "settings.json",
    )
    srv = LocalMediaServer(host="127.0.0.1", port=0, desktop_mode=False, workspace=ws, settings=settings)
    srv.start()
    yield srv
    srv.stop()
    ws.cleanup()


def _make_gif_bytes() -> bytes:
    buf = io.BytesIO()
    frames = [
        Image.new("RGB", (120, 80), (200, 40, 40)),
        Image.new("RGB", (120, 80), (40, 120, 220)),
        Image.new("RGB", (120, 80), (40, 200, 100)),
    ]
    frames[0].save(buf, format="GIF", save_all=True, append_images=frames[1:], duration=100, loop=0)
    for f in frames:
        f.close()
    return buf.getvalue()


def test_static_assets_served(server: LocalMediaServer):
    for asset, needle in [
        ("/", "EzWEBP"),
        ("/styles.css", "--primary"),
        ("/app.js", "handleConvert"),
        ("/logo.svg", "<svg"),
    ]:
        r = requests.get(f"{server.url.rstrip('/')}{asset}", timeout=5)
        assert r.status_code == 200
        assert needle in r.text


def test_upload_convert_poll_range_and_quicksave(server: LocalMediaServer, tmp_path: Path):
    base = server.url.rstrip("/")

    # Initial state
    st = requests.get(f"{base}/api/state", timeout=5)
    assert st.status_code == 200
    assert st.json()["source"] is None
    assert st.json()["capabilities"]["ffmpeg"] is True

    # Upload multipart GIF
    gif_bytes = _make_gif_bytes()
    up = requests.post(
        f"{base}/api/upload",
        files={"files": ("clip.gif", gif_bytes, "image/gif")},
        timeout=10,
    )
    assert up.status_code == 200
    up_data = up.json()
    assert up_data["source"]["kind"] == "gif"
    assert up_data["source"]["frame_count"] == 3

    # HTTP Range request on /media/source
    rng = requests.get(f"{base}/media/source", headers={"Range": "bytes=0-127"}, timeout=5)
    assert rng.status_code == 206
    assert rng.headers["Accept-Ranges"] == "bytes"
    assert rng.headers["Content-Range"].startswith("bytes 0-127/")
    assert len(rng.content) == 128

    # Convert asynchronously
    conv = requests.post(
        f"{base}/api/convert",
        json={"width": 80, "keep_aspect": True, "quality": 70, "effort": 3},
        timeout=5,
    )
    assert conv.status_code == 202
    job_id = conv.json()["job_id"]

    deadline = time.time() + 15
    final_job = None
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            final_job = j
            break
        time.sleep(0.1)

    assert final_job is not None
    assert final_job["status"] == "done", final_job
    out_meta = final_job["result"]["output"]
    assert out_meta["width"] == 80
    assert out_meta["file_size"] > 0

    # Fetch converted WebP output
    out_resp = requests.get(f"{base}/media/output?download=1", timeout=5)
    assert out_resp.status_code == 200
    assert out_resp.headers["Content-Type"] == "image/webp"
    assert "attachment" in out_resp.headers.get("Content-Disposition", "")
    with Image.open(io.BytesIO(out_resp.content)) as im:
        assert im.format == "WEBP"
        assert im.size == (80, 53)

    # Quick save
    qs = requests.post(f"{base}/api/quick-save", timeout=5)
    assert qs.status_code == 200
    saved_path = Path(qs.json()["saved_path"])
    assert saved_path.is_file()
    assert saved_path.suffix == ".webp"

    # Load local file path
    local_gif = tmp_path / "local.gif"
    local_gif.write_bytes(gif_bytes)
    ld = requests.post(f"{base}/api/load-local", json={"paths": [str(local_gif)]}, timeout=5)
    assert ld.status_code == 200
    assert ld.json()["source"]["filename"] == "local.gif"

    # Clear workspace
    cl = requests.post(f"{base}/api/clear", timeout=5)
    assert cl.status_code == 200
    assert cl.json()["source"] is None


def test_default_theme_is_dark():
    assert AppSettings().theme == "dark"


def test_settings_respects_custom_config_path(tmp_path: Path):
    import json

    cfg = tmp_path / "custom_settings.json"
    s = AppSettings(_config_path=cfg)
    s.update({"theme": "dark", "filename_prefix": "demo"})
    assert cfg.is_file()
    raw = json.loads(cfg.read_text(encoding="utf-8"))
    assert "_config_path" not in raw
    assert raw["theme"] == "dark"
    assert raw["filename_prefix"] == "demo"


def test_output_rename_on_quicksave_and_download(server: LocalMediaServer):
    base = server.url.rstrip("/")
    gif_bytes = _make_gif_bytes()
    up = requests.post(
        f"{base}/api/upload",
        files={"files": ("orig.gif", gif_bytes, "image/gif")},
        timeout=10,
    )
    assert up.status_code == 200

    conv = requests.post(
        f"{base}/api/convert",
        json={"quality": 70, "effort": 2},
        timeout=5,
    )
    assert conv.status_code == 202
    job_id = conv.json()["job_id"]
    deadline = time.time() + 15
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            assert j["status"] == "done"
            break
        time.sleep(0.1)

    # Quick save with custom name (without extension)
    qs1 = requests.post(f"{base}/api/quick-save", json={"filename": "my_cool_clip"}, timeout=5)
    assert qs1.status_code == 200
    p1 = Path(qs1.json()["saved_path"])
    assert p1.is_file()
    assert p1.name == "my_cool_clip.webp"

    # Quick save with explicit .webp suffix should not double-extend
    qs2 = requests.post(f"{base}/api/quick-save", json={"filename": "my_cool_clip_2.webp"}, timeout=5)
    assert qs2.status_code == 200
    p2 = Path(qs2.json()["saved_path"])
    assert p2.is_file()
    assert p2.name == "my_cool_clip_2.webp"

    # Browser download endpoint respects ?name=
    dl = requests.get(f"{base}/media/output?download=1&name=renamed_anim.webp", timeout=5)
    assert dl.status_code == 200
    assert 'filename="renamed_anim.webp"' in dl.headers.get("Content-Disposition", "")


def test_library_endpoints_and_auto_save_settings(server: LocalMediaServer):
    base = server.url.rstrip("/")

    # Create folder & configure default saving to Library + auto-save + prefix naming
    f_resp = requests.post(f"{base}/api/library/folders", json={"name": "Reactions"}, timeout=5)
    assert f_resp.status_code == 201
    assert f_resp.json()["folder"]["name"] == "Reactions"

    s_resp = requests.post(
        f"{base}/api/settings",
        json={
            "default_save_target": "library",
            "default_library_folder": "Reactions",
            "auto_save_on_convert": True,
            "filename_mode": "prefix",
            "filename_prefix": "clip",
        },
        timeout=5,
    )
    assert s_resp.status_code == 200
    assert s_resp.json()["settings"]["default_save_target"] == "library"
    assert s_resp.json()["suggested_name"].startswith("clip_")

    # Upload GIF & convert -> should auto-save into Library/Reactions
    up = requests.post(
        f"{base}/api/upload",
        files={"files": ("auto.gif", _make_gif_bytes(), "image/gif")},
        timeout=10,
    )
    assert up.status_code == 200

    conv = requests.post(f"{base}/api/convert", json={"quality": 70, "effort": 2}, timeout=5)
    assert conv.status_code == 202
    job_id = conv.json()["job_id"]
    deadline = time.time() + 15
    final = None
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            final = j
            break
        time.sleep(0.1)
    assert final and final["status"] == "done"
    assert final["result"]["last_auto_saved"]["destination"] == "library"
    assert final["result"]["last_auto_saved"]["folder"] == "Reactions"

    # List library items & fetch via /media/library/
    lib = requests.get(f"{base}/api/library?folder=Reactions", timeout=5).json()
    assert len(lib["items"]) == 1
    rel_path = lib["items"][0]["rel_path"]
    media_resp = requests.get(f"{base}/media/library/{rel_path}", timeout=5)
    assert media_resp.status_code == 200
    assert media_resp.headers["Content-Type"] == "image/webp"

    # Rename item, move to Unsorted, load back into Converter, then delete
    ren = requests.post(
        f"{base}/api/library/items/rename",
        json={"rel_path": rel_path, "new_name": "fav_react"},
        timeout=5,
    )
    assert ren.status_code == 200
    new_rel = ren.json()["item"]["rel_path"]
    assert new_rel == "Reactions/fav_react.webp"

    mv = requests.post(
        f"{base}/api/library/items/move",
        json={"rel_path": new_rel, "target_folder": ""},
        timeout=5,
    )
    assert mv.status_code == 200
    assert mv.json()["item"]["rel_path"] == "fav_react.webp"

    op = requests.post(
        f"{base}/api/library/items/open",
        json={"rel_path": "fav_react.webp"},
        timeout=5,
    )
    assert op.status_code == 200
    assert op.json()["source"]["kind"] == "webp"

    dl_item = requests.post(
        f"{base}/api/library/items/delete",
        json={"rel_path": "fav_react.webp"},
        timeout=5,
    )
    assert dl_item.status_code == 200
    assert len(requests.get(f"{base}/api/library", timeout=5).json()["items"]) == 0


def test_tutorial_flag_trim_endpoints_and_dual_save_destinations(server: LocalMediaServer):
    base = server.url.rstrip("/")

    # Tutorial defaults to False and persists True
    assert requests.get(f"{base}/api/state", timeout=5).json()["settings"]["has_seen_tutorial"] is False
    upd = requests.post(f"{base}/api/settings", json={"has_seen_tutorial": True}, timeout=5)
    assert upd.status_code == 200
    assert upd.json()["settings"]["has_seen_tutorial"] is True

    # Upload 3-frame GIF, convert, save to BOTH Library and Custom folder separately
    up = requests.post(
        f"{base}/api/upload",
        files={"files": ("trimme.gif", _make_gif_bytes(), "image/gif")},
        timeout=10,
    )
    assert up.status_code == 200
    conv = requests.post(f"{base}/api/convert", json={"quality": 70, "effort": 2}, timeout=5)
    job_id = conv.json()["job_id"]
    deadline = time.time() + 15
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            assert j["status"] == "done"
            break
        time.sleep(0.1)

    r_lib = requests.post(
        f"{base}/api/quick-save",
        json={"filename": "in_lib", "destination": "library", "folder": ""},
        timeout=5,
    )
    assert r_lib.status_code == 200
    assert r_lib.json()["destination"] == "library"
    rel = r_lib.json()["item"]["rel_path"]

    r_cust = requests.post(
        f"{base}/api/quick-save",
        json={"filename": "in_custom", "destination": "custom"},
        timeout=5,
    )
    assert r_cust.status_code == 200
    assert r_cust.json()["destination"] == "custom"
    assert Path(r_cust.json()["saved_path"]).is_file()

    # Inspect frames & fetch frame 0 thumbnail
    frames_meta = requests.get(f"{base}/api/library/items/frames", params={"rel_path": rel}, timeout=5)
    assert frames_meta.status_code == 200
    assert frames_meta.json()["frame_count"] == 3

    fr = requests.get(f"{base}/media/library-frame/0", params={"rel_path": rel, "thumb": "1"}, timeout=5)
    assert fr.status_code == 200
    assert fr.headers["Content-Type"] == "image/webp"

    # Trim [0..1] as copy via API
    tr = requests.post(
        f"{base}/api/library/items/trim",
        json={"rel_path": rel, "start_frame": 0, "end_frame": 1, "replace": False, "new_name": "two_frames"},
        timeout=5,
    )
    assert tr.status_code == 200
    assert tr.json()["item"]["frame_count"] == 2
    assert tr.json()["item"]["name"] == "two_frames.webp"


def test_library_copy_endpoint(server: LocalMediaServer, monkeypatch, tmp_path: Path):
    import app.server as server_mod

    copied_paths: list[str] = []
    monkeypatch.setattr(server_mod, "copy_file_to_clipboard", lambda p: copied_paths.append(p))

    base = server.url.rstrip("/")
    src_webp = tmp_path / "meme.webp"
    Image.new("RGB", (32, 32), (10, 200, 90)).save(src_webp, format="WEBP")
    saved = server.state.library.save_webp(str(src_webp), "meme", folder="")
    rel = saved["item"]["rel_path"]

    resp = requests.post(f"{base}/api/library/items/copy", json={"rel_path": rel}, timeout=5)
    assert resp.status_code == 200
    assert resp.json() == {"copied": True, "name": "meme.webp"}
    assert len(copied_paths) == 1
    assert Path(copied_paths[0]).name == "meme.webp"

    missing = requests.post(f"{base}/api/library/items/copy", json={"rel_path": "nope.webp"}, timeout=5)
    assert missing.status_code == 404


def test_library_batch_move_and_delete_endpoints(server: LocalMediaServer, tmp_path: Path):
    base = server.url.rstrip("/")
    rels = []
    for name in ("clip1", "clip2", "clip3"):
        p = tmp_path / f"{name}.webp"
        Image.new("RGB", (32, 32), (80, 120, 200)).save(p, format="WEBP")
        rels.append(server.state.library.save_webp(str(p), name, folder="")["item"]["rel_path"])

    mv = requests.post(
        f"{base}/api/library/items/move-batch",
        json={"rel_paths": rels[:2], "target_folder": "BatchFolder", "create_if_missing": True},
        timeout=5,
    )
    assert mv.status_code == 200
    assert mv.json()["moved_count"] == 2
    assert mv.json()["target_folder"] == "BatchFolder"
    assert "BatchFolder" in mv.json()["state"]["library_folders"]

    moved_rels = [it["rel_path"] for it in mv.json()["items"]]
    dl = requests.post(
        f"{base}/api/library/items/delete-batch",
        json={"rel_paths": moved_rels},
        timeout=5,
    )
    assert dl.status_code == 200
    assert dl.json()["deleted_count"] == 2
    assert len(requests.get(f"{base}/api/library?folder=BatchFolder", timeout=5).json()["items"]) == 0


def test_state_version_and_update_check_endpoint(server: LocalMediaServer):
    from app import __version__

    base = server.url.rstrip("/")
    st = requests.get(f"{base}/api/state", timeout=5).json()
    assert st["version"] == __version__
    assert "github_repo" in st

    upd = requests.get(f"{base}/api/update/check", timeout=5)
    assert upd.status_code == 200
    data = upd.json()
    assert data["current_version"] == __version__
    assert "update_available" in data


def test_output_copy_endpoint(server: LocalMediaServer, monkeypatch):
    import app.server as server_mod

    copied: list[str] = []
    monkeypatch.setattr(server_mod, "copy_file_to_clipboard", lambda p: copied.append(p))

    base = server.url.rstrip("/")
    # Before converting -> 400
    before = requests.post(f"{base}/api/output/copy", timeout=5)
    assert before.status_code == 400

    # Upload & convert -> 200
    up = requests.post(f"{base}/api/upload", files={"files": ("out.gif", _make_gif_bytes(), "image/gif")}, timeout=10)
    assert up.status_code == 200
    conv = requests.post(f"{base}/api/convert", json={"quality": 70, "effort": 2}, timeout=5)
    job_id = conv.json()["job_id"]
    deadline = time.time() + 15
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            assert j["status"] == "done"
            break
        time.sleep(0.1)

    after = requests.post(f"{base}/api/output/copy", timeout=5)
    assert after.status_code == 200
    assert after.json() == {"copied": True}
    assert len(copied) == 1
    assert copied[0].endswith(".webp")


def test_startup_update_settings_persistence(server: LocalMediaServer):
    base = server.url.rstrip("/")
    initial = requests.get(f"{base}/api/state", timeout=5).json()["settings"]
    assert initial["check_updates_on_startup"] is True
    assert initial["skipped_update_version"] == ""

    upd = requests.post(
        f"{base}/api/settings",
        json={"check_updates_on_startup": False, "skipped_update_version": "1.2.3"},
        timeout=5,
    )
    assert upd.status_code == 200
    settings = upd.json()["settings"]
    assert settings["check_updates_on_startup"] is False
    assert settings["skipped_update_version"] == "1.2.3"


def test_unsupported_upload_returns_clean_error(server: LocalMediaServer):
    base = server.url.rstrip("/")
    resp = requests.post(
        f"{base}/api/upload",
        files={"files": ("not_media.png", b"this is definitely not an image", "image/png")},
        timeout=5,
    )
    assert resp.status_code == 400
    err = resp.json().get("error", "")
    assert "Unsupported or unreadable media file" in err


def test_sequence_source_id_stability_and_frame_endpoint(server: LocalMediaServer):
    base = server.url.rstrip("/")
    pngs = []
    for color in ((220, 40, 40), (40, 200, 80), (40, 100, 220)):
        buf = io.BytesIO()
        Image.new("RGB", (64, 48), color).save(buf, format="PNG")
        pngs.append(("files", ("frame.png", buf.getvalue(), "image/png")))

    up = requests.post(f"{base}/api/upload", files=pngs, timeout=10)
    assert up.status_code == 200
    data1 = up.json()
    sid1 = data1["source_id"]
    assert sid1
    assert data1["source"]["kind"] == "sequence"

    # Reorder sequence frames -> source_id must stay identical
    upd = requests.post(
        f"{base}/api/sequence/update",
        json={"order": [2, 0, 1]},
        timeout=5,
    )
    assert upd.status_code == 200
    data2 = upd.json()
    assert data2["source_id"] == sid1

    # Full-res frame preview endpoint
    frame_resp = requests.get(f"{base}/media/frame/0", timeout=5)
    assert frame_resp.status_code == 200
    assert frame_resp.headers["Content-Type"] == "image/png"
    with Image.open(io.BytesIO(frame_resp.content)) as im:
        # Original frame 2 (blue) is now at index 0
        assert im.getpixel((10, 10)) == (40, 100, 220)

    # Loading a brand new file -> source_id must change
    gif_bytes = _make_gif_bytes()
    up2 = requests.post(
        f"{base}/api/upload",
        files={"files": ("new.gif", gif_bytes, "image/gif")},
        timeout=10,
    )
    assert up2.status_code == 200
    assert up2.json()["source_id"] != sid1


def test_edit_library_webp_crop_trim_and_save_changes(server: LocalMediaServer):
    base = server.url.rstrip("/")

    # Create folder and enable auto_save_on_convert to verify edit-in-place never creates duplicates
    assert requests.post(f"{base}/api/library/folders", json={"name": "Edits"}, timeout=5).status_code == 201
    assert requests.post(
        f"{base}/api/settings",
        json={"default_save_target": "library", "default_library_folder": "Edits", "auto_save_on_convert": True},
        timeout=5,
    ).status_code == 200

    # Create a 5-frame 160x120 animated WebP inside Library/Edits
    tmp_webp = server.state.workspace.new_output_path("seed")
    frames = [Image.new("RGBA", (160, 120), (40 * i % 255, 80, 180, 255)) for i in range(5)]
    frames[0].save(
        tmp_webp,
        format="WEBP",
        save_all=True,
        append_images=frames[1:],
        duration=[120, 120, 120, 120, 120],
        loop=0,
        quality=80,
        method=2,
    )
    for f in frames:
        f.close()
    saved = server.state.library.save_webp(tmp_webp, "clip_to_edit", folder="Edits")
    orig_rel = saved["item"]["rel_path"]
    orig_path = Path(saved["saved_path"]).resolve()

    # Open the saved WebP from Library -> must track editing_library_item and load workspace copy
    op = requests.post(f"{base}/api/library/items/open", json={"rel_path": orig_rel}, timeout=5)
    assert op.status_code == 200
    op_data = op.json()
    assert op_data["editing_library_item"]["rel_path"] == orig_rel
    assert Path(op_data["source"]["path"]).resolve() != orig_path

    def _run_convert(payload: dict) -> dict:
        resp = requests.post(f"{base}/api/convert", json=payload, timeout=5)
        assert resp.status_code == 202
        job_id = resp.json()["job_id"]
        deadline = time.time() + 15
        while time.time() < deadline:
            j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
            if j["status"] != "running":
                assert j["status"] == "done", j
                return j["result"]
            time.sleep(0.1)
        raise AssertionError("Convert job timed out")

    # Save Changes (replace original) with crop + trim
    res_rep = _run_convert({
        "crop_x": 20,
        "crop_y": 10,
        "crop_w": 100,
        "crop_h": 80,
        "start_time": 0.12,
        "end_time": 0.48,
        "quality": 75,
        "effort": 4,
        "apply_to_library": "replace",
    })
    assert res_rep["saved_edit"]["destination"] == "library_replace"
    assert res_rep["saved_edit"]["item"]["rel_path"] == orig_rel
    assert "last_auto_saved" not in res_rep

    # Still exactly 1 file in Edits folder, overwritten in place with cropped & trimmed specs
    items_after_replace = requests.get(f"{base}/api/library?folder=Edits", timeout=5).json()["items"]
    assert len(items_after_replace) == 1
    assert items_after_replace[0]["width"] == 100
    assert items_after_replace[0]["height"] == 80
    assert items_after_replace[0]["frame_count"] == 3

    # Save as Copy -> creates a second file in the same folder without altering original
    res_copy = _run_convert({
        "crop_x": 0,
        "crop_y": 0,
        "crop_w": 80,
        "crop_h": 60,
        "quality": 75,
        "effort": 4,
        "apply_to_library": "copy",
        "save_name": "clip_copy",
    })
    assert res_copy["saved_edit"]["destination"] == "library"
    assert res_copy["saved_edit"]["item"]["rel_path"] == "Edits/clip_copy.webp"
    items_after_copy = requests.get(f"{base}/api/library?folder=Edits", timeout=5).json()["items"]
    assert len(items_after_copy) == 2
    by_name = {it["name"]: it for it in items_after_copy}
    assert by_name["clip_to_edit.webp"]["width"] == 100
    assert by_name["clip_copy.webp"]["width"] == 80


def test_gif_export_hover_play_setting_and_card_thumb_endpoint(server: LocalMediaServer):
    base = server.url.rstrip("/")

    # Hover-to-play defaults to True and persists False/True
    st0 = requests.get(f"{base}/api/state", timeout=5).json()
    assert st0["settings"]["library_hover_play"] is True
    assert st0["version"] == __version__
    assert "changelog" in st0
    assert st0["changelog"]["version"] == __version__
    st_seen = requests.post(f"{base}/api/settings", json={"last_seen_version": "1.2.1"}, timeout=5).json()
    assert st_seen["settings"]["last_seen_version"] == "1.2.1"
    st1 = requests.post(f"{base}/api/settings", json={"library_hover_play": False}, timeout=5).json()
    assert st1["settings"]["library_hover_play"] is False

    # Upload 3-frame GIF and export as GIF with boomerang
    up = requests.post(
        f"{base}/api/upload",
        files={"files": ("clip.gif", _make_gif_bytes(), "image/gif")},
        timeout=10,
    )
    assert up.status_code == 200

    conv = requests.post(
        f"{base}/api/convert",
        json={"output_format": "gif", "boomerang": True, "width": 80, "quality": 70},
        timeout=5,
    )
    assert conv.status_code == 202
    job_id = conv.json()["job_id"]
    deadline = time.time() + 15
    final = None
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            final = j
            break
        time.sleep(0.1)
    assert final and final["status"] == "done", final
    out = final["result"]["output"]
    assert out["output_format"] == "gif"
    assert out["frame_count"] == 4  # [0,1,2] -> [0,1,2,1]
    assert final["result"]["suggested_name"].endswith(".gif")

    # /media/output serves image/gif
    out_resp = requests.get(f"{base}/media/output?download=1&name=my_boom", timeout=5)
    assert out_resp.status_code == 200
    assert out_resp.headers["Content-Type"] == "image/gif"
    assert 'filename="my_boom.gif"' in out_resp.headers.get("Content-Disposition", "")

    # Save to Library -> served as image/gif & card thumbnail endpoint works
    qs = requests.post(f"{base}/api/quick-save", json={"destination": "library", "filename": "boom_out"}, timeout=5)
    assert qs.status_code == 200
    rel = qs.json()["item"]["rel_path"]
    assert rel.endswith(".gif")

    lib_resp = requests.get(f"{base}/media/library/{rel}", timeout=5)
    assert lib_resp.status_code == 200
    assert lib_resp.headers["Content-Type"] == "image/gif"

    thumb_resp = requests.get(f"{base}/media/library-frame/0", params={"rel_path": rel, "thumb": "card"}, timeout=5)
    assert thumb_resp.status_code == 200
    assert thumb_resp.headers["Content-Type"] == "image/webp"


def test_bridge_file_dialog_filters_valid():
    from webview.util import parse_file_type

    from app.bridge import LIBRARY_IMPORT_FILE_TYPES, OPEN_FILE_TYPES, SAVE_GIF_FILE_TYPES, SAVE_WEBP_FILE_TYPES

    for group in (OPEN_FILE_TYPES, SAVE_WEBP_FILE_TYPES, SAVE_GIF_FILE_TYPES, LIBRARY_IMPORT_FILE_TYPES):
        assert len(group) > 0
        for f in group:
            desc, exts = parse_file_type(f)
            assert desc
            assert exts


def test_favorites_endpoint_oled_theme_and_auto_copy_setting(server: LocalMediaServer):
    base = server.url.rstrip("/")

    # Persist OLED theme and auto_copy_on_convert
    s = requests.post(
        f"{base}/api/settings",
        json={"theme": "oled", "auto_copy_on_convert": True},
        timeout=5,
    )
    assert s.status_code == 200
    assert s.json()["settings"]["theme"] == "oled"
    assert s.json()["settings"]["auto_copy_on_convert"] is True

    # Save an item into Library and toggle favorite via API
    tmp_webp = server.state.workspace.new_output_path("fav_seed")
    Image.new("RGB", (40, 40), (20, 180, 120)).save(tmp_webp, format="WEBP")
    saved = server.state.library.save_webp(tmp_webp, "fav_test", folder="")
    rel = saved["item"]["rel_path"]

    t_on = requests.post(f"{base}/api/library/items/favorite", json={"rel_path": rel}, timeout=5)
    assert t_on.status_code == 200
    assert t_on.json()["favorite"] is True
    assert t_on.json()["favorites_count"] == 1

    fav_list = requests.get(f"{base}/api/library", params={"folder": "__favorites__"}, timeout=5).json()
    assert len(fav_list["items"]) == 1
    assert fav_list["items"][0]["favorite"] is True

    t_off = requests.post(f"{base}/api/library/items/favorite", json={"rel_path": rel}, timeout=5)
    assert t_off.status_code == 200
    assert t_off.json()["favorite"] is False
    assert requests.get(f"{base}/api/library", params={"folder": "__favorites__"}, timeout=5).json()["items"] == []


def test_cancel_job_endpoint(server: LocalMediaServer):
    base = server.url.rstrip("/")
    job_id = server.state.create_job("convert")
    ev = server.state.get_cancel_event(job_id)
    assert ev is not None and not ev.is_set()

    resp = requests.post(f"{base}/api/jobs/{job_id}/cancel", timeout=5)
    assert resp.status_code == 200
    assert resp.json() == {"ok": True, "cancelled": True}
    assert ev.is_set()
    assert server.state.get_job(job_id)["status"] == "cancelled"

    # Cancelling an already-cancelled job returns cancelled=False
    resp2 = requests.post(f"{base}/api/jobs/{job_id}/cancel", timeout=5)
    assert resp2.status_code == 200
    assert resp2.json() == {"ok": True, "cancelled": False}


def test_desktop_bridge_window_controls_and_custom_toolbar_markup(server: LocalMediaServer):
    from app.bridge import DesktopBridge

    base = server.url.rstrip("/")
    html = requests.get(f"{base}/", timeout=5).text
    for token in (
        'id="appTopbar"',
        'id="windowControls"',
        'id="winMinBtn"',
        'id="winMaxBtn"',
        'id="winCloseBtn"',
        'data-resize="bottom-right"',
    ):
        assert token in html, f"Missing expected toolbar markup: {token}"

    class _MockWindow:
        def __init__(self):
            self.calls: list[str] = []

        def minimize(self):
            self.calls.append("minimize")

        def maximize(self):
            self.calls.append("maximize")

        def restore(self):
            self.calls.append("restore")

        def destroy(self):
            self.calls.append("destroy")

    bridge = DesktopBridge(server.state)
    mock_win = _MockWindow()
    bridge.attach_window(mock_win)

    assert bridge.window_is_maximized() is False
    assert bridge.window_minimize() is True
    assert bridge.window_toggle_maximize() is True
    assert bridge.window_is_maximized() is True
    assert bridge.window_toggle_maximize() is False
    assert bridge.window_is_maximized() is False
    assert bridge.start_window_drag() is True
    assert bridge.start_window_resize("invalid") is False
    assert bridge.start_window_resize("bottom-right") is True
    assert bridge.set_window_theme("oled") is True
    assert bridge.window_close() is True
    assert mock_win.calls == ["minimize", "maximize", "restore", "destroy"]


def test_compute_resized_rect_all_edges_and_min_bounds():
    from app.bridge import compute_resized_rect

    start = (100, 100, 1100, 800)  # 1000x700
    min_w, min_h = 840, 580

    assert compute_resized_rect("right", start, 50, 0, min_w, min_h) == (100, 100, 1150, 800)
    assert compute_resized_rect("bottom", start, 0, 80, min_w, min_h) == (100, 100, 1100, 880)
    assert compute_resized_rect("left", start, -60, 0, min_w, min_h) == (40, 100, 1100, 800)
    assert compute_resized_rect("top", start, 0, -40, min_w, min_h) == (100, 60, 1100, 800)
    assert compute_resized_rect("top-left", start, -20, -30, min_w, min_h) == (80, 70, 1100, 800)
    assert compute_resized_rect("top-right", start, 40, -25, min_w, min_h) == (100, 75, 1140, 800)
    assert compute_resized_rect("bottom-left", start, -35, 45, min_w, min_h) == (65, 100, 1100, 845)
    assert compute_resized_rect("bottom-right", start, 60, 70, min_w, min_h) == (100, 100, 1160, 870)

    # Shrinking past min bounds must clamp without shifting the opposite edge
    assert compute_resized_rect("right", start, -500, 0, min_w, min_h) == (100, 100, 940, 800)
    assert compute_resized_rect("bottom", start, 0, -500, min_w, min_h) == (100, 100, 1100, 680)
    assert compute_resized_rect("left", start, 500, 0, min_w, min_h) == (260, 100, 1100, 800)
    assert compute_resized_rect("top", start, 0, 500, min_w, min_h) == (100, 220, 1100, 800)
    assert compute_resized_rect("top-left", start, 500, 500, min_w, min_h) == (260, 220, 1100, 800)


def test_compute_drag_restore_rect():
    from app.bridge import compute_drag_restore_rect

    # Normal rect known: preserve 1100x720 size and keep cursor at same horizontal ratio (50%)
    r = compute_drag_restore_rect(
        cur_rect=(0, 0, 2048, 1104),
        normal_rect=(120, 80, 1220, 800),
        cursor_x=1024,
        cursor_y=12,
        min_w=840,
        min_h=580,
        work_top=0,
    )
    assert r[2] - r[0] == 1100
    assert r[3] - r[1] == 720
    assert r[1] == 0  # clamped to work_top
    assert abs((r[0] + r[2]) // 2 - 1024) <= 1

    # Fallback when normal_rect is None and cursor is down inside screen
    r2 = compute_drag_restore_rect(
        cur_rect=(0, 0, 2000, 1000),
        normal_rect=None,
        cursor_x=100,
        cursor_y=40,
        min_w=840,
        min_h=580,
        work_top=10,
    )
    assert r2[2] - r2[0] == 1440
    assert r2[3] - r2[1] == 750
    assert r2[1] == 18


def test_discord_tier_settings_persistence_and_validation(server: LocalMediaServer):
    base = server.url.rstrip("/")

    initial = requests.get(f"{base}/api/state", timeout=5).json()["settings"]
    assert initial["discord_tier"] == "none"
    assert initial["has_chosen_discord_tier"] is False

    for valid_tier in ("free", "nitro_basic", "nitro", "none"):
        resp = requests.post(
            f"{base}/api/settings",
            json={"discord_tier": valid_tier, "has_chosen_discord_tier": True},
            timeout=5,
        )
        assert resp.status_code == 200
        s = resp.json()["settings"]
        assert s["discord_tier"] == valid_tier
        assert s["has_chosen_discord_tier"] is True

    # Invalid tier is ignored safely without corrupting the saved tier
    requests.post(f"{base}/api/settings", json={"discord_tier": "free"}, timeout=5)
    bad = requests.post(f"{base}/api/settings", json={"discord_tier": "super_duper_ultra"}, timeout=5)
    assert bad.status_code == 200
    assert bad.json()["settings"]["discord_tier"] == "free"


def test_download_original_source_and_save_source_to(server: LocalMediaServer, tmp_path: Path):
    base = server.url.rstrip("/")
    raw_gif = _make_gif_bytes()
    up = requests.post(
        f"{base}/api/upload",
        files={"files": ("orig_clip.gif", raw_gif, "image/gif")},
        timeout=10,
    )
    assert up.status_code == 200

    # Download original via /media/source?download=1
    dl = requests.get(f"{base}/media/source?download=1&name=my_orig.gif", timeout=5)
    assert dl.status_code == 200
    assert dl.content == raw_gif
    assert 'filename="my_orig.gif"' in dl.headers.get("Content-Disposition", "")

    # Desktop save_source_to preserves exact original bytes & extension
    dest = tmp_path / "saved_orig"
    saved_path = server.state.save_source_to(str(dest))
    assert saved_path.endswith(".gif")
    assert Path(saved_path).read_bytes() == raw_gif

    # Image sequence has no single original file
    img1 = tmp_path / "f1.png"
    img2 = tmp_path / "f2.png"
    Image.new("RGB", (24, 24), (255, 0, 0)).save(img1)
    Image.new("RGB", (24, 24), (0, 255, 0)).save(img2)
    server.state.load_paths([str(img1), str(img2)])
    with pytest.raises(ValueError):
        server.state.save_source_to(str(tmp_path / "seq_out.png"))


def test_emote_maker_endpoints_upload_library_generate_and_save(server: LocalMediaServer, monkeypatch):
    import io
    import app.server as server_mod

    copied: list[str] = []
    monkeypatch.setattr(server_mod, "copy_file_to_clipboard", lambda p: copied.append(p))

    base = server.url.rstrip("/")
    buf = io.BytesIO()
    Image.new("RGBA", (200, 200), (45, 212, 191, 255)).save(buf, format="PNG")
    png_bytes = buf.getvalue()

    # Upload PNG to Emote Maker
    up = requests.post(
        f"{base}/api/emote/upload",
        files={"files": ("cat.png", png_bytes, "image/png")},
        timeout=10,
    )
    assert up.status_code == 200
    assert up.json()["source"]["width"] == 200

    # Generate 312x128 stretched WebP emote
    gen = requests.post(
        f"{base}/api/emote/generate",
        json={
            "width": 312,
            "height": 128,
            "fit_mode": "stretch",
            "output_format": "webp",
            "quality": 85,
            "target_kb": 6900,
            "max_frames": 1000,
        },
        timeout=5,
    )
    assert gen.status_code == 202
    job_id = gen.json()["job_id"]
    deadline = time.time() + 20
    final = None
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            final = j
            break
        time.sleep(0.1)
    assert final and final["status"] == "done"
    out = final["result"]["output"]
    assert (out["width"], out["height"]) == (312, 128)
    assert final["result"]["auto_saved"]["folder"] == "Emotes"

    # Dedicated Emotes section lists auto-saved emote and keeps All Items separate
    em_lib = requests.get(f"{base}/api/library?folder=Emotes", timeout=5).json()
    assert em_lib["emotes_count"] >= 1
    assert any(it["folder"] == "Emotes" for it in em_lib["items"])

    all_lib = requests.get(f"{base}/api/library?folder=__all__", timeout=5).json()
    assert not any(it["folder"] == "Emotes" for it in all_lib["items"])

    all_with_emotes = requests.get(f"{base}/api/library?folder=__all__&include_emotes=1", timeout=5).json()
    assert any(it["folder"] == "Emotes" for it in all_with_emotes["items"])

    # Download endpoint returns exact attachment
    dl = requests.get(f"{base}/media/emote/output?download=1&name=wide_cat.webp", timeout=5)
    assert dl.status_code == 200
    assert 'filename="wide_cat.webp"' in dl.headers.get("Content-Disposition", "")

    # Copy endpoint invokes clipboard helper
    cp = requests.post(f"{base}/api/emote/copy", timeout=5)
    assert cp.status_code == 200
    assert len(copied) == 1

    # Save to Library, then load back via /api/emote/from-library and make 128x128 GIF
    sv = requests.post(f"{base}/api/emote/save-library", json={"filename": "wide_cat"}, timeout=5)
    assert sv.status_code == 200
    rel = sv.json()["item"]["rel_path"]

    fr = requests.post(f"{base}/api/emote/from-library", json={"rel_path": rel}, timeout=5)
    assert fr.status_code == 200
    assert fr.json()["source"]["width"] == 312

    gen2 = requests.post(
        f"{base}/api/emote/generate",
        json={"width": 128, "height": 128, "fit_mode": "stretch", "output_format": "gif", "quality": 80},
        timeout=5,
    )
    assert gen2.status_code == 202
    job_id2 = gen2.json()["job_id"]
    deadline = time.time() + 20
    final2 = None
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id2}", timeout=5).json()
        if j["status"] != "running":
            final2 = j
            break
        time.sleep(0.1)
    assert final2 and final2["status"] == "done"
    assert (final2["result"]["output"]["width"], final2["result"]["output"]["height"]) == (128, 128)
    assert final2["result"]["output"]["output_format"] == "gif"


def test_emote_maker_crop_and_stretch(server: LocalMediaServer):
    import io

    base = server.url.rstrip("/")
    img = Image.new("RGB", (200, 200), (220, 20, 20))  # left half red
    right = Image.new("RGB", (100, 200), (20, 40, 230))  # right half blue
    img.paste(right, (100, 0))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    img.close()
    right.close()

    up = requests.post(
        f"{base}/api/emote/upload",
        files={"files": ("split.png", buf.getvalue(), "image/png")},
        timeout=10,
    )
    assert up.status_code == 200

    gen = requests.post(
        f"{base}/api/emote/generate",
        json={
            "crop_x": 100,
            "crop_y": 0,
            "crop_w": 100,
            "crop_h": 200,
            "width": 312,
            "height": 128,
            "fit_mode": "stretch",
            "output_format": "webp",
            "quality": 90,
        },
        timeout=5,
    )
    assert gen.status_code == 202
    job_id = gen.json()["job_id"]
    deadline = time.time() + 20
    final = None
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            final = j
            break
        time.sleep(0.1)
    assert final and final["status"] == "done"
    out = final["result"]["output"]
    assert (out["width"], out["height"]) == (312, 128)
    assert final["result"]["auto_saved"]["folder"] == "Emotes"

    # Dedicated Emotes section lists auto-saved emote and keeps All Items separate
    em_lib = requests.get(f"{base}/api/library?folder=Emotes", timeout=5).json()
    assert em_lib["emotes_count"] >= 1
    assert any(it["folder"] == "Emotes" for it in em_lib["items"])

    all_lib = requests.get(f"{base}/api/library?folder=__all__", timeout=5).json()
    assert not any(it["folder"] == "Emotes" for it in all_lib["items"])

    all_with_emotes = requests.get(f"{base}/api/library?folder=__all__&include_emotes=1", timeout=5).json()
    assert any(it["folder"] == "Emotes" for it in all_with_emotes["items"])
    with Image.open(out["output_path"]) as res_im:
        r, g, b = res_im.convert("RGB").getpixel((156, 64))
        assert b > 180 and r < 80


def test_emote_maker_settings_persistence_and_from_converter(server: LocalMediaServer):
    import io

    base = server.url.rstrip("/")

    # Valid Emote Maker settings persist cleanly
    s = requests.post(
        f"{base}/api/settings",
        json={
            "emote_width": 312,
            "emote_height": 128,
            "emote_fit_mode": "cover",
            "emote_format": "gif",
            "emote_quality": 90,
            "emote_enforce_7tv": False,
        },
        timeout=5,
    )
    assert s.status_code == 200
    st = s.json()["settings"]
    assert st["emote_width"] == 312
    assert st["emote_height"] == 128
    assert st["emote_fit_mode"] == "cover"
    assert st["emote_format"] == "gif"
    assert st["emote_quality"] == 90
    assert st["emote_enforce_7tv"] is False

    # Invalid values are ignored/clamped safely
    bad = requests.post(
        f"{base}/api/settings",
        json={
            "emote_width": 99999,
            "emote_height": 2,
            "emote_fit_mode": "invalid_mode",
            "emote_format": "bmp",
            "emote_quality": 500,
        },
        timeout=5,
    )
    assert bad.status_code == 200
    st2 = bad.json()["settings"]
    assert st2["emote_width"] == 4096
    assert st2["emote_height"] == 16
    assert st2["emote_fit_mode"] == "cover"
    assert st2["emote_format"] == "gif"
    assert st2["emote_quality"] == 100

    # Upload to Converter, then hand off straight to Emote Maker without clearing Converter
    buf = io.BytesIO()
    Image.new("RGB", (240, 160), (90, 200, 120)).save(buf, format="PNG")
    up = requests.post(
        f"{base}/api/upload",
        files={"files": ("conv_clip.png", buf.getvalue(), "image/png")},
        timeout=10,
    )
    assert up.status_code == 200
    handed = requests.post(f"{base}/api/emote/from-converter", json={"use_output": False}, timeout=5)
    assert handed.status_code == 200
    assert (handed.json()["source"]["width"], handed.json()["source"]["height"]) == (240, 160)
    # Converter source remains intact
    conv_state = requests.get(f"{base}/api/state", timeout=5).json()
    assert conv_state["source"]["filename"].startswith("conv_clip")
    assert conv_state["source"]["filename"].endswith(".png")


def test_emote_maker_trim_and_stretch(server: LocalMediaServer):
    import io

    base = server.url.rstrip("/")
    frames = [Image.new("RGB", (120, 120), (i * 25 % 255, 100, 180)) for i in range(10)]
    buf = io.BytesIO()
    frames[0].save(buf, format="GIF", save_all=True, append_images=frames[1:], duration=100, loop=0)
    for f in frames:
        f.close()

    up = requests.post(
        f"{base}/api/emote/upload",
        files={"files": ("long_anim.gif", buf.getvalue(), "image/gif")},
        timeout=10,
    )
    assert up.status_code == 200
    assert up.json()["source"]["frame_count"] == 10

    gen = requests.post(
        f"{base}/api/emote/generate",
        json={
            "start_time": 0.2,
            "end_time": 0.6,
            "width": 312,
            "height": 128,
            "fit_mode": "stretch",
            "output_format": "webp",
            "quality": 80,
        },
        timeout=5,
    )
    assert gen.status_code == 202
    job_id = gen.json()["job_id"]
    deadline = time.time() + 20
    final = None
    while time.time() < deadline:
        j = requests.get(f"{base}/api/job/{job_id}", timeout=5).json()
        if j["status"] != "running":
            final = j
            break
        time.sleep(0.1)
    assert final and final["status"] == "done"
    out = final["result"]["output"]
    assert (out["width"], out["height"]) == (312, 128)
    assert final["result"]["auto_saved"]["folder"] == "Emotes"

    # Dedicated Emotes section lists auto-saved emote and keeps All Items separate
    em_lib = requests.get(f"{base}/api/library?folder=Emotes", timeout=5).json()
    assert em_lib["emotes_count"] >= 1
    assert any(it["folder"] == "Emotes" for it in em_lib["items"])

    all_lib = requests.get(f"{base}/api/library?folder=__all__", timeout=5).json()
    assert not any(it["folder"] == "Emotes" for it in all_lib["items"])

    all_with_emotes = requests.get(f"{base}/api/library?folder=__all__&include_emotes=1", timeout=5).json()
    assert any(it["folder"] == "Emotes" for it in all_with_emotes["items"])
    assert 1 <= out["frame_count"] <= 5


def test_animated_source_frame_scrub_endpoints(server: LocalMediaServer):
    import io

    base = server.url.rstrip("/")
    colors = [(240, 40, 40), (40, 220, 60), (40, 100, 240)]
    frames = [Image.new("RGB", (64, 64), c) for c in colors]
    buf = io.BytesIO()
    frames[0].save(buf, format="GIF", save_all=True, append_images=frames[1:], duration=100, loop=0)
    for f in frames:
        f.close()
    gif_bytes = buf.getvalue()

    up = requests.post(
        f"{base}/api/upload",
        files={"files": ("scrub_test.gif", gif_bytes, "image/gif")},
        timeout=10,
    )
    assert up.status_code == 200

    f0 = requests.get(f"{base}/media/source-frame?t=0.0", timeout=5)
    f1 = requests.get(f"{base}/media/source-frame?t=0.15", timeout=5)
    f2 = requests.get(f"{base}/media/source-frame?t=0.25", timeout=5)
    for r in (f0, f1, f2):
        assert r.status_code == 200
        assert r.headers.get("Content-Type") == "image/webp"
        assert r.content[:4] == b"RIFF"

    # Distinct frames should produce distinct rendered images
    with Image.open(io.BytesIO(f0.content)) as im0, Image.open(io.BytesIO(f1.content)) as im1:
        p0 = im0.convert("RGB").getpixel((32, 32))
        p1 = im1.convert("RGB").getpixel((32, 32))
        assert p0[0] > p0[1]  # Red frame first
        assert p1[1] > p1[0]  # Green frame second

    # Emote Maker frame-scrub endpoint works identically
    up_e = requests.post(
        f"{base}/api/emote/upload",
        files={"files": ("emote_scrub.gif", gif_bytes, "image/gif")},
        timeout=10,
    )
    assert up_e.status_code == 200
    fe = requests.get(f"{base}/media/emote/source-frame?t=0.25", timeout=5)
    assert fe.status_code == 200
    assert fe.headers.get("Content-Type") == "image/webp"
    with Image.open(io.BytesIO(fe.content)) as ime:
        pe = ime.convert("RGB").getpixel((32, 32))
        assert pe[2] > pe[0]  # Blue frame last

    # Fast-mode frame scrub & Cache-Control behavior (no-store without ?v=, cached with ?v=)
    ff = requests.get(f"{base}/media/source-frame?t=0.15&fast=1", timeout=5)
    assert ff.status_code == 200
    assert ff.headers.get("Content-Type") == "image/webp"
    assert ff.headers.get("Cache-Control") == "no-store"

    fv = requests.get(f"{base}/media/source-frame?t=0.15&v=1", timeout=5)
    assert fv.status_code == 200
    assert fv.headers.get("Cache-Control") == "private, max-age=300"

    fe_no_v = requests.get(f"{base}/media/emote/source-frame?t=0.15", timeout=5)
    assert fe_no_v.status_code == 200
    assert fe_no_v.headers.get("Cache-Control") == "no-store"

    fe_v = requests.get(f"{base}/media/emote/source-frame?t=0.15&v=1", timeout=5)
    assert fe_v.status_code == 200
    assert fe_v.headers.get("Cache-Control") == "private, max-age=300"

    fs_main = requests.get(f"{base}/media/source-filmstrip", timeout=10)
    assert fs_main.status_code == 200
    assert fs_main.headers.get("Content-Type") == "image/jpeg"
    with Image.open(io.BytesIO(fs_main.content)) as sp:
        assert sp.width > sp.height

    fs_emote = requests.get(f"{base}/media/emote/source-filmstrip", timeout=10)
    assert fs_emote.status_code == 200
    assert fs_emote.headers.get("Content-Type") == "image/jpeg"


def test_add_webp_source_to_library(server: LocalMediaServer):
    import io
    import os

    base = server.url.rstrip("/")

    # Upload a static WebP source and save it straight to Library without converting
    webp_buf = io.BytesIO()
    Image.new("RGBA", (64, 64), (34, 197, 94, 255)).save(webp_buf, format="WEBP")
    up_w = requests.post(
        f"{base}/api/upload",
        files={"files": ("ready.webp", webp_buf.getvalue(), "image/webp")},
        timeout=10,
    )
    assert up_w.status_code == 200
    before_total = up_w.json()["library_total"]

    add_w = requests.post(
        f"{base}/api/source/save-library",
        json={"filename": "my_ready_webp", "folder": ""},
        timeout=10,
    )
    assert add_w.status_code == 200
    payload = add_w.json()
    assert payload["destination"] == "library"
    assert payload["state"]["library_total"] == before_total + 1
    assert os.path.isfile(payload["saved_path"])
    assert payload["saved_path"].lower().endswith(".webp")

    # Non-WebP sources should be rejected cleanly with HTTP 400
    png_buf = io.BytesIO()
    Image.new("RGB", (64, 64), (20, 120, 220)).save(png_buf, format="PNG")
    up_p = requests.post(
        f"{base}/api/upload",
        files={"files": ("not_webp.png", png_buf.getvalue(), "image/png")},
        timeout=10,
    )
    assert up_p.status_code == 200
    add_p = requests.post(f"{base}/api/source/save-library", json={}, timeout=10)
    assert add_p.status_code == 400


def test_library_direct_import_endpoint(server: LocalMediaServer, tmp_path: Path):
    import io

    base = server.url.rstrip("/")

    # Create temp .webp, .gif, and .png files on disk
    webp_path = tmp_path / "direct_one.webp"
    gif_path = tmp_path / "direct_two.gif"
    png_path = tmp_path / "skip_me.png"
    Image.new("RGBA", (48, 48), (34, 197, 94, 255)).save(webp_path, format="WEBP")
    Image.new("RGB", (48, 48), (240, 180, 40)).save(gif_path, format="GIF")
    Image.new("RGB", (48, 48), (20, 100, 220)).save(png_path, format="PNG")

    # JSON paths import: saves webp + gif, skips png
    res_json = requests.post(
        f"{base}/api/library/import",
        json={"paths": [str(webp_path), str(gif_path), str(png_path)], "folder": ""},
        timeout=10,
    )
    assert res_json.status_code == 200
    body_json = res_json.json()
    assert body_json["count"] == 2
    assert body_json["skipped"] == 1
    assert body_json["state"]["library_total"] == 2

    # Multipart upload import into a specific folder
    webp_buf = io.BytesIO()
    Image.new("RGBA", (32, 32), (100, 200, 255, 255)).save(webp_buf, format="WEBP")
    res_mp = requests.post(
        f"{base}/api/library/import",
        data={"folder": "Imported"},
        files=[("files", ("from_browser.webp", webp_buf.getvalue(), "image/webp"))],
        timeout=10,
    )
    assert res_mp.status_code == 200
    body_mp = res_mp.json()
    assert body_mp["count"] == 1
    assert body_mp["folder"] == "Imported"
    assert body_mp["state"]["library_total"] == 3

    # Only unsupported files -> 400
    res_bad = requests.post(
        f"{base}/api/library/import",
        json={"paths": [str(png_path)], "folder": ""},
        timeout=10,
    )
    assert res_bad.status_code == 400


def test_default_auto_save_and_first_convert_prompt_flags(server: LocalMediaServer):
    defaults = AppSettings()
    assert defaults.auto_save_on_convert is True
    assert defaults.default_save_target == "library"
    assert defaults.has_prompted_first_convert_autosave is False
    assert defaults.has_prompted_first_convert_autocopy is False

    base = server.url.rstrip("/")
    res = requests.post(
        f"{base}/api/settings",
        json={
            "has_prompted_first_convert_autosave": True,
            "has_prompted_first_convert_autocopy": True,
        },
        timeout=5,
    )
    assert res.status_code == 200
    settings = res.json()["settings"]
    assert settings["has_prompted_first_convert_autosave"] is True
    assert settings["has_prompted_first_convert_autocopy"] is True
