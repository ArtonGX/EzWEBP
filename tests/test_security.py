"""Automated security and privacy checks for tracked repository files."""

from __future__ import annotations

import os
import re
import shutil
import subprocess
from pathlib import Path

_REPO_ROOT = Path(__file__).resolve().parent.parent

_BLOCKED_EXTS = (".jks", ".keystore", ".p12", ".pem", ".key")
_BLOCKED_BASENAMES = (".env", "signing.properties")
_BINARY_EXTS = (".png", ".webp", ".ico", ".jar", ".jks", ".exe", ".zip", ".apk", ".pyc")
_SELF_SKIP_FILES = {"tests/test_security.py", ".github/workflows/release.yml"}

_USER_DIRS = "User" + "s"
_HOME_DIR = "ho" + "me"
_EMAIL_DOMAINS = "|".join(("gm" + "ail", "out" + "look", "hot" + "mail", "ya" + "hoo", "ic" + "loud", "pro" + "ton"))

_SECRET_PATTERNS = (
    (
        "hardcoded home path",
        re.compile(rf"(?:[A-Za-z]:[/\\]{_USER_DIRS}[/\\]|/{_USER_DIRS}/|/{_HOME_DIR}/)", re.IGNORECASE),
    ),
    (
        "private key header",
        re.compile("-----BEGIN " + r"[A-Z ]*PRIVATE KEY-----"),
    ),
    (
        "API or GitHub token",
        re.compile(r"(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16})"),
    ),
    (
        "personal email address",
        re.compile(rf"[A-Za-z0-9._%+-]+@(?:{_EMAIL_DOMAINS})\.[A-Za-z]{{2,}}", re.IGNORECASE),
    ),
)


def _iter_tracked_files() -> list[str]:
    if (_REPO_ROOT / ".git").exists() and shutil.which("git"):
        out = subprocess.check_output(
            ["git", "ls-files"],
            cwd=str(_REPO_ROOT),
            text=True,
            errors="ignore",
        )
        return [line.strip().replace("\\", "/") for line in out.splitlines() if line.strip()]

    # Fallback when running from an exported source directory without .git
    found: list[str] = []
    for folder in ("app", "android", "tests"):
        base = _REPO_ROOT / folder
        if not base.is_dir():
            continue
        for p in base.rglob("*"):
            if p.is_file() and "__pycache__" not in p.parts:
                found.append(p.relative_to(_REPO_ROOT).as_posix())
    return found


def test_no_sensitive_files_tracked():
    violations: list[str] = []
    for rel in _iter_tracked_files():
        name = os.path.basename(rel).lower()
        if name in _BLOCKED_BASENAMES or name.startswith(".env.") or name.endswith(_BLOCKED_EXTS):
            violations.append(rel)
    assert not violations, f"Sensitive files must not be tracked in git: {violations}"


def test_no_secrets_or_personal_paths_in_tracked_files():
    violations: list[str] = []
    for rel in _iter_tracked_files():
        if rel in _SELF_SKIP_FILES or rel.lower().endswith(_BINARY_EXTS):
            continue
        full = _REPO_ROOT / rel
        if not full.is_file():
            continue
        raw = full.read_bytes()
        if b"\x00" in raw[:4096]:
            continue
        text = raw.decode("utf-8", errors="ignore")
        for label, rx in _SECRET_PATTERNS:
            if rx.search(text):
                violations.append(f"{rel}: {label}")
    assert not violations, f"Potential secret or personal info found: {violations}"


def test_release_metadata_clean():
    from app import GITHUB_REPO

    assert GITHUB_REPO == "" or "/" in GITHUB_REPO
    for label, rx in _SECRET_PATTERNS:
        assert not rx.search(GITHUB_REPO), f"GITHUB_REPO matched {label}"

    iss_path = _REPO_ROOT / "installer.iss"
    if iss_path.is_file():
        iss_text = iss_path.read_text(encoding="utf-8")
        for label, rx in _SECRET_PATTERNS:
            assert not rx.search(iss_text), f"installer.iss matched {label}"
