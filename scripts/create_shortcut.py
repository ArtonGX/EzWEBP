"""Create Windows Desktop & Start Menu shortcuts for EzWEBP with its own icon and AppUserModelID."""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP_ID = "EzWEBP.Desktop.App"

_PS_SCRIPT = r"""
param(
    [string]$ShortcutPath,
    [string]$TargetPath,
    [string]$Arguments,
    [string]$WorkingDir,
    [string]$IconPath,
    [string]$AppId
)

$shell = New-Object -ComObject WScript.Shell
$sc = $shell.CreateShortcut($ShortcutPath)
$sc.TargetPath = $TargetPath
$sc.Arguments = $Arguments
$sc.WorkingDirectory = $WorkingDir
$sc.IconLocation = "$IconPath,0"
$sc.Description = "EzWEBP - Convert, optimize, and organize WebP animations"
$sc.Save()

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;

public class ShortcutAppId {
    [ComImport, Guid("00021401-0000-0000-C000-000000000046")]
    private class ShellLink {}

    [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99")]
    private interface IPropertyStore {
        int GetCount(out uint cProps);
        int GetAt(uint iProp, out PROPERTYKEY pkey);
        int GetValue(ref PROPERTYKEY key, out PROPVARIANT pv);
        int SetValue(ref PROPERTYKEY key, ref PROPVARIANT pv);
        int Commit();
    }

    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    private struct PROPERTYKEY {
        public Guid fmtid;
        public uint pid;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct PROPVARIANT {
        [FieldOffset(0)] public ushort vt;
        [FieldOffset(8)] public IntPtr ptr;
    }

    public static void Set(string lnkPath, string appId) {
        var link = new ShellLink();
        var file = (IPersistFile)link;
        file.Load(lnkPath, 2); // STGM_READWRITE
        var store = (IPropertyStore)link;
        var key = new PROPERTYKEY {
            fmtid = new Guid("9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3"),
            pid = 5
        };
        var pv = new PROPVARIANT {
            vt = 31, // VT_LPWSTR
            ptr = Marshal.StringToCoTaskMemUni(appId)
        };
        try {
            int hr = store.SetValue(ref key, ref pv);
            if (hr != 0) Marshal.ThrowExceptionForHR(hr);
            hr = store.Commit();
            if (hr != 0) Marshal.ThrowExceptionForHR(hr);
            file.Save(lnkPath, true);
        } finally {
            Marshal.FreeCoTaskMem(pv.ptr);
        }
    }
}
"@

[ShortcutAppId]::Set($ShortcutPath, $AppId)
"""


def create_shortcuts() -> list[Path]:
    if os.name != "nt":
        raise RuntimeError("Windows shortcut creation is only supported on Windows.")

    pythonw = ROOT / ".venv" / "Scripts" / "pythonw.exe"
    target = pythonw if pythonw.is_file() else Path(sys.executable)
    run_py = ROOT / "run.py"
    icon = ROOT / "app" / "ui" / "icon.ico"

    desktop = Path.home() / "Desktop"
    appdata = os.environ.get("APPDATA")
    start_menu = (
        Path(appdata) / "Microsoft" / "Windows" / "Start Menu" / "Programs"
        if appdata
        else None
    )

    destinations: list[Path] = []
    if desktop.is_dir():
        destinations.append(desktop / "EzWEBP.lnk")
    if start_menu and start_menu.is_dir():
        destinations.append(start_menu / "EzWEBP.lnk")

    import tempfile

    created: list[Path] = []
    with tempfile.NamedTemporaryFile(mode="w", suffix=".ps1", delete=False, encoding="utf-8") as tf:
        tf.write(_PS_SCRIPT)
        ps_path = Path(tf.name)
    try:
        for lnk in destinations:
            proc = subprocess.run(
                [
                    "powershell",
                    "-NoProfile",
                    "-ExecutionPolicy", "Bypass",
                    "-File", str(ps_path),
                    "-ShortcutPath", str(lnk),
                    "-TargetPath", str(target),
                    "-Arguments", f'"{run_py}"',
                    "-WorkingDir", str(ROOT),
                    "-IconPath", str(icon),
                    "-AppId", APP_ID,
                ],
                capture_output=True,
                text=True,
                timeout=30,
            )
            if proc.returncode != 0:
                err = (proc.stderr or proc.stdout or "").strip()
                raise RuntimeError(f"Failed to create shortcut {lnk}: {err}")
            created.append(lnk)
    finally:
        ps_path.unlink(missing_ok=True)
    return created


def main() -> int:
    paths = create_shortcuts()
    print("Created EzWEBP shortcuts:")
    for p in paths:
        print(f"  - {p}")
    print()
    print("To pin EzWEBP to your taskbar with its own icon:")
    print("  1. Press Win and search for 'EzWEBP'")
    print("  2. Right-click 'EzWEBP' -> Pin to taskbar")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
