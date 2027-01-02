"""pywebview JS-to-Python bridge for native OS file dialogs and shell reveal."""

from __future__ import annotations

import ctypes
import os
import subprocess
import threading
import time
from ctypes import wintypes
from pathlib import Path
from typing import Optional

from app.server import AppState

WM_NCLBUTTONDOWN = 0x00A1
HTCAPTION = 2
GWL_STYLE = -16
WS_MINIMIZEBOX = 0x00020000
WS_SYSMENU = 0x00080000
DWMWA_WINDOW_CORNER_PREFERENCE = 33
DWMWCP_DONOTROUND = 1
DWMWCP_ROUND = 2
SWP_NOSIZE = 0x0001
SWP_NOZORDER = 0x0004
SWP_NOACTIVATE = 0x0010
SWP_ASYNCWINDOWPOS = 0x4000
SW_MINIMIZE = 6
MONITOR_DEFAULTTONEAREST = 2


class _MONITORINFO(ctypes.Structure):
    _fields_ = [
        ("cbSize", wintypes.DWORD),
        ("rcMonitor", wintypes.RECT),
        ("rcWork", wintypes.RECT),
        ("dwFlags", wintypes.DWORD),
    ]

_RESIZE_EDGE_MAP = {
    "left": 10,          # HTLEFT
    "right": 11,         # HTRIGHT
    "top": 12,           # HTTOP
    "top-left": 13,      # HTTOPLEFT
    "top-right": 14,     # HTTOPRIGHT
    "bottom": 15,        # HTBOTTOM
    "bottom-left": 16,   # HTBOTTOMLEFT
    "bottom-right": 17,  # HTBOTTOMRIGHT
}


def compute_resized_rect(
    edge: str,
    start_rect: tuple[int, int, int, int],
    dx: int,
    dy: int,
    min_w: int,
    min_h: int,
) -> tuple[int, int, int, int]:
    """Compute clamped (left, top, right, bottom) rect for an 8-edge window resize drag."""
    left, top, right, bottom = start_rect
    new_l, new_t, new_r, new_b = left, top, right, bottom
    if "right" in edge:
        new_r = max(left + min_w, right + dx)
    if "bottom" in edge:
        new_b = max(top + min_h, bottom + dy)
    if "left" in edge:
        new_l = min(right - min_w, left + dx)
    if "top" in edge:
        new_t = min(bottom - min_h, top + dy)
    return (new_l, new_t, new_r, new_b)


def _set_window_pos(hwnd: int, x: int, y: int, w: int, h: int) -> None:
    if os.name != "nt" or not hwnd:
        return
    fn = ctypes.windll.user32.SetWindowPos
    fn.argtypes = [
        wintypes.HWND,
        wintypes.HWND,
        ctypes.c_int,
        ctypes.c_int,
        ctypes.c_int,
        ctypes.c_int,
        wintypes.UINT,
    ]
    fn.restype = wintypes.BOOL
    fn(
        wintypes.HWND(hwnd),
        None,
        int(x),
        int(y),
        int(w),
        int(h),
        SWP_NOZORDER | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS,
    )


def _move_window_pos(hwnd: int, x: int, y: int) -> None:
    if os.name != "nt" or not hwnd:
        return
    fn = ctypes.windll.user32.SetWindowPos
    fn.argtypes = [
        wintypes.HWND,
        wintypes.HWND,
        ctypes.c_int,
        ctypes.c_int,
        ctypes.c_int,
        ctypes.c_int,
        wintypes.UINT,
    ]
    fn.restype = wintypes.BOOL
    fn(
        wintypes.HWND(hwnd),
        None,
        int(x),
        int(y),
        0,
        0,
        SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS,
    )


def _get_window_rect(hwnd: int) -> Optional[tuple[int, int, int, int]]:
    if os.name != "nt" or not hwnd:
        return None
    rect = wintypes.RECT()
    ok = ctypes.windll.user32.GetWindowRect(wintypes.HWND(hwnd), ctypes.byref(rect))
    if not ok:
        return None
    return (int(rect.left), int(rect.top), int(rect.right), int(rect.bottom))


def _get_work_area_from_monitor(hmon) -> Optional[tuple[int, int, int, int]]:
    if not hmon:
        return None
    user32 = ctypes.windll.user32
    user32.GetMonitorInfoW.argtypes = [wintypes.HMONITOR, ctypes.POINTER(_MONITORINFO)]
    user32.GetMonitorInfoW.restype = wintypes.BOOL
    mi = _MONITORINFO()
    mi.cbSize = ctypes.sizeof(_MONITORINFO)
    if not user32.GetMonitorInfoW(hmon, ctypes.byref(mi)):
        return None
    wa = mi.rcWork
    return (int(wa.left), int(wa.top), int(wa.right), int(wa.bottom))


def _get_work_area_for_hwnd(hwnd: int) -> Optional[tuple[int, int, int, int]]:
    if os.name != "nt" or not hwnd:
        return None
    user32 = ctypes.windll.user32
    user32.MonitorFromWindow.argtypes = [wintypes.HWND, wintypes.DWORD]
    user32.MonitorFromWindow.restype = wintypes.HMONITOR
    hmon = user32.MonitorFromWindow(wintypes.HWND(hwnd), MONITOR_DEFAULTTONEAREST)
    return _get_work_area_from_monitor(hmon)


def _get_work_area_for_point(x: int, y: int) -> Optional[tuple[int, int, int, int]]:
    if os.name != "nt":
        return None
    user32 = ctypes.windll.user32
    user32.MonitorFromPoint.argtypes = [wintypes.POINT, wintypes.DWORD]
    user32.MonitorFromPoint.restype = wintypes.HMONITOR
    hmon = user32.MonitorFromPoint(wintypes.POINT(int(x), int(y)), MONITOR_DEFAULTTONEAREST)
    return _get_work_area_from_monitor(hmon)


def compute_drag_restore_rect(
    cur_rect: tuple[int, int, int, int],
    normal_rect: Optional[tuple[int, int, int, int]],
    cursor_x: int,
    cursor_y: int,
    min_w: int,
    min_h: int,
    work_top: int,
) -> tuple[int, int, int, int]:
    """Compute restored window rect positioned proportionally under the cursor."""
    cur_l, cur_t, cur_r, cur_b = cur_rect
    cur_w = max(1, cur_r - cur_l)
    cur_h = max(1, cur_b - cur_t)
    if normal_rect is not None:
        nw = max(min_w, normal_rect[2] - normal_rect[0])
        nh = max(min_h, normal_rect[3] - normal_rect[1])
    else:
        nw = max(min_w, int(cur_w * 0.72))
        nh = max(min_h, int(cur_h * 0.75))
    ratio = max(0.08, min(0.92, (cursor_x - cur_l) / cur_w))
    nl = int(round(cursor_x - nw * ratio))
    nt = max(int(work_top), int(cursor_y) - 22)
    return (nl, nt, nl + nw, nt + nh)

OPEN_FILE_TYPES = (
    "Media files (*.mp4;*.webm;*.mov;*.mkv;*.avi;*.m4v;*.gif;*.webp;*.png;*.jpg;*.jpeg;*.bmp)",
    "Videos (*.mp4;*.webm;*.mov;*.mkv;*.avi;*.m4v)",
    "GIF and WebP (*.gif;*.webp)",
    "Images (*.png;*.jpg;*.jpeg;*.bmp)",
    "All files (*.*)",
)
SAVE_WEBP_FILE_TYPES = ("WebP image (*.webp)", "All files (*.*)")
SAVE_GIF_FILE_TYPES = ("GIF image (*.gif)", "All files (*.*)")
LIBRARY_IMPORT_FILE_TYPES = (
    "WebP and GIF (*.webp;*.gif)",
    "WebP Images (*.webp)",
    "GIF Images (*.gif)",
)


class DesktopBridge:
    """Exposed to the frontend via `window.pywebview.api`."""

    def __init__(self, state: AppState) -> None:
        self._state = state
        self._window = None
        self._is_maximized = False
        self._normal_rect: Optional[tuple[int, int, int, int]] = None
        self._interaction_lock = threading.Lock()
        self._interacting = False
        self._hwnd: int = 0
        self._min_w: int = 840
        self._min_h: int = 580

    def _ensure_hwnd(self) -> int:
        if os.name != "nt":
            return 0
        if self._hwnd and ctypes.windll.user32.IsWindow(wintypes.HWND(self._hwnd)):
            return self._hwnd
        form = self._get_winforms_form()
        if form is None:
            return 0
        try:
            self._hwnd = int(form.Handle.ToInt64())
            self._min_w = max(400, int(form.MinimumSize.Width))
            self._min_h = max(300, int(form.MinimumSize.Height))
            return self._hwnd
        except Exception:
            return 0

    def attach_window(self, window) -> None:
        self._window = window
        events = getattr(window, "events", None)
        if events is not None:
            if hasattr(events, "shown"):
                events.shown += lambda: self._configure_frameless_chrome()
            if hasattr(events, "maximized"):
                events.maximized += lambda: self._notify_maximized_state(True)
            if hasattr(events, "restored"):
                events.restored += lambda: self._notify_maximized_state(False)

    def _get_winforms_form(self):
        if os.name != "nt" or self._window is None:
            return None
        try:
            import webview.platforms.winforms as wf

            uid = getattr(self._window, "uid", None)
            if uid is None:
                return None
            return wf.BrowserView.instances.get(uid)
        except Exception:
            return None

    def _run_on_ui_thread(self, fn):
        form = self._get_winforms_form()
        if form is None:
            return None
        if getattr(form, "InvokeRequired", False):
            from System import Action

            holder: dict = {"result": None, "error": None}

            def _run() -> None:
                try:
                    holder["result"] = fn(form)
                except Exception as exc:
                    holder["error"] = exc

            form.Invoke(Action(_run))
            if holder["error"] is not None:
                raise holder["error"]
            return holder["result"]
        return fn(form)

    def _set_corner_preference(self, hwnd: int, rounded: bool) -> None:
        if os.name != "nt" or not hwnd:
            return
        try:
            pref = ctypes.c_int(DWMWCP_ROUND if rounded else DWMWCP_DONOTROUND)
            ctypes.windll.dwmapi.DwmSetWindowAttribute(
                hwnd,
                DWMWA_WINDOW_CORNER_PREFERENCE,
                ctypes.byref(pref),
                ctypes.sizeof(pref),
            )
        except Exception:
            pass

    def _sync_maximized_bounds(self, form) -> None:
        try:
            import System.Windows.Forms as WinForms
            from System.Drawing import Rectangle

            screen = WinForms.Screen.FromControl(form)
            wa = screen.WorkingArea
            sb = screen.Bounds
            form.MaximizedBounds = Rectangle(wa.X - sb.X, wa.Y - sb.Y, wa.Width, wa.Height)
        except Exception:
            pass

    def _configure_frameless_chrome(self) -> None:
        def _apply(form) -> None:
            hwnd = int(form.Handle.ToInt64())
            self._hwnd = hwnd
            try:
                self._min_w = max(400, int(form.MinimumSize.Width))
                self._min_h = max(300, int(form.MinimumSize.Height))
            except Exception:
                pass
            try:
                style = ctypes.windll.user32.GetWindowLongW(wintypes.HWND(hwnd), GWL_STYLE)
                ctypes.windll.user32.SetWindowLongW(
                    wintypes.HWND(hwnd), GWL_STYLE, style | WS_MINIMIZEBOX | WS_SYSMENU
                )
            except Exception:
                pass
            self._set_corner_preference(hwnd, rounded=True)
            self._sync_maximized_bounds(form)

        try:
            self._run_on_ui_thread(_apply)
        except Exception:
            pass

    def _notify_maximized_state(self, maximized: bool) -> None:
        hwnd = self._ensure_hwnd()
        if hwnd:
            self._set_corner_preference(hwnd, rounded=not maximized)

    def window_minimize(self) -> bool:
        if self._window is None:
            return False
        if os.name == "nt":
            hwnd = self._ensure_hwnd()
            if hwnd:
                try:
                    ctypes.windll.user32.ShowWindow(wintypes.HWND(hwnd), SW_MINIMIZE)
                    return True
                except Exception:
                    pass
        try:
            self._window.minimize()
            return True
        except Exception:
            return False

    def window_is_maximized(self) -> bool:
        return bool(self._is_maximized)

    def window_toggle_maximize(self) -> bool:
        if self._window is None:
            return False
        if os.name != "nt" or self._get_winforms_form() is None:
            try:
                if self._is_maximized:
                    self._window.restore()
                    self._is_maximized = False
                else:
                    self._window.maximize()
                    self._is_maximized = True
                return self._is_maximized
            except Exception:
                return self._is_maximized

        hwnd = self._ensure_hwnd()
        if not hwnd:
            return self._is_maximized

        try:
            if self._is_maximized:
                target = self._normal_rect
                if target is None:
                    wa = _get_work_area_for_hwnd(hwnd)
                    nw = max(self._min_w, 1100)
                    nh = max(self._min_h, 720)
                    if wa is not None:
                        nl = wa[0] + max(0, (wa[2] - wa[0] - nw) // 2)
                        nt = wa[1] + max(0, (wa[3] - wa[1] - nh) // 2)
                    else:
                        nl, nt = 80, 60
                    target = (nl, nt, nl + nw, nt + nh)
                nl, nt, nr, nb = target
                nw = max(self._min_w, nr - nl)
                nh = max(self._min_h, nb - nt)
                self._set_corner_preference(hwnd, rounded=True)
                _set_window_pos(hwnd, nl, nt, nw, nh)
                self._is_maximized = False
                return False

            cur = _get_window_rect(hwnd)
            if cur is not None:
                self._normal_rect = cur
            wa = _get_work_area_for_hwnd(hwnd)
            if wa is None:
                return False
            self._set_corner_preference(hwnd, rounded=False)
            _set_window_pos(hwnd, wa[0], wa[1], wa[2] - wa[0], wa[3] - wa[1])
            self._is_maximized = True
            return True
        except Exception:
            return self._is_maximized

    def window_close(self) -> bool:
        if self._window is None:
            return False
        try:
            self._window.destroy()
            return True
        except Exception:
            return False

    def start_window_drag(self) -> bool:
        if self._window is None:
            return False
        if os.name != "nt" or self._get_winforms_form() is None:
            return True
        hwnd = self._ensure_hwnd()
        if not hwnd:
            return False

        with self._interaction_lock:
            if self._interacting:
                return False
            self._interacting = True

        try:
            pt = wintypes.POINT()
            ctypes.windll.user32.GetCursorPos(ctypes.byref(pt))
            start_x, start_y = int(pt.x), int(pt.y)
            cur_rect = _get_window_rect(hwnd)
            if cur_rect is None:
                with self._interaction_lock:
                    self._interacting = False
                return False

            if self._is_maximized:
                wa = _get_work_area_for_hwnd(hwnd)
                work_top = wa[1] if wa is not None else 0
                restored = compute_drag_restore_rect(
                    cur_rect,
                    self._normal_rect,
                    start_x,
                    start_y,
                    self._min_w,
                    self._min_h,
                    work_top,
                )
                self._is_maximized = False
                self._set_corner_preference(hwnd, rounded=True)
                _set_window_pos(
                    hwnd,
                    restored[0],
                    restored[1],
                    restored[2] - restored[0],
                    restored[3] - restored[1],
                )
                start_rect = restored
            else:
                start_rect = cur_rect

            cur_w = start_rect[2] - start_rect[0]
            cur_h = start_rect[3] - start_rect[1]

            def _drag_loop() -> None:
                try:
                    vk_btn = 0x02 if ctypes.windll.user32.GetSystemMetrics(23) else 0x01
                    last_pos = (start_rect[0], start_rect[1])
                    cur_pt = wintypes.POINT()
                    deadline = time.monotonic() + 60.0
                    while (
                        time.monotonic() < deadline
                        and ctypes.windll.user32.IsWindow(wintypes.HWND(hwnd))
                        and (ctypes.windll.user32.GetAsyncKeyState(vk_btn) & 0x8000) != 0
                    ):
                        ctypes.windll.user32.GetCursorPos(ctypes.byref(cur_pt))
                        nx = start_rect[0] + (int(cur_pt.x) - start_x)
                        ny = start_rect[1] + (int(cur_pt.y) - start_y)
                        if (nx, ny) != last_pos:
                            _move_window_pos(hwnd, nx, ny)
                            last_pos = (nx, ny)
                        time.sleep(0.008)

                    # Drag-to-top snap to maximize
                    if ctypes.windll.user32.IsWindow(wintypes.HWND(hwnd)):
                        ctypes.windll.user32.GetCursorPos(ctypes.byref(cur_pt))
                        wa = _get_work_area_for_point(int(cur_pt.x), int(cur_pt.y))
                        if wa is not None and int(cur_pt.y) <= wa[1] + 4:
                            self._normal_rect = (
                                start_rect[0],
                                start_rect[1],
                                start_rect[0] + cur_w,
                                start_rect[1] + cur_h,
                            )
                            self._set_corner_preference(hwnd, rounded=False)
                            _set_window_pos(hwnd, wa[0], wa[1], wa[2] - wa[0], wa[3] - wa[1])
                            self._is_maximized = True
                finally:
                    with self._interaction_lock:
                        self._interacting = False

            threading.Thread(target=_drag_loop, daemon=True).start()
            return True
        except Exception:
            with self._interaction_lock:
                self._interacting = False
            return False

    def start_window_resize(self, edge: str) -> bool:
        norm_edge = (edge or "").strip().lower()
        if norm_edge not in _RESIZE_EDGE_MAP or self._window is None:
            return False
        if os.name != "nt" or self._get_winforms_form() is None:
            return True

        if self._is_maximized:
            return False

        hwnd = self._ensure_hwnd()
        if not hwnd:
            return False

        with self._interaction_lock:
            if self._interacting:
                return False
            self._interacting = True

        try:
            start_rect = _get_window_rect(hwnd)
            if start_rect is None:
                with self._interaction_lock:
                    self._interacting = False
                return False
            pt = wintypes.POINT()
            ctypes.windll.user32.GetCursorPos(ctypes.byref(pt))
            start_pt = (int(pt.x), int(pt.y))
            min_w, min_h = self._min_w, self._min_h

            def _resize_loop() -> None:
                last_rect = start_rect
                try:
                    vk_btn = 0x02 if ctypes.windll.user32.GetSystemMetrics(23) else 0x01
                    cur_pt = wintypes.POINT()
                    deadline = time.monotonic() + 60.0
                    while (
                        time.monotonic() < deadline
                        and ctypes.windll.user32.IsWindow(wintypes.HWND(hwnd))
                        and (ctypes.windll.user32.GetAsyncKeyState(vk_btn) & 0x8000) != 0
                    ):
                        ctypes.windll.user32.GetCursorPos(ctypes.byref(cur_pt))
                        dx = int(cur_pt.x) - start_pt[0]
                        dy = int(cur_pt.y) - start_pt[1]
                        target = compute_resized_rect(norm_edge, start_rect, dx, dy, min_w, min_h)
                        if target != last_rect:
                            nl, nt, nr, nb = target
                            _set_window_pos(hwnd, nl, nt, nr - nl, nb - nt)
                            last_rect = target
                        time.sleep(0.012)
                    self._normal_rect = last_rect
                finally:
                    with self._interaction_lock:
                        self._interacting = False

            threading.Thread(target=_resize_loop, daemon=True).start()
            return True
        except Exception:
            with self._interaction_lock:
                self._interacting = False
            return False

    def set_window_theme(self, theme: str) -> bool:
        if self._window is None:
            return False
        norm = (theme or "dark").strip().lower()
        bg_hex = "#000000" if norm == "oled" else ("#0E0E10" if norm == "dark" else "#F7F7F8")
        form = self._get_winforms_form()
        if form is None:
            return True
        try:
            from System.Drawing import ColorTranslator

            def _set_bg(f) -> bool:
                f.BackColor = ColorTranslator.FromHtml(bg_hex)
                return True

            return bool(self._run_on_ui_thread(_set_bg))
        except Exception:
            return False

    def _get_file_dialog_enum(self):
        import webview

        return getattr(webview, "FileDialog", None)

    def _default_dir(self, preferred: str = "") -> str:
        if preferred and os.path.isdir(preferred):
            return preferred
        downloads = Path.home() / "Downloads"
        if downloads.is_dir():
            return str(downloads)
        return str(Path.home())

    def _invoke_file_dialog(self, *args, **kwargs):
        """Marshal create_file_dialog onto the WinForms STA UI thread on Windows."""
        if self._window is None:
            return None
        if os.name == "nt":
            try:
                import webview.platforms.winforms as wf
                from System import Action

                form = wf.BrowserView.instances.get(self._window.uid)
                if form is not None and form.InvokeRequired:
                    holder: dict = {"result": None, "error": None}

                    def _run() -> None:
                        try:
                            holder["result"] = self._window.create_file_dialog(*args, **kwargs)
                        except Exception as exc:
                            holder["error"] = exc

                    form.Invoke(Action(_run))
                    if holder["error"] is not None:
                        raise holder["error"]
                    return holder["result"]
            except ImportError:
                pass
        return self._window.create_file_dialog(*args, **kwargs)

    def open_files(self) -> list[str]:
        """Open native multi-file picker for videos, GIFs, WebP, and images."""
        if self._window is None:
            return []
        import webview

        fd = self._get_file_dialog_enum()
        dialog_type = fd.OPEN if fd is not None else webview.OPEN_DIALOG
        with self._state.lock:
            start_dir = self._default_dir(self._state.settings.save_dir)

        result = self._invoke_file_dialog(
            dialog_type,
            directory=start_dir,
            allow_multiple=True,
            file_types=OPEN_FILE_TYPES,
        )
        if not result:
            return []
        if isinstance(result, (list, tuple)):
            return [str(p) for p in result if p]
        return [str(result)]

    def open_library_import_files(self) -> list[str]:
        """Open native multi-file picker for importing WebP or GIF files directly to Library."""
        if self._window is None:
            return []
        import webview

        fd = self._get_file_dialog_enum()
        dialog_type = fd.OPEN if fd is not None else webview.OPEN_DIALOG
        with self._state.lock:
            start_dir = self._default_dir(self._state.settings.save_dir)

        result = self._invoke_file_dialog(
            dialog_type,
            directory=start_dir,
            allow_multiple=True,
            file_types=LIBRARY_IMPORT_FILE_TYPES,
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
            start_dir = self._default_dir(self._state.settings.save_dir)
            out_fmt = (self._state.output.output_format if self._state.output else "webp") or "webp"

        raw_name = Path(suggested_name or f"output.{out_fmt}").name
        ext = ".gif" if (raw_name.lower().endswith(".gif") or out_fmt == "gif") else ".webp"
        safe_name = raw_name if raw_name.lower().endswith(ext) else (Path(raw_name).stem + ext)
        file_types = SAVE_GIF_FILE_TYPES if ext == ".gif" else SAVE_WEBP_FILE_TYPES

        result = self._invoke_file_dialog(
            dialog_type,
            directory=start_dir,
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

    def save_source(self, suggested_name: str = "") -> dict:
        """Open native Save As dialog and copy the original source file as-is."""
        if self._window is None:
            return {"cancelled": True}
        with self._state.lock:
            src = self._state.source
            start_dir = self._default_dir(self._state.settings.save_dir)
        if not src or src.kind == "sequence" or not os.path.isfile(src.path):
            return {"cancelled": False, "error": "No original file available to save."}

        import webview

        fd = self._get_file_dialog_enum()
        dialog_type = fd.SAVE if fd is not None else webview.SAVE_DIALOG
        ext = Path(src.path).suffix.lower() or ".mp4"
        ext_upper = ext.lstrip(".").upper()
        base_name = Path(suggested_name or src.filename or src.path).name
        safe_name = base_name if base_name.lower().endswith(ext) else (Path(base_name).stem + ext)
        file_types = (f"{ext_upper} file (*{ext})", "All files (*.*)")

        result = self._invoke_file_dialog(
            dialog_type,
            directory=start_dir,
            save_filename=safe_name,
            file_types=file_types,
        )
        if not result:
            return {"cancelled": True}
        dest = str(result[0] if isinstance(result, (list, tuple)) else result)
        try:
            saved = self._state.save_source_to(dest)
            return {"cancelled": False, "saved_path": saved, "ext": ext_upper}
        except Exception as exc:
            return {"cancelled": False, "error": str(exc)}

    def save_emote_output(self, suggested_name: str = "emote.webp") -> dict:
        """Open native Save As dialog and copy the latest Emote Maker output there."""
        if self._window is None:
            return {"cancelled": True}
        import webview

        fd = self._get_file_dialog_enum()
        dialog_type = fd.SAVE if fd is not None else webview.SAVE_DIALOG
        with self._state.lock:
            start_dir = self._default_dir(self._state.settings.save_dir)
            out_fmt = (self._state.emote_output.output_format if self._state.emote_output else "webp") or "webp"

        raw_name = Path(suggested_name or f"emote.{out_fmt}").name
        ext = ".gif" if (raw_name.lower().endswith(".gif") or out_fmt == "gif") else ".webp"
        safe_name = raw_name if raw_name.lower().endswith(ext) else (Path(raw_name).stem + ext)
        file_types = SAVE_GIF_FILE_TYPES if ext == ".gif" else SAVE_WEBP_FILE_TYPES

        result = self._invoke_file_dialog(
            dialog_type,
            directory=start_dir,
            save_filename=safe_name,
            file_types=file_types,
        )
        if not result:
            return {"cancelled": True}
        dest = str(result[0] if isinstance(result, (list, tuple)) else result)
        try:
            saved = self._state.copy_emote_output_to(dest)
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
            start_dir = self._default_dir(self._state.settings.save_dir)

        result = self._invoke_file_dialog(
            dialog_type,
            directory=start_dir,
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
            start_dir = self._default_dir(self._state.settings.library_dir)

        result = self._invoke_file_dialog(
            dialog_type,
            directory=start_dir,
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
        """Select a saved Library item in Windows Explorer."""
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
