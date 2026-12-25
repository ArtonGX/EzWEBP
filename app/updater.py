"""Version parsing, GitHub update checker, and safe 1-click git updater for EzWEBP."""

from __future__ import annotations

import re
import shutil
import subprocess
import sys
from pathlib import Path
from typing import Callable, Optional

import requests

from app import GITHUB_REPO, __version__
from app.paths import _subprocess_kwargs

ProgressCallback = Callable[[float, str], None]

_PROJECT_ROOT = Path(__file__).resolve().parent.parent
_VERSION_RE = re.compile(r'__version__\s*=\s*["\']([^"\']+)["\']')
_GH_HTTPS_RE = re.compile(r"^https?://github\.com/([^/\s]+)/([^/\s]+?)(?:\.git)?/?$", re.IGNORECASE)
_GH_SSH_RE = re.compile(r"^git@github\.com:([^/\s]+)/([^/\s]+?)(?:\.git)?$", re.IGNORECASE)


def parse_version(version_str: str) -> tuple[int, ...]:
    """Parse a semantic-like version string (e.g. 'v1.2.10', '1.0.0-beta') into integer tuple."""
    raw = (version_str or "").strip().lstrip("vV")
    if not raw:
        return (0,)
    # Drop pre-release/build suffix before splitting numeric segments
    core = raw.split("-", 1)[0].split("+", 1)[0]
    parts: list[int] = []
    for seg in core.split("."):
        m = re.match(r"(\d+)", seg.strip())
        if m:
            parts.append(int(m.group(1)))
    return tuple(parts) if parts else (0,)


def parse_github_repo(remote_url: str) -> Optional[str]:
    """Extract 'owner/repo' from a GitHub HTTPS or SSH remote URL."""
    raw = (remote_url or "").strip()
    if not raw:
        return None
    for pattern in (_GH_HTTPS_RE, _GH_SSH_RE):
        match = pattern.match(raw)
        if match:
            owner, repo = match.group(1), match.group(2)
            return f"{owner}/{repo}"
    return None


def detect_github_repo(repo_root: Optional[Path] = None) -> str:
    """Return configured GITHUB_REPO or auto-detect from git `remote.origin.url`."""
    if GITHUB_REPO and "/" in GITHUB_REPO.strip():
        return GITHUB_REPO.strip()
    root = repo_root or _PROJECT_ROOT
    if getattr(sys, "frozen", False) or not (root / ".git").exists():
        return ""
    if not shutil.which("git"):
        return ""
    try:
        proc = subprocess.run(
            ["git", "config", "--get", "remote.origin.url"],
            cwd=str(root),
            capture_output=True,
            text=True,
            timeout=5,
            **_subprocess_kwargs(),
        )
        if proc.returncode == 0:
            parsed = parse_github_repo(proc.stdout.strip())
            if parsed:
                return parsed
    except Exception:
        pass
    return ""


def can_git_self_update(repo_root: Optional[Path] = None) -> bool:
    """Return True when running from a git clone with git available on PATH."""
    if getattr(sys, "frozen", False):
        return False
    root = repo_root or _PROJECT_ROOT
    return (root / ".git").exists() and bool(shutil.which("git"))


def _pick_release_asset_url(assets: list[dict]) -> Optional[str]:
    """Prefer a .zip or .exe asset from a GitHub Release."""
    for ext in (".zip", ".exe"):
        for asset in assets or []:
            name = str(asset.get("name") or "").lower()
            url = str(asset.get("browser_download_url") or "")
            if name.endswith(ext) and url.startswith("https://"):
                return url
    return None


def check_for_updates(
    repo: Optional[str] = None,
    current_version: str = __version__,
    repo_root: Optional[Path] = None,
) -> dict:
    """Check GitHub Releases (or main branch app/__init__.py) for a newer EzWEBP version."""
    target_repo = (repo if repo is not None else detect_github_repo(repo_root)).strip()
    git_ok = can_git_self_update(repo_root)

    if not target_repo:
        return {
            "configured": False,
            "repo": "",
            "current_version": current_version,
            "latest_version": current_version,
            "update_available": False,
            "release_url": "",
            "download_url": "",
            "notes": "",
            "can_git_update": git_ok,
            "message": "No GitHub repo linked yet — add your GitHub URL or set GITHUB_REPO in app/__init__.py.",
        }

    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": f"EzWEBP/{current_version}",
    }
    api_url = f"https://api.github.com/repos/{target_repo}/releases/latest"

    try:
        resp = requests.get(api_url, headers=headers, timeout=8)
    except Exception as exc:
        return {
            "configured": True,
            "repo": target_repo,
            "current_version": current_version,
            "latest_version": current_version,
            "update_available": False,
            "release_url": f"https://github.com/{target_repo}",
            "download_url": "",
            "notes": "",
            "can_git_update": git_ok,
            "message": f"Could not reach GitHub: {exc}",
        }

    if resp.status_code == 200:
        data = resp.json()
        tag = str(data.get("tag_name") or "").strip()
        latest_clean = tag.lstrip("vV") or current_version
        release_url = str(data.get("html_url") or f"https://github.com/{target_repo}/releases")
        download_url = _pick_release_asset_url(data.get("assets") or []) or release_url
        body = str(data.get("body") or "").strip()
        if len(body) > 260:
            body = body[:260].rstrip() + "..."
        available = parse_version(latest_clean) > parse_version(current_version)
        return {
            "configured": True,
            "repo": target_repo,
            "current_version": current_version,
            "latest_version": latest_clean,
            "update_available": available,
            "release_url": release_url,
            "download_url": download_url,
            "notes": body,
            "can_git_update": git_ok,
            "message": (
                f"Update v{latest_clean} is available!"
                if available
                else f"You're up to date (v{current_version})."
            ),
        }

    if resp.status_code == 404:
        # No GitHub Releases published yet -> fallback to reading app/__init__.py on main
        raw_url = f"https://raw.githubusercontent.com/{target_repo}/main/app/__init__.py"
        try:
            raw_resp = requests.get(raw_url, headers={"User-Agent": f"EzWEBP/{current_version}"}, timeout=8)
            if raw_resp.status_code == 200:
                m = _VERSION_RE.search(raw_resp.text)
                if m:
                    latest_clean = m.group(1).strip().lstrip("vV")
                    available = parse_version(latest_clean) > parse_version(current_version)
                    repo_url = f"https://github.com/{target_repo}"
                    return {
                        "configured": True,
                        "repo": target_repo,
                        "current_version": current_version,
                        "latest_version": latest_clean,
                        "update_available": available,
                        "release_url": repo_url,
                        "download_url": repo_url,
                        "notes": "",
                        "can_git_update": git_ok,
                        "message": (
                            f"Update v{latest_clean} is available on GitHub!"
                            if available
                            else f"You're up to date (v{current_version})."
                        ),
                    }
        except Exception:
            pass

    return {
        "configured": True,
        "repo": target_repo,
        "current_version": current_version,
        "latest_version": current_version,
        "update_available": False,
        "release_url": f"https://github.com/{target_repo}",
        "download_url": "",
        "notes": "",
        "can_git_update": git_ok,
        "message": f"GitHub returned status {resp.status_code}. Check that the repository is public.",
    }


def apply_git_update(
    repo_root: Optional[Path] = None,
    progress_cb: Optional[ProgressCallback] = None,
) -> dict:
    """Fast-forward git pull and upgrade Python dependencies inside the running venv."""
    root = repo_root or _PROJECT_ROOT
    if not can_git_self_update(root):
        raise RuntimeError(
            "In-app updates require running from a Git clone with Git installed. "
            "Use Download Update to grab the latest release instead."
        )

    def _report(pct: float, msg: str) -> None:
        if progress_cb:
            progress_cb(pct, msg)

    _report(15.0, "Checking local workspace...")
    status = subprocess.run(
        ["git", "status", "--porcelain"],
        cwd=str(root),
        capture_output=True,
        text=True,
        timeout=15,
        **_subprocess_kwargs(),
    )
    if status.returncode != 0:
        raise RuntimeError((status.stderr or "Failed to inspect git status.").strip())
    if status.stdout.strip():
        raise RuntimeError(
            "Local uncommitted edits were found. Commit or discard them first, or run update.bat."
        )

    _report(40.0, "Pulling latest version from GitHub...")
    pull = subprocess.run(
        ["git", "pull", "--ff-only"],
        cwd=str(root),
        capture_output=True,
        text=True,
        timeout=60,
        **_subprocess_kwargs(),
    )
    if pull.returncode != 0:
        raise RuntimeError((pull.stderr or pull.stdout or "git pull failed.").strip())

    req_file = root / "requirements.txt"
    if req_file.is_file():
        _report(75.0, "Updating dependencies...")
        pip_proc = subprocess.run(
            [sys.executable, "-m", "pip", "install", "--upgrade", "-r", str(req_file)],
            cwd=str(root),
            capture_output=True,
            text=True,
            timeout=180,
            **_subprocess_kwargs(),
        )
        if pip_proc.returncode != 0:
            raise RuntimeError((pip_proc.stderr or pip_proc.stdout or "Dependency update failed.").strip())

    _report(100.0, "Updated! Restart EzWEBP to finish.")
    return {
        "updated": True,
        "message": "Updated! Close and reopen EzWEBP to run the new version.",
    }
