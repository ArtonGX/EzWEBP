"""Entry point for EzWEBP (desktop window by default, or --web for browser mode)."""

from __future__ import annotations

import argparse
import ctypes
import os
import sys
import webbrowser

from app.paths import get_ui_dir, get_webview_storage_dir
from app.server import LocalMediaServer


def _set_windows_app_id() -> None:
    """Set explicit AppUserModelID so Windows taskbar displays EzWEBP's icon cleanly."""
    if os.name != "nt":
        return
    try:
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("EzWEBP.Desktop.App")
    except Exception:
        pass


def _run_browser_fallback(server: LocalMediaServer, url: str) -> int:
    """Open the UI in the default browser if WebView2 desktop mode cannot start."""
    print(f"EzWEBP opened in your browser at {url}", flush=True)
    print("Keep this window open while using EzWEBP. Press Ctrl+C to quit.", flush=True)
    try:
        webbrowser.open(url)
    except Exception:
        pass
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.stop()
        server.state.workspace.cleanup()
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="EzWEBP desktop application")
    parser.add_argument("--web", action="store_true", help="Run HTTP server only (no desktop window)")
    parser.add_argument("--port", type=int, default=0, help="Port for HTTP server (default: ephemeral)")
    args = parser.parse_args()

    if args.web:
        server = LocalMediaServer(port=args.port, desktop_mode=False)
        print(f"EzWEBP running at {server.url}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
        finally:
            server.stop()
            server.state.workspace.cleanup()
        return 0

    _set_windows_app_id()
    server = LocalMediaServer(port=args.port, desktop_mode=True)
    url = server.start()

    try:
        import webview

        from app.bridge import DesktopBridge

        bridge = DesktopBridge(server.state)
        theme = server.state.settings.theme
        bg = "#000000" if theme == "oled" else ("#0E0E10" if theme == "dark" else "#F7F7F8")
        icon_path = get_ui_dir() / "icon.ico"
        icon_arg = str(icon_path) if icon_path.is_file() else None
        storage_dir = get_webview_storage_dir()

        window = webview.create_window(
            "EzWEBP",
            url=url,
            js_api=bridge,
            width=1100,
            height=720,
            min_size=(840, 580),
            frameless=True,
            easy_drag=False,
            shadow=False,
            background_color=bg,
        )
        bridge.attach_window(window)
        webview.start(
            debug=False,
            private_mode=False,
            storage_path=storage_dir,
            icon=icon_arg,
        )
    except Exception as exc:
        print(f"Desktop window unavailable ({exc}); falling back to default browser.", flush=True)
        server.state.desktop_mode = False
        return _run_browser_fallback(server, url)
    finally:
        server.stop()
        server.state.workspace.cleanup()
    return 0


if __name__ == "__main__":
    sys.exit(main())
