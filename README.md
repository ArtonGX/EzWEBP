<p align="center">
  <img src="app/ui/logo.svg" width="64" height="64" alt="EzWEBP logo">
</p>

<h1 align="center">EzWEBP</h1>

<p align="center">
  A minimal Windows desktop app to download videos &amp; GIFs from X/Twitter and any site, convert and optimize them into lightweight animated WebP files, trim frames, and organize everything in a built-in Library.
</p>

---

## Features

- **Download from anywhere** — Paste links from X / Twitter (`x.com`, `twitter.com`, `fxtwitter.com`, `vxtwitter.com`, multi-clip posts, and GIFs), Reddit, YouTube, TikTok, Giphy, Tenor, or any direct video/GIF URL. Also supports drag-and-drop for local videos, GIFs, WebPs, and PNG/JPG image sequences.
- **Resize & optimize** — Resize percentage slider (`10%–100%`), quick width presets, aspect-ratio lock, 1-click optimization presets (`Crisp`, `Balanced`, `Small`, `Tiny`), quality/FPS/effort controls, lossless mode, frame skipping, and a **Target file size** auto-optimizer to hit an exact KB/MB cap.
- **Built-in Library** — Real folders under `%USERPROFILE%\Pictures\EzWEBP` (configurable in Settings). Create, rename, and delete folders, search and sort, inline-rename cards, **Select mode** for bulk move/delete (including creating a new folder on the fly), and drag cards directly onto folders.
- **Trim & edit** — Video start/end trim bar with live looping preview, animated GIF/WebP trim controls, and a visual frame-by-frame **Trim** editor right inside the Library.
- **1-click Discord copy** — Copy any saved `.webp` file straight to your clipboard and paste it into Discord, Slack, Telegram, or any app with `Ctrl+V`.
- **Flexible saving** — Save to **Library**, **Quick Save** to a custom folder, or **Save As…**, with optional auto-save and default filename patterns.
- **Minimal UI** — Opens in dark mode by default (with a light theme toggle), includes a quick 4-step first-run guide, and checks GitHub for updates.

---

## Download & Run

### Option 1: Standalone App (No Python Needed)
1. Download the latest `.zip` from the **[Releases](https://github.com/ArtonGX/EzWEBP/releases)** page.
2. Extract it anywhere and run **`EzWEBP.exe`**.

### Option 2: Run from Source
Requires **Windows 10/11** and **Python 3.10+** *(check "Add Python to PATH" during installation)*.

1. Clone or download this repository.
2. Double-click **`launch.bat`**.
   - First run automatically sets up a local `.venv` and installs dependencies.
   - Subsequent runs open immediately with no console window.

---

## Tips

- **Age-restricted or login-gated X / Twitter posts**: Open **Settings → Browser cookies** and select your browser (`Chrome`, `Edge`, `Firefox`, or `Brave`).
- **Keyboard shortcuts**: `Ctrl+V` pastes a URL, `Enter` fetches, `Ctrl+Enter` converts, `Ctrl+S` saves, `Esc` closes modals or exits Select mode.

## Updating

- Open **Settings → Check for updates** inside the app (or click the **Update** pill in the top bar when a new version is available).
- If running from source, you can also run **`update.bat`** to pull the latest version and update `yt-dlp`.
