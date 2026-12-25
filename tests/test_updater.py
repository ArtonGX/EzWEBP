"""Tests for app.updater."""

from __future__ import annotations

from unittest.mock import MagicMock

from app.updater import check_for_updates, parse_github_repo, parse_version


def test_parse_version_and_ordering():
    assert parse_version("1.0.0") == (1, 0, 0)
    assert parse_version("v1.2.10") == (1, 2, 10)
    assert parse_version("v2.0.0-beta.1") == (2, 0, 0)
    assert parse_version("1.0.10") > parse_version("1.0.2")
    assert parse_version("v1.1.0") > parse_version("1.0.9")
    assert parse_version("1.0.0") == parse_version("v1.0.0")


def test_parse_github_repo():
    assert parse_github_repo("https://github.com/example/EzWEBP.git") == "example/EzWEBP"
    assert parse_github_repo("https://github.com/example/EzWEBP") == "example/EzWEBP"
    assert parse_github_repo("git@github.com:example/EzWEBP.git") == "example/EzWEBP"
    assert parse_github_repo("https://gitlab.com/someone/repo.git") is None
    assert parse_github_repo("") is None


def test_check_for_updates_unconfigured():
    res = check_for_updates(repo="", current_version="1.0.0")
    assert res["configured"] is False
    assert res["update_available"] is False
    assert "GITHUB_REPO" in res["message"]


def test_check_for_updates_release_available_and_up_to_date(monkeypatch):
    import app.updater as updater_mod

    fake_resp = MagicMock()
    fake_resp.status_code = 200
    fake_resp.json.return_value = {
        "tag_name": "v1.2.0",
        "html_url": "https://github.com/example/EzWEBP/releases/tag/v1.2.0",
        "body": "Added Discord copy and Library trim editor.",
        "assets": [
            {"name": "EzWEBP-win64.zip", "browser_download_url": "https://github.com/example/EzWEBP/releases/download/v1.2.0/EzWEBP-win64.zip"}
        ],
    }
    monkeypatch.setattr(updater_mod.requests, "get", lambda *a, **kw: fake_resp)

    res_new = check_for_updates(repo="example/EzWEBP", current_version="1.0.0")
    assert res_new["configured"] is True
    assert res_new["update_available"] is True
    assert res_new["latest_version"] == "1.2.0"
    assert res_new["download_url"].endswith("EzWEBP-win64.zip")

    res_same = check_for_updates(repo="example/EzWEBP", current_version="1.2.0")
    assert res_same["update_available"] is False


def test_check_for_updates_falls_back_to_raw_init(monkeypatch):
    import app.updater as updater_mod

    def fake_get(url, **kwargs):
        r = MagicMock()
        if "api.github.com" in url:
            r.status_code = 404
            return r
        r.status_code = 200
        r.text = '__version__ = "1.1.0"\n'
        return r

    monkeypatch.setattr(updater_mod.requests, "get", fake_get)
    res = check_for_updates(repo="example/EzWEBP", current_version="1.0.0")
    assert res["configured"] is True
    assert res["update_available"] is True
    assert res["latest_version"] == "1.1.0"


def test_pick_release_assets_and_frozen_mode(monkeypatch, tmp_path):
    import app.updater as updater_mod
    from app.updater import _pick_release_assets

    assets = [
        {"name": "EzWEBP-v1.2.0-win64.zip", "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.2.0/EzWEBP-v1.2.0-win64.zip"},
        {"name": "EzWEBP-Setup-v1.2.0.exe", "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.2.0/EzWEBP-Setup-v1.2.0.exe"},
    ]
    inst_url, zip_url = _pick_release_assets(assets)
    assert inst_url and inst_url.endswith("EzWEBP-Setup-v1.2.0.exe")
    assert zip_url and zip_url.endswith("EzWEBP-v1.2.0-win64.zip")

    fake_resp = MagicMock()
    fake_resp.status_code = 200
    fake_resp.json.return_value = {
        "tag_name": "v1.2.0",
        "html_url": "https://github.com/ArtonGX/EzWEBP/releases/tag/v1.2.0",
        "body": "Installer release",
        "assets": assets,
    }
    monkeypatch.setattr(updater_mod.requests, "get", lambda *a, **kw: fake_resp)
    monkeypatch.setattr(updater_mod, "can_git_self_update", lambda *a, **kw: False)

    # Portable directory (no unins000.exe) -> prefers zip self-update
    portable_dir = tmp_path / "portable"
    portable_dir.mkdir()
    res_zip = check_for_updates(repo="ArtonGX/EzWEBP", current_version="1.1.0", install_dir=portable_dir)
    assert res_zip["update_mode"] == "zip"
    assert res_zip["can_self_update"] is True
    assert res_zip["download_url"].endswith("EzWEBP-Setup-v1.2.0.exe")

    # Installed directory (has unins000.exe) -> prefers installer self-update
    installed_dir = tmp_path / "installed"
    installed_dir.mkdir()
    (installed_dir / "unins000.exe").write_bytes(b"stub")
    res_inst = check_for_updates(repo="ArtonGX/EzWEBP", current_version="1.1.0", install_dir=installed_dir)
    assert res_inst["update_mode"] == "installer"
    assert res_inst["can_self_update"] is True


def test_apply_frozen_update_zip_and_installer(monkeypatch, tmp_path):
    import io
    import shutil
    import zipfile
    from pathlib import Path

    import app.updater as updater_mod
    from app.updater import apply_frozen_update

    # Build a fake update zip containing EzWEBP/EzWEBP.exe
    zip_buf = io.BytesIO()
    with zipfile.ZipFile(zip_buf, "w") as zf:
        zf.writestr("EzWEBP/EzWEBP.exe", b"fake-exe")
        zf.writestr("EzWEBP/_internal/data.txt", b"hello")
    zip_bytes = zip_buf.getvalue()

    def fake_stream(url, dest, progress_cb=None, start_pct=10.0, end_pct=80.0):
        dest.write_bytes(zip_bytes if url.endswith(".zip") else b"fake-setup-exe")
        if progress_cb:
            progress_cb(end_pct, "Downloaded")

    monkeypatch.setattr(updater_mod, "_stream_download", fake_stream)
    install_dir = tmp_path / "app"
    install_dir.mkdir()

    # Zip update staging
    res_zip = apply_frozen_update(
        {
            "update_mode": "zip",
            "zip_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.2.0/EzWEBP-v1.2.0-win64.zip",
        },
        install_dir=install_dir,
        current_pid=999999,
        launch_helper=False,
    )
    assert res_zip["updated"] is True
    assert res_zip["will_restart"] is True
    assert res_zip["mode"] == "zip"
    ps_zip = Path(res_zip["helper_script"])
    script_text = ps_zip.read_text(encoding="utf-8")
    assert "robocopy" in script_text
    assert "EzWEBP.exe" in script_text
    shutil.rmtree(ps_zip.parent, ignore_errors=True)

    # Installer update staging
    res_inst = apply_frozen_update(
        {
            "update_mode": "installer",
            "installer_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.2.0/EzWEBP-Setup-v1.2.0.exe",
        },
        install_dir=install_dir,
        current_pid=999999,
        launch_helper=False,
    )
    assert res_inst["updated"] is True
    assert res_inst["will_restart"] is True
    assert res_inst["mode"] == "installer"
    ps_inst = Path(res_inst["helper_script"])
    inst_text = ps_inst.read_text(encoding="utf-8")
    assert "/SILENT" in inst_text
    assert "EzWEBP-Setup.exe" in inst_text
    shutil.rmtree(ps_inst.parent, ignore_errors=True)


def test_clean_git_error_and_apply_git_update_explicit_origin(monkeypatch, tmp_path):
    from unittest.mock import MagicMock

    import app.updater as updater_mod
    from app.updater import _clean_git_error, apply_git_update

    raw = (
        "From https://github.com/ArtonGX/EzWEBP\n"
        " * [new tag] v1.0.0 -> v1.0.0\n"
        " * [new branch] main -> origin/main\n"
        "There is no tracking information for the current branch.\n"
        "See git-pull(1) for details.\n"
    )
    cleaned = _clean_git_error(raw)
    assert "new tag" not in cleaned
    assert "From https://" not in cleaned
    assert "See git-pull(1)" not in cleaned
    assert "There is no tracking information" in cleaned

    calls = []

    def fake_run(cmd, **kwargs):
        calls.append(cmd)
        proc = MagicMock()
        proc.returncode = 0
        if cmd[:3] == ["git", "status", "--porcelain"]:
            proc.stdout = ""
        elif cmd[:3] == ["git", "rev-parse", "--abbrev-ref"]:
            proc.stdout = "main\n"
        else:
            proc.stdout = "Already up to date."
        proc.stderr = ""
        return proc

    monkeypatch.setattr(updater_mod, "can_git_self_update", lambda *a, **kw: True)
    monkeypatch.setattr(updater_mod.subprocess, "run", fake_run)

    res = apply_git_update(repo_root=tmp_path)
    assert res["updated"] is True
    assert ["git", "pull", "--ff-only", "origin", "main"] in calls


def test_get_changelog_for_version_features_and_fixes_only(tmp_path):
    from app.updater import get_changelog_for_version

    md = tmp_path / "CHANGELOG.md"
    md.write_text(
        "# Changelog\n\n"
        "## v2.1.0\n"
        "### What's New\n"
        "- **Interactive Tour**: Highlights controls step by step.\n"
        "- **What's New Popup**: Shows release notes after updating.\n\n"
        "## v2.0.1\n"
        "### Fixes\n"
        "- **Crash Fix**: Resolved startup issue.\n",
        encoding="utf-8",
    )

    feat_log = get_changelog_for_version("2.1.0", changelog_path=md)
    assert feat_log["has_notes"] is True
    assert feat_log["has_features"] is True
    assert len(feat_log["sections"]) == 1
    assert feat_log["sections"][0]["items"][0]["title"] == "Interactive Tour"

    fix_log = get_changelog_for_version("2.0.1", changelog_path=md)
    assert fix_log["has_notes"] is True
    assert fix_log["has_features"] is False
    assert fix_log["sections"][0]["heading"] == "Fixes"

    missing = get_changelog_for_version("9.9.9", changelog_path=md)
    assert missing["has_notes"] is False
    assert missing["has_features"] is False


def test_check_for_updates_skips_android_only_releases(monkeypatch):
    import app.updater as updater_mod

    releases = [
        {
            "tag_name": "v1.5.0",
            "html_url": "https://github.com/ArtonGX/EzWEBP/releases/tag/v1.5.0",
            "body": "Android-only fix",
            "draft": False,
            "prerelease": False,
            "assets": [
                {
                    "name": "EzWEBP-v1.5.0-android.apk",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.5.0/EzWEBP-v1.5.0-android.apk",
                }
            ],
        },
        {
            "tag_name": "v1.4.1",
            "html_url": "https://github.com/ArtonGX/EzWEBP/releases/tag/v1.4.1",
            "body": "Windows custom toolbar",
            "draft": False,
            "prerelease": False,
            "assets": [
                {
                    "name": "EzWEBP-Setup-v1.4.1.exe",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.4.1/EzWEBP-Setup-v1.4.1.exe",
                },
                {
                    "name": "EzWEBP-v1.4.1-win64.zip",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.4.1/EzWEBP-v1.4.1-win64.zip",
                },
            ],
        },
        {
            "tag_name": "v1.4.0",
            "html_url": "https://github.com/ArtonGX/EzWEBP/releases/tag/v1.4.0",
            "body": "Both platforms",
            "draft": False,
            "prerelease": False,
            "assets": [
                {
                    "name": "EzWEBP-Setup-v1.4.0.exe",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.4.0/EzWEBP-Setup-v1.4.0.exe",
                },
                {
                    "name": "EzWEBP-v1.4.0-android.apk",
                    "browser_download_url": "https://github.com/ArtonGX/EzWEBP/releases/download/v1.4.0/EzWEBP-v1.4.0-android.apk",
                },
            ],
        },
    ]
    fake_resp = MagicMock()
    fake_resp.status_code = 200
    fake_resp.json.return_value = releases
    monkeypatch.setattr(updater_mod.requests, "get", lambda *a, **kw: fake_resp)

    res_old = check_for_updates(repo="ArtonGX/EzWEBP", current_version="1.4.0")
    assert res_old["update_available"] is True
    assert res_old["latest_version"] == "1.4.1"
    assert res_old["installer_url"].endswith("EzWEBP-Setup-v1.4.1.exe")

    res_cur = check_for_updates(repo="ArtonGX/EzWEBP", current_version="1.4.1")
    assert res_cur["update_available"] is False
    assert res_cur["latest_version"] == "1.4.1"
