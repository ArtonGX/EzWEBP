"""Native Windows clipboard helper for copying .webp files (CF_HDROP) to paste into Discord/apps."""

from __future__ import annotations

import ctypes
import os
import struct
import time

CF_HDROP = 15
GMEM_MOVEABLE = 0x0002
GMEM_ZEROINIT = 0x0040


def build_dropfiles_payload(file_path: str) -> bytes:
    """Build a Windows DROPFILES (Unicode CF_HDROP) binary payload for a single file."""
    abs_path = os.path.abspath(file_path)
    # DROPFILES struct: DWORD pFiles; POINT pt (LONG x, LONG y); BOOL fNC; BOOL fWide;
    header = struct.pack("<IiiII", 20, 0, 0, 0, 1)
    # UTF-16LE path terminated by double null character
    encoded = abs_path.encode("utf-16-le") + b"\x00\x00\x00\x00"
    return header + encoded


def copy_file_to_clipboard(file_path: str) -> None:
    """Place a file on the Windows clipboard (equivalent to Ctrl+C in Explorer)."""
    if os.name != "nt":
        raise RuntimeError("File clipboard copy is only supported on Windows.")
    abs_path = os.path.abspath(file_path)
    if not os.path.isfile(abs_path):
        raise FileNotFoundError(f"File not found: {abs_path}")

    payload = build_dropfiles_payload(abs_path)
    size = len(payload)

    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32

    # Explicit 64-bit safe signatures so handles/pointers are never truncated
    kernel32.GlobalAlloc.argtypes = [ctypes.c_uint, ctypes.c_size_t]
    kernel32.GlobalAlloc.restype = ctypes.c_void_p
    kernel32.GlobalLock.argtypes = [ctypes.c_void_p]
    kernel32.GlobalLock.restype = ctypes.c_void_p
    kernel32.GlobalUnlock.argtypes = [ctypes.c_void_p]
    kernel32.GlobalUnlock.restype = ctypes.c_int
    kernel32.GlobalFree.argtypes = [ctypes.c_void_p]
    kernel32.GlobalFree.restype = ctypes.c_void_p

    user32.OpenClipboard.argtypes = [ctypes.c_void_p]
    user32.OpenClipboard.restype = ctypes.c_int
    user32.EmptyClipboard.argtypes = []
    user32.EmptyClipboard.restype = ctypes.c_int
    user32.SetClipboardData.argtypes = [ctypes.c_uint, ctypes.c_void_p]
    user32.SetClipboardData.restype = ctypes.c_void_p
    user32.CloseClipboard.argtypes = []
    user32.CloseClipboard.restype = ctypes.c_int

    h_global = kernel32.GlobalAlloc(GMEM_MOVEABLE | GMEM_ZEROINIT, size)
    if not h_global:
        raise RuntimeError("Could not allocate memory for clipboard.")

    locked = kernel32.GlobalLock(h_global)
    if not locked:
        kernel32.GlobalFree(h_global)
        raise RuntimeError("Could not lock memory for clipboard.")
    try:
        ctypes.memmove(locked, payload, size)
    finally:
        kernel32.GlobalUnlock(h_global)

    opened = False
    for _ in range(5):
        if user32.OpenClipboard(None):
            opened = True
            break
        time.sleep(0.05)

    if not opened:
        kernel32.GlobalFree(h_global)
        raise RuntimeError("Clipboard is busy — try again in a moment.")

    try:
        if not user32.EmptyClipboard():
            kernel32.GlobalFree(h_global)
            raise RuntimeError("Could not clear clipboard.")
        res = user32.SetClipboardData(CF_HDROP, h_global)
        if not res:
            kernel32.GlobalFree(h_global)
            raise RuntimeError("Could not copy file to clipboard.")
        # Ownership of h_global now belongs to Windows — do NOT call GlobalFree
    finally:
        user32.CloseClipboard()
