"""Version parsing, GitHub update checker, and 1-click updater for EzWEBP."""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
import tempfile
import uuid
import zipfile
from pathlib import Path
from typing import Callable, Optional

import requests

from app import GITHUB_REPO, __version__
from app.paths import _subprocess_kwargs, get_changelog_path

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


def _get_install_dir(install_dir: Optional[Path] = None) -> Path:
    if install_dir is not None:
        return Path(install_dir).resolve()
    return Path(sys.executable).resolve().parent


def can_frozen_self_update(install_dir: Optional[Path] = None) -> bool:
    """Return True when running as a writable frozen Windows app (or explicit install_dir)."""
    if os.name != "nt":
        return False
    if install_dir is None and not getattr(sys, "frozen", False):
        return False
    target = _get_install_dir(install_dir)
    if not target.is_dir():
        return False
    probe = target / f".ezwebp_write_probe_{uuid.uuid4().hex[:8]}"
    try:
        probe.write_text("ok", encoding="utf-8")
        probe.unlink(missing_ok=True)
        return True
    except Exception:
        try:
            probe.unlink(missing_ok=True)
        except Exception:
            pass
        return False


def _pick_release_assets(assets: list[dict]) -> tuple[Optional[str], Optional[str]]:
    """Return `(installer_url, zip_url)` from a GitHub Release's assets list."""
    installer_url: Optional[str] = None
    fallback_exe_url: Optional[str] = None
    zip_url: Optional[str] = None

    for asset in assets or []:
        name = str(asset.get("name") or "").lower()
        url = str(asset.get("browser_download_url") or "")
        if not url.startswith("https://"):
            continue
        if name.endswith(".exe"):
            if ("setup" in name or "installer" in name) and not installer_url:
                installer_url = url
            elif not fallback_exe_url:
                fallback_exe_url = url
        elif name.endswith(".zip") and not zip_url:
            zip_url = url

    return (installer_url or fallback_exe_url), zip_url


def _release_has_apk(assets: list[dict]) -> bool:
    for asset in assets or []:
        name = str(asset.get("name") or "").lower()
        url = str(asset.get("browser_download_url") or "")
        if url.startswith("https://") and name.endswith(".apk"):
            return True
    return False


def _pick_latest_windows_release(releases: list[dict]) -> Optional[dict]:
    """Return highest-version non-draft release containing Windows assets (.exe/.zip)."""
    candidates = [
        r for r in (releases or [])
        if isinstance(r, dict) and not r.get("draft") and not r.get("prerelease")
    ]
    candidates.sort(
        key=lambda r: parse_version(str(r.get("tag_name") or "")),
        reverse=True,
    )
    if not candidates:
        return None
    for rel in candidates:
        inst_url, zip_url = _pick_release_assets(rel.get("assets") or [])
        if inst_url or zip_url:
            return rel
    # Legacy fallback: only if no release contains any platform binary at all
    if any(_release_has_apk(r.get("assets") or []) for r in candidates):
        return None
    return candidates[0]


def _resolve_update_mode(
    git_ok: bool,
    installer_url: Optional[str],
    zip_url: Optional[str],
    install_dir: Optional[Path] = None,
) -> str:
    """Choose update mode: 'git' | 'installer' | 'zip' | 'manual'."""
    if git_ok:
        return "git"
    if can_frozen_self_update(install_dir):
        target = _get_install_dir(install_dir)
        is_installed = (target / "unins000.exe").is_file()
        if is_installed and installer_url:
            return "installer"
        if zip_url:
            return "zip"
        if installer_url:
            return "installer"
    return "manual"


def check_for_updates(
    repo: Optional[str] = None,
    current_version: str = __version__,
    repo_root: Optional[Path] = None,
    install_dir: Optional[Path] = None,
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
            "installer_url": "",
            "zip_url": "",
            "notes": "",
            "can_git_update": git_ok,
            "can_self_update": git_ok,
            "update_mode": "git" if git_ok else "manual",
            "message": "No GitHub repo linked yet — add your GitHub URL or set GITHUB_REPO in app/__init__.py.",
        }

    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": f"EzWEBP/{current_version}",
    }
    api_url = f"https://api.github.com/repos/{target_repo}/releases?per_page=15"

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
            "installer_url": "",
            "zip_url": "",
            "notes": "",
            "can_git_update": git_ok,
            "can_self_update": git_ok,
            "update_mode": "git" if git_ok else "manual",
            "message": f"Could not reach GitHub: {exc}",
        }

    if resp.status_code == 200:
        payload = resp.json()
        if isinstance(payload, list):
            data = _pick_latest_windows_release(payload)
        elif isinstance(payload, dict):
            assets = payload.get("assets") or []
            inst_check, zip_check = _pick_release_assets(assets)
            if _release_has_apk(assets) and not (inst_check or zip_check):
                data = None
            else:
                data = payload
        else:
            data = None

        if data is None:
            return {
                "configured": True,
                "repo": target_repo,
                "current_version": current_version,
                "latest_version": current_version,
                "update_available": False,
                "release_url": f"https://github.com/{target_repo}/releases",
                "download_url": "",
                "installer_url": "",
                "zip_url": "",
                "notes": "",
                "can_git_update": git_ok,
                "can_self_update": git_ok,
                "update_mode": "git" if git_ok else "manual",
                "message": f"You're up to date (v{current_version}).",
            }

        tag = str(data.get("tag_name") or "").strip()
        latest_clean = tag.lstrip("vV") or current_version
        release_url = str(data.get("html_url") or f"https://github.com/{target_repo}/releases")
        installer_url, zip_url = _pick_release_assets(data.get("assets") or [])
        download_url = installer_url or zip_url or release_url
        mode = _resolve_update_mode(git_ok, installer_url, zip_url, install_dir=install_dir)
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
            "installer_url": installer_url or "",
            "zip_url": zip_url or "",
            "notes": body,
            "can_git_update": git_ok,
            "can_self_update": mode in ("git", "installer", "zip"),
            "update_mode": mode,
            "message": (
                f"Update v{latest_clean} is available!"
                if available
                else f"You're up to date (v{current_version})."
            ),
        }

    if resp.status_code == 404:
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
                        "installer_url": "",
                        "zip_url": "",
                        "notes": "",
                        "can_git_update": git_ok,
                        "can_self_update": git_ok,
                        "update_mode": "git" if git_ok else "manual",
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
        "installer_url": "",
        "zip_url": "",
        "notes": "",
        "can_git_update": git_ok,
        "can_self_update": git_ok,
        "update_mode": "git" if git_ok else "manual",
        "message": f"GitHub returned status {resp.status_code}. Check that the repository is public.",
    }


def _stream_download(
    url: str,
    dest: Path,
    progress_cb: Optional[ProgressCallback] = None,
    start_pct: float = 10.0,
    end_pct: float = 80.0,
) -> None:
    """Stream-download an HTTPS release asset with progress reporting."""
    if not url.startswith("https://"):
        raise RuntimeError("Update URL must use HTTPS.")
    with requests.get(url, stream=True, timeout=60, headers={"User-Agent": f"EzWEBP/{__version__}"}) as resp:
        resp.raise_for_status()
        total = int(resp.headers.get("Content-Length") or 0)
        downloaded = 0
        with open(dest, "wb") as fh:
            for chunk in resp.iter_content(chunk_size=131072):
                if not chunk:
                    continue
                fh.write(chunk)
                downloaded += len(chunk)
                if progress_cb and total > 0:
                    frac = min(1.0, downloaded / total)
                    pct = start_pct + frac * (end_pct - start_pct)
                    mb = downloaded / (1024 * 1024)
                    total_mb = total / (1024 * 1024)
                    progress_cb(pct, f"Downloading update... {mb:.1f} / {total_mb:.1f} MB")


def _ps_quote(path_str: str) -> str:
    return "'" + str(path_str).replace("'", "''") + "'"


def _find_extracted_root(extract_dir: Path) -> Path:
    """Locate the directory containing `EzWEBP.exe` inside an extracted release zip."""
    if (extract_dir / "EzWEBP.exe").is_file():
        return extract_dir
    for child in extract_dir.iterdir():
        if child.is_dir() and (child / "EzWEBP.exe").is_file():
            return child
    raise RuntimeError("Update archive does not contain EzWEBP.exe.")


def apply_frozen_update(
    update_info: dict,
    progress_cb: Optional[ProgressCallback] = None,
    install_dir: Optional[Path] = None,
    current_pid: Optional[int] = None,
    launch_helper: bool = True,
) -> dict:
    """Download a Windows release asset (installer or zip) and stage a detached self-swap helper."""
    mode = str(update_info.get("update_mode") or "").lower()
    if mode not in ("installer", "zip"):
        raise RuntimeError("This installation cannot auto-update in place. Please download the update manually.")

    target_url = str(
        (update_info.get("installer_url") if mode == "installer" else update_info.get("zip_url"))
        or ""
    ).strip()
    if not target_url.startswith("https://"):
        raise RuntimeError("No valid HTTPS update download URL was found in the latest release.")

    target_dir = _get_install_dir(install_dir)
    pid = int(current_pid if current_pid is not None else os.getpid())
    staging = Path(tempfile.gettempdir()) / f"ezwebp_update_{uuid.uuid4().hex[:8]}"
    staging.mkdir(parents=True, exist_ok=True)

    def _report(pct: float, msg: str) -> None:
        if progress_cb:
            progress_cb(pct, msg)

    exe_path = target_dir / "EzWEBP.exe"
    script_path = staging / "apply_update.ps1"

    try:
        if mode == "installer":
            setup_path = staging / "EzWEBP-Setup.exe"
            _report(10.0, "Downloading installer...")
            _stream_download(target_url, setup_path, progress_cb=_report, start_pct=10.0, end_pct=85.0)
            _report(90.0, "Preparing installer...")
            ps_script = "\r\n".join([
                f"$targetPid = {pid}",
                "$deadline = (Get-Date).AddSeconds(15)",
                "while ((Get-Date) -lt $deadline) {",
                "  if (-not (Get-Process -Id $targetPid -ErrorAction SilentlyContinue)) { break }",
                "  Start-Sleep -Milliseconds 250",
                "}",
                f"$setup = {_ps_quote(str(setup_path))}",
                f"$exe = {_ps_quote(str(exe_path))}",
                f"$staging = {_ps_quote(str(staging))}",
                "Start-Process -FilePath $setup -ArgumentList '/SILENT','/CLOSEAPPLICATIONS','/SUPPRESSMSGBOXES','/NORESTART' -Wait",
                "if (Test-Path $exe) { Start-Process -FilePath $exe }",
                "Start-Sleep -Seconds 2",
                "Remove-Item -LiteralPath $staging -Recurse -Force -ErrorAction SilentlyContinue",
            ])
        else:
            zip_path = staging / "EzWEBP-update.zip"
            extract_dir = staging / "extracted"
            _report(10.0, "Downloading update...")
            _stream_download(target_url, zip_path, progress_cb=_report, start_pct=10.0, end_pct=65.0)
            _report(70.0, "Extracting update...")
            extract_dir.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(zip_path, "r") as zf:
                zf.extractall(extract_dir)
            src_root = _find_extracted_root(extract_dir)
            _report(88.0, "Preparing restart...")
            ps_script = "\r\n".join([
                f"$targetPid = {pid}",
                "$deadline = (Get-Date).AddSeconds(15)",
                "while ((Get-Date) -lt $deadline) {",
                "  if (-not (Get-Process -Id $targetPid -ErrorAction SilentlyContinue)) { break }",
                "  Start-Sleep -Milliseconds 250",
                "}",
                f"$src = {_ps_quote(str(src_root))}",
                f"$dst = {_ps_quote(str(target_dir))}",
                f"$exe = {_ps_quote(str(exe_path))}",
                f"$staging = {_ps_quote(str(staging))}",
                "robocopy $src $dst /MIR /R:3 /W:1 /NFL /NDL /NJH /NJS /NC /NS /NP | Out-Null",
                "if (Test-Path $exe) { Start-Process -FilePath $exe }",
                "Start-Sleep -Seconds 2",
                "Remove-Item -LiteralPath $staging -Recurse -Force -ErrorAction SilentlyContinue",
            ])

        script_path.write_text(ps_script, encoding="utf-8")

        if launch_helper:
            creationflags = 0
            if os.name == "nt":
                creationflags = (
                    getattr(subprocess, "CREATE_NO_WINDOW", 0)
                    | getattr(subprocess, "DETACHED_PROCESS", 0)
                )
            subprocess.Popen(
                [
                    "powershell.exe",
                    "-NoProfile",
                    "-ExecutionPolicy",
                    "Bypass",
                    "-WindowStyle",
                    "Hidden",
                    "-File",
                    str(script_path),
                ],
                creationflags=creationflags,
                close_fds=True,
            )

        _report(100.0, "Update ready — restarting EzWEBP...")
        return {
            "updated": True,
            "will_restart": True,
            "mode": mode,
            "helper_script": str(script_path),
            "message": "Update ready! Restarting EzWEBP...",
        }
    except Exception:
        shutil.rmtree(staging, ignore_errors=True)
        raise


def _clean_git_error(raw: str) -> str:
    """Strip noisy git fetch/tag preamble lines and cap length for UI display."""
    keep: list[str] = []
    for line in (raw or "").splitlines():
        s = line.strip()
        if not s:
            continue
        if s.startswith("From http") or s.startswith("* [new tag]") or s.startswith("* [new branch]"):
            continue
        if s.startswith("See git-pull(1)"):
            continue
        keep.append(s)
    msg = " ".join(keep).strip() or (raw or "git pull failed.").strip()
    if len(msg) > 180:
        msg = msg[:177].rstrip() + "..."
    return msg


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
    branch_proc = subprocess.run(
        ["git", "rev-parse", "--abbrev-ref", "HEAD"],
        cwd=str(root),
        capture_output=True,
        text=True,
        timeout=10,
        **_subprocess_kwargs(),
    )
    branch = (branch_proc.stdout or "").strip() if branch_proc.returncode == 0 else ""
    if not branch or branch == "HEAD":
        branch = "main"

    pull = subprocess.run(
        ["git", "pull", "--ff-only", "origin", branch],
        cwd=str(root),
        capture_output=True,
        text=True,
        timeout=60,
        **_subprocess_kwargs(),
    )
    if pull.returncode != 0:
        raise RuntimeError(_clean_git_error(pull.stderr or pull.stdout or "git pull failed."))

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
        "will_restart": False,
        "message": "Updated! Close and reopen EzWEBP to run the new version.",
    }


def _parse_changelog_section(body: str) -> list[dict]:
    """Parse `### Heading` subsections and bullet items from a version changelog block."""
    sections: list[dict] = []
    cur_title = "Changes"
    cur_items: list[dict] = []

    def _flush() -> None:
        nonlocal cur_items
        if cur_items:
            sections.append({"heading": cur_title, "items": cur_items})
            cur_items = []

    bold_bullet = re.compile(r"^[-*]\s+\*\*([^*]+)\*\*\s*[:—-]?\s*(.*)$")
    plain_bullet = re.compile(r"^[-*]\s+(.+)$")

    for line in (body or "").splitlines():
        s = line.strip()
        if not s:
            continue
        if s.startswith("### "):
            _flush()
            cur_title = s[4:].strip()
            continue
        bm = bold_bullet.match(s)
        if bm:
            cur_items.append({"title": bm.group(1).strip(), "text": bm.group(2).strip()})
            continue
        pm = plain_bullet.match(s)
        if pm:
            cur_items.append({"title": "", "text": pm.group(1).strip()})

    _flush()
    return sections


def get_changelog_for_version(
    version_str: str = __version__,
    changelog_path: Optional[Path] = None,
) -> dict:
    """Return structured release notes for `version_str` from CHANGELOG.md."""
    clean_ver = (version_str or "").strip().lstrip("vV")
    empty = {
        "version": clean_ver,
        "has_notes": False,
        "has_features": False,
        "sections": [],
    }
    path = changelog_path if changelog_path is not None else get_changelog_path()
    if not path or not Path(path).is_file():
        return empty
    try:
        content = Path(path).read_text(encoding="utf-8")
    except Exception:
        return empty

    escaped = re.escape(clean_ver)
    pattern = re.compile(rf"(?ms)^##\s+v?{escaped}\s*\r?\n(.*?)(?=^##\s+|\Z)")
    match = pattern.search(content)
    if not match:
        return empty

    sections = _parse_changelog_section(match.group(1))
    has_features = any(
        any(tok in sec["heading"].lower() for tok in ("what's new", "new", "feature"))
        and len(sec["items"]) > 0
        for sec in sections
    )
    return {
        "version": clean_ver,
        "has_notes": bool(sections),
        "has_features": has_features,
        "sections": sections,
    }


def apply_update(progress_cb: Optional[ProgressCallback] = None) -> dict:
    """Apply an in-app update using git (source clone) or self-swap helper (standalone Windows build)."""
    if can_git_self_update():
        return apply_git_update(progress_cb=progress_cb)
    if getattr(sys, "frozen", False) and os.name == "nt":
        info = check_for_updates()
        if not info.get("update_available"):
            return {
                "updated": False,
                "will_restart": False,
                "message": info.get("message") or "You're already up to date.",
            }
        if not info.get("can_self_update"):
            raise RuntimeError(
                "This folder is not writable for automatic updates. Use Download update to grab the latest release."
            )
        return apply_frozen_update(info, progress_cb=progress_cb)
    raise RuntimeError(
        "Automatic in-app updates aren't available here. Use Download update to grab the latest release."
    )
