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
