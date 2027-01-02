"""Paths, ffmpeg discovery, session workspace, and persistent app settings."""

from __future__ import annotations

import atexit
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import uuid
from dataclasses import asdict, dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Optional

_ffmpeg_lock = threading.RLock()
_cached_ffmpeg: Optional[str] = None
_cached_ffprobe: Optional[str] = None
_ffprobe_checked = False
_cached_libwebp: Optional[tuple[bool, str]] = None


def _subprocess_kwargs() -> dict:
    """Suppress console windows on Windows when invoking helper binaries."""
    kwargs: dict = {}
    if os.name == "nt":
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        if creationflags:
            kwargs["creationflags"] = creationflags
    return kwargs


def get_ffmpeg_path() -> str:
    """Return path to an ffmpeg executable (system PATH first, then imageio-ffmpeg)."""
    global _cached_ffmpeg
    with _ffmpeg_lock:
        if _cached_ffmpeg and os.path.isfile(_cached_ffmpeg):
            return _cached_ffmpeg
        system_ffmpeg = shutil.which("ffmpeg")
        if system_ffmpeg:
            _cached_ffmpeg = system_ffmpeg
            return _cached_ffmpeg
        try:
            import imageio_ffmpeg

            exe = imageio_ffmpeg.get_ffmpeg_exe()
            if exe and os.path.isfile(exe):
                _cached_ffmpeg = exe
                return _cached_ffmpeg
        except Exception as exc:
            raise RuntimeError(
                "ffmpeg was not found on PATH and imageio-ffmpeg failed to provide it."
            ) from exc
        raise RuntimeError("No usable ffmpeg executable found.")


def get_ffprobe_path() -> Optional[str]:
    """Return path to ffprobe if installed on PATH, otherwise None."""
    global _cached_ffprobe, _ffprobe_checked
    with _ffmpeg_lock:
        if not _ffprobe_checked:
            _cached_ffprobe = shutil.which("ffprobe")
            _ffprobe_checked = True
        return _cached_ffprobe


def ffmpeg_supports_libwebp() -> tuple[bool, str]:
    """Detect whether ffmpeg supports libwebp_anim (preferred) or libwebp."""
    global _cached_libwebp
    with _ffmpeg_lock:
        if _cached_libwebp is not None:
            return _cached_libwebp
        try:
            ffmpeg = get_ffmpeg_path()
            proc = subprocess.run(
                [ffmpeg, "-hide_banner", "-encoders"],
                capture_output=True,
                text=True,
                timeout=15,
                **_subprocess_kwargs(),
            )
            out = (proc.stdout or "") + "\n" + (proc.stderr or "")
            if "libwebp_anim" in out:
                _cached_libwebp = (True, "libwebp_anim")
            elif "libwebp" in out:
                _cached_libwebp = (True, "libwebp")
            else:
                _cached_libwebp = (False, "")
        except Exception:
            _cached_libwebp = (False, "")
        return _cached_libwebp


def default_save_dir() -> str:
    """Return the user's Downloads folder if it exists, else home directory."""
    downloads = Path.home() / "Downloads"
    if downloads.is_dir():
        return str(downloads)
    return str(Path.home())


def default_library_dir() -> str:
    """Return default Library root folder (~/Pictures/EzWEBP)."""
    pictures = Path.home() / "Pictures"
    if pictures.is_dir():
        return str(pictures / "EzWEBP")
    return str(Path.home() / "EzWEBP")


def get_settings_path() -> Path:
    """Return path to settings.json in %APPDATA%\\EzWEBP (or fallback)."""
    appdata = os.environ.get("APPDATA")
    if appdata:
        return Path(appdata) / "EzWEBP" / "settings.json"
    return Path.home() / ".ezwebp" / "settings.json"


def get_webview_storage_dir() -> str:
    """Return persistent WebView2 user data directory under %LOCALAPPDATA%\\EzWEBP\\WebView2."""
    base = Path(os.environ.get("LOCALAPPDATA") or Path.home()) / "EzWEBP" / "WebView2"
    base.mkdir(parents=True, exist_ok=True)
    return str(base)


def _get_legacy_settings_path() -> Path:
    appdata = os.environ.get("APPDATA")
    if appdata:
        return Path(appdata) / "WebPStudio" / "settings.json"
    return Path.home() / ".webp_studio" / "settings.json"


VALID_THEMES = ("light", "dark", "oled")
VALID_COOKIES_BROWSERS = ("", "chrome", "edge", "firefox", "brave")
VALID_SAVE_TARGETS = ("library", "custom")
VALID_FILENAME_MODES = ("original", "timestamp", "prefix")
VALID_DISCORD_TIERS = ("none", "free", "nitro_basic", "nitro")
VALID_EMOTE_FIT_MODES = ("stretch", "contain", "cover")
VALID_EMOTE_FORMATS = ("webp", "gif")

# Official Discord upload limits (August 2026) with conservative KB budgets
# strictly under both decimal MB and binary MiB caps.
DISCORD_TIERS: dict[str, dict] = {
    "none": {
        "key": "none",
        "label": "No limit",
        "limit_label": "Off",
        "target_kb": None,
        "description": "Don't cap output file size by default",
    },
    "free": {
        "key": "free",
        "label": "Non-Nitro",
        "limit_label": "20 MB",
        "target_kb": 19456,  # 19.0 MiB = 19.92 MB (< 20 MB decimal)
        "description": "Auto-optimizes to fit Discord's 20 MB free upload limit",
    },
    "nitro_basic": {
        "key": "nitro_basic",
        "label": "Nitro Basic",
        "limit_label": "50 MB",
        "target_kb": 48640,  # 47.5 MiB = 49.81 MB (< 50 MB decimal)
        "description": "Auto-optimizes to fit Nitro Basic's 50 MB upload limit",
    },
    "nitro": {
        "key": "nitro",
        "label": "Full Nitro",
        "limit_label": "1 GB",
        "target_kb": 972800,  # 950 MiB = 996.1 MB (< 1 GB decimal)
        "description": "Up to 1 GB uploads — keeps full quality unless huge",
    },
}


def format_default_stem(source_stem: str, settings: "AppSettings") -> str:
    """Apply configured default filename pattern to a source stem."""
    base = (source_stem or "ezwebp").strip()
    mode = settings.filename_mode
    if mode == "timestamp":
        stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
        return f"{base}_{stamp}"
    if mode == "prefix":
        prefix = (settings.filename_prefix or "ezwebp").strip() or "ezwebp"
        stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
        return f"{prefix}_{stamp}"
    return base


@dataclass
class AppSettings:
    """Lightweight persisted user preferences."""

    theme: str = "dark"
    cookies_browser: str = ""
    save_dir: str = field(default_factory=default_save_dir)
    library_dir: str = field(default_factory=default_library_dir)
    default_save_target: str = "library"  # "library" | "custom"
    default_library_folder: str = ""  # "" = Unsorted root
    auto_save_on_convert: bool = True
    auto_copy_on_convert: bool = False
    has_prompted_first_convert_autosave: bool = False
    has_prompted_first_convert_autocopy: bool = False
    filename_mode: str = "original"  # "original" | "timestamp" | "prefix"
    filename_prefix: str = "ezwebp"
    has_seen_tutorial: bool = False
    check_updates_on_startup: bool = True
    skipped_update_version: str = ""
    last_seen_version: str = ""
    library_hover_play: bool = True
    discord_tier: str = "none"
    has_chosen_discord_tier: bool = False
    emote_width: int = 128
    emote_height: int = 128
    emote_fit_mode: str = "stretch"
    emote_format: str = "webp"
    emote_quality: int = 85
    emote_enforce_7tv: bool = True
    _config_path: Optional[Path] = field(default=None, repr=False, compare=False)

    @classmethod
    def load(cls, path: Optional[Path] = None) -> "AppSettings":
        cfg_path = path or get_settings_path()
        settings = cls(_config_path=cfg_path)
        read_path = cfg_path
        migrated_legacy = False
        if not read_path.is_file() and path is None:
            legacy = _get_legacy_settings_path()
            if legacy.is_file():
                read_path = legacy
                migrated_legacy = True
        try:
            if read_path.is_file():
                data = json.loads(read_path.read_text(encoding="utf-8"))
                if isinstance(data, dict):
                    if migrated_legacy and str(data.get("theme", "")).lower().strip() == "light":
                        data = {**data, "theme": "dark"}
                    settings._apply_dict(data)
        except Exception:
            pass
        return settings

    def _apply_dict(self, patch: dict) -> None:
        if "theme" in patch:
            theme = str(patch["theme"]).lower().strip()
            if theme in VALID_THEMES:
                self.theme = theme
        if "cookies_browser" in patch:
            browser = str(patch["cookies_browser"]).lower().strip()
            if browser in VALID_COOKIES_BROWSERS:
                self.cookies_browser = browser
        if "save_dir" in patch:
            save_dir = str(patch["save_dir"]).strip()
            if save_dir and os.path.isdir(save_dir):
                self.save_dir = save_dir
        if "library_dir" in patch:
            lib_dir = str(patch["library_dir"]).strip()
            if lib_dir:
                try:
                    Path(lib_dir).mkdir(parents=True, exist_ok=True)
                    self.library_dir = lib_dir
                except Exception:
                    pass
        if "default_save_target" in patch:
            target = str(patch["default_save_target"]).lower().strip()
            if target in VALID_SAVE_TARGETS:
                self.default_save_target = target
        if "default_library_folder" in patch:
            folder = str(patch["default_library_folder"] or "").strip()
            if folder in (".", "..") or "/" in folder or "\\" in folder:
                folder = ""
            self.default_library_folder = folder
        if "auto_save_on_convert" in patch:
            self.auto_save_on_convert = bool(patch["auto_save_on_convert"])
        if "auto_copy_on_convert" in patch:
            self.auto_copy_on_convert = bool(patch["auto_copy_on_convert"])
        if "has_prompted_first_convert_autosave" in patch:
            self.has_prompted_first_convert_autosave = bool(patch["has_prompted_first_convert_autosave"])
        if "has_prompted_first_convert_autocopy" in patch:
            self.has_prompted_first_convert_autocopy = bool(patch["has_prompted_first_convert_autocopy"])
        if "filename_mode" in patch:
            mode = str(patch["filename_mode"]).lower().strip()
            if mode in VALID_FILENAME_MODES:
                self.filename_mode = mode
        if "filename_prefix" in patch:
            prefix = "".join(
                ch if ch not in '<>:"/\\|?*' else "_"
                for ch in str(patch["filename_prefix"] or "").strip()
            ).strip(" .")
            self.filename_prefix = prefix[:40] or "ezwebp"
        if "has_seen_tutorial" in patch:
            self.has_seen_tutorial = bool(patch["has_seen_tutorial"])
        if "check_updates_on_startup" in patch:
            self.check_updates_on_startup = bool(patch["check_updates_on_startup"])
        if "skipped_update_version" in patch:
            self.skipped_update_version = str(patch["skipped_update_version"] or "").strip()[:32]
        if "last_seen_version" in patch:
            self.last_seen_version = str(patch["last_seen_version"] or "").strip()[:32]
        if "library_hover_play" in patch:
            self.library_hover_play = bool(patch["library_hover_play"])
        if "discord_tier" in patch:
            tier = str(patch["discord_tier"] or "").lower().strip()
            if tier in VALID_DISCORD_TIERS:
                self.discord_tier = tier
        if "has_chosen_discord_tier" in patch:
            self.has_chosen_discord_tier = bool(patch["has_chosen_discord_tier"])
        if "emote_width" in patch:
            try:
                self.emote_width = max(16, min(4096, int(round(float(patch["emote_width"])))))
            except (TypeError, ValueError):
                pass
        if "emote_height" in patch:
            try:
                self.emote_height = max(16, min(4096, int(round(float(patch["emote_height"])))))
            except (TypeError, ValueError):
                pass
        if "emote_fit_mode" in patch:
            mode = str(patch["emote_fit_mode"] or "").lower().strip()
            if mode in VALID_EMOTE_FIT_MODES:
                self.emote_fit_mode = mode
        if "emote_format" in patch:
            fmt = str(patch["emote_format"] or "").lower().strip()
            if fmt in VALID_EMOTE_FORMATS:
                self.emote_format = fmt
        if "emote_quality" in patch:
            try:
                self.emote_quality = max(10, min(100, int(round(float(patch["emote_quality"])))))
            except (TypeError, ValueError):
                pass
        if "emote_enforce_7tv" in patch:
            self.emote_enforce_7tv = bool(patch["emote_enforce_7tv"])

    def update(self, patch: dict) -> None:
        self._apply_dict(patch)
        self.save()

    def save(self, path: Optional[Path] = None) -> None:
        cfg_path = path or self._config_path or get_settings_path()
        try:
            cfg_path.parent.mkdir(parents=True, exist_ok=True)
            cfg_path.write_text(json.dumps(self.to_dict(), indent=2), encoding="utf-8")
        except Exception:
            pass

    def to_dict(self) -> dict:
        data = asdict(self)
        data.pop("_config_path", None)
        return data


def get_ui_dir() -> Path:
    """Return path to the bundled UI assets directory (supports PyInstaller frozen builds)."""
    if getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"):
        return Path(getattr(sys, "_MEIPASS")) / "app" / "ui"
    return Path(__file__).resolve().parent / "ui"


def get_changelog_path() -> Optional[Path]:
    """Return path to CHANGELOG.md (bundled in _MEIPASS when frozen, or repo root)."""
    if getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"):
        bundled = Path(getattr(sys, "_MEIPASS")) / "CHANGELOG.md"
        if bundled.is_file():
            return bundled
    local = Path(__file__).resolve().parent.parent / "CHANGELOG.md"
    if local.is_file():
        return local
    return None


def make_unique_save_path(directory: str, base_name: str, ext: str = ".webp") -> str:
    """Return a non-colliding file path in `directory`."""
    safe_base = "".join(ch if ch not in '<>:"/\\|?*' else "_" for ch in base_name).strip(" .")
    if len(safe_base) > 80:
        safe_base = safe_base[:80].rstrip(" ._")
    if not safe_base:
        safe_base = "webp_output"
    if not ext.startswith("."):
        ext = f".{ext}"
    candidate = Path(directory) / f"{safe_base}{ext}"
    if not candidate.exists():
        return str(candidate)
    for i in range(1, 10000):
        numbered = Path(directory) / f"{safe_base}_{i}{ext}"
        if not numbered.exists():
            return str(numbered)
    return str(Path(directory) / f"{safe_base}_{uuid.uuid4().hex[:8]}{ext}")


class SessionWorkspace:
    """Manages a per-session temporary directory with automatic cleanup."""

    def __init__(self, register_atexit: bool = True) -> None:
        token = f"webp_studio_{os.getpid()}_{uuid.uuid4().hex[:8]}"
        self.root = Path(tempfile.gettempdir()) / token
        self.downloads_dir = self.root / "downloads"
        self.uploads_dir = self.root / "uploads"
        self.outputs_dir = self.root / "outputs"
        self.frames_dir = self.root / "frames"
        for sub in (self.downloads_dir, self.uploads_dir, self.outputs_dir, self.frames_dir):
            sub.mkdir(parents=True, exist_ok=True)
        self._cleaned = False
        if register_atexit:
            atexit.register(self.cleanup)

    def new_output_path(self, prefix: str = "output", ext: str = "webp") -> str:
        self.outputs_dir.mkdir(parents=True, exist_ok=True)
        clean_ext = (ext or "webp").strip().lstrip(".").lower() or "webp"
        return str(self.outputs_dir / f"{prefix}_{uuid.uuid4().hex[:10]}.{clean_ext}")

    def new_frame_dir(self, prefix: str = "frames") -> str:
        frame_dir = self.frames_dir / f"{prefix}_{uuid.uuid4().hex[:10]}"
        frame_dir.mkdir(parents=True, exist_ok=True)
        return str(frame_dir)

    def new_download_subdir(self) -> str:
        sub = self.downloads_dir / f"dl_{uuid.uuid4().hex[:8]}"
        sub.mkdir(parents=True, exist_ok=True)
        return str(sub)

    def safe_upload_path(self, filename: str) -> str:
        self.uploads_dir.mkdir(parents=True, exist_ok=True)
        stem = Path(filename).stem or "upload"
        ext = Path(filename).suffix.lower()
        safe_stem = "".join(ch if ch.isalnum() or ch in "-_ " else "_" for ch in stem).strip() or "upload"
        return str(self.uploads_dir / f"{safe_stem}_{uuid.uuid4().hex[:8]}{ext}")

    def cleanup(self) -> None:
        if self._cleaned:
            return
        self._cleaned = True
        try:
            shutil.rmtree(self.root, ignore_errors=True)
        except Exception:
            pass
