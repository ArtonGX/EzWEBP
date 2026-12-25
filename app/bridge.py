"""pywebview JS-to-Python bridge for native OS file dialogs and shell reveal."""

from __future__ import annotations

import os
import subprocess
from pathlib import Path
from typing import Optional

from app.server import AppState


class DesktopBridge:
    """Exposed to the frontend via `window.pywebview.api`."""

    def __init__(self, state: AppState) -> None:
        self._state = state
        self._window = None

    def attach_window(self, window) -> None:
        self._window = window

    def _get_file_dialog_enum(self):
        import webview

        return getattr(webview, "FileDialog", None)

    def open_files(self) -> list[str]:
        """Open native multi-file picker for videos, GIFs, WebP, and images."""
        if self._window is None:
            return []
        import webview

        fd = self._get_file_dialog_enum()
        dialog_type = fd.OPEN if fd is not None else webview.OPEN_DIALOG
        file_types = (
            "Media files (*.mp4;*.webm;*.mov;*.mkv;*.avi;*.m4v;*.gif;*.webp;*.png;*.jpg;*.jpeg;*.bmp)",
            "Videos (*.mp4;*.webm;*.mov;*.mkv;*.avi;*.m4v)",
            "GIF & WebP (*.gif;*.webp)",
            "Images (*.png;*.jpg;*.jpeg;*.bmp)",
            "All files (*.*)",
        )
        result = self._window.create_file_dialog(
            dialog_type,
            allow_multiple=True,
            file_types=file_types,
        )
        if not result:
            return []
        if isinstance(result, (list, tuple)):
            return [str(p) for p in result if p]
        return [str(result)]

    def save_output(self, suggested_name: str = "output.webp") -> dict:
        """Open native Save As dialog and copy the latest converted output there."""
        if self._window is None:
            return {"cancelled": True}
        import webview

        fd = self._get_file_dialog_enum()
        dialog_type = fd.SAVE if fd is not None else webview.SAVE_DIALOG
        with self._state.lock:
            start_dir = self._state.settings.save_dir
            out_fmt = (self._state.output.output_format if self._state.output else "webp") or "webp"

        raw_name = Path(suggested_name or f"output.{out_fmt}").name
        ext = ".gif" if (raw_name.lower().endswith(".gif") or out_fmt == "gif") else ".webp"
        safe_name = raw_name if raw_name.lower().endswith(ext) else (Path(raw_name).stem + ext)
        file_types = (
            ("GIF image (*.gif)", "All files (*.*)")
            if ext == ".gif"
            else ("WebP image (*.webp)", "All files (*.*)")
        )

        result = self._window.create_file_dialog(
            dialog_type,
            directory=start_dir if os.path.isdir(start_dir) else "",
            save_filename=safe_name,
            file_types=file_types,
        )
        if not result:
            return {"cancelled": True}
        dest = str(result[0] if isinstance(result, (list, tuple)) else result)
        try:
            saved = self._state.copy_output_to(dest)
            return {"cancelled": False, "saved_path": saved}
        except Exception as exc:
            return {"cancelled": False, "error": str(exc)}

    def choose_save_folder(self) -> Optional[str]:
        """Open native folder picker and persist the chosen Quick Save directory."""
        if self._window is None:
            return None
        import webview

        fd = self._get_file_dialog_enum()
        dialog_type = fd.FOLDER if fd is not None else webview.FOLDER_DIALOG
        with self._state.lock:
            start_dir = self._state.settings.save_dir

        result = self._window.create_file_dialog(
            dialog_type,
            directory=start_dir if os.path.isdir(start_dir) else "",
        )
        if not result:
            return None
        folder = str(result[0] if isinstance(result, (list, tuple)) else result)
        if folder and os.path.isdir(folder):
            with self._state.lock:
                self._state.settings.update({"save_dir": folder})
            return folder
        return None

    def choose_library_folder(self) -> Optional[str]:
        """Open native folder picker and persist the chosen Library root directory."""
        if self._window is None:
            return None
        import webview

        fd = self._get_file_dialog_enum()
        dialog_type = fd.FOLDER if fd is not None else webview.FOLDER_DIALOG
        with self._state.lock:
            start_dir = self._state.settings.library_dir

        result = self._window.create_file_dialog(
            dialog_type,
            directory=start_dir if os.path.isdir(start_dir) else "",
        )
        if not result:
            return None
        folder = str(result[0] if isinstance(result, (list, tuple)) else result)
        if folder:
            with self._state.lock:
                self._state.settings.update({"library_dir": folder})
                self._state.library.ensure_root()
            return folder
        return None

    def reveal_library_item(self, rel_path: str) -> bool:
        """Select a saved Library WebP file in Windows Explorer."""
        try:
            target = self._state.library.resolve_item_path(rel_path)
            return self.reveal_in_explorer(str(target))
        except Exception:
            return False

    def open_library_folder(self) -> bool:
        """Open the Library root directory in Windows Explorer."""
        try:
            root = self._state.library.ensure_root()
            if os.name == "nt":
                os.startfile(str(root))  # noqa: S606
            return True
        except Exception:
            return False

    def reveal_in_explorer(self, path: str) -> bool:
        """Select a saved file in Windows Explorer."""
        if not path:
            return False
        norm = os.path.normpath(path)
        if not os.path.exists(norm):
            return False
        try:
            if os.name == "nt":
                subprocess.Popen(["explorer", f"/select,{norm}"])
            return True
        except Exception:
            return False
