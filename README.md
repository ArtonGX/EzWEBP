<p align="center">
  <img src="app/ui/logo.svg" width="64" height="64" alt="EzWEBP logo">
</p>

<h1 align="center">EzWEBP</h1>

<p align="center">
  A minimal Windows desktop app to download videos &amp; GIFs from X / Twitter and any site, crop, trim, resize, and optimize them into lightweight WebP or GIF files, and organize everything in a built-in Library.
</p>

---

## Features

- **Download from anywhere** — Paste links from X / Twitter (`x.com`, `twitter.com`, `fxtwitter.com`, `vxtwitter.com`, multi-clip posts, and GIFs), Reddit, YouTube, TikTok, Giphy, Tenor, or direct media URLs. Supports drag-and-drop for local videos, GIFs, WebPs, and PNG/JPG image sequences.
- **Interactive Crop & Trim** — Visual rule-of-thirds crop overlay with aspect-ratio presets (`Free`, `1:1`, `16:9`, `4:3`, `9:16`), inline dual-range **Trim** bar for videos, GIFs, and animated WebPs, plus a frame-by-frame **Trim** editor in the Library.
- **Resize & optimize** — Sticky percentage slider (snaps to `25%`, `50%`, `75%`; hold `Shift` for free drag), quick width presets, aspect-ratio lock, 1-click presets (`Crisp`, `Balanced`, `Small`, `Tiny`), **Discord upload limit presets** (`Non-Nitro 20 MB`, `Nitro Basic 50 MB`, `Full Nitro 1 GB`, or `No limit`), original FPS readout, lossless mode, frame skipping, and a **Target file size** auto-optimizer.
- **7TV Emote Maker (Windows)** — Dedicated **Emote Maker** tab with popular 7TV size presets (`128×128`, `256×128`, `312×128`, `384×128`), Stretch / Contain / Crop fit modes (with drag-to-reposition panning), visual Crop & inline Trim, 7TV limit checks (`7 MB`, `1000×1000`, `1000 frames`), live `1× / 2× / 4×` chat preview, and auto-save into a dedicated **Emotes** Library section.
- **Creative & original export options** — Inside **More options**: **Boomerang (ping-pong) loop**, playback speed, loop count, reverse playback, and optional **GIF export** — plus **Save Original** to export the raw source file untouched.
- **Built-in Library** — Real folders under `%USERPROFILE%\Pictures\EzWEBP` (configurable in Settings). Hover-to-play animated thumbnails (toggleable in Settings), search & sort, inline rename, drag-to-folder, **Select** mode for bulk move/delete, and **Open in Editor** with in-place **Save Changes**.
- **1-click Copy & clean saving** — Copy any output or Library item straight to your clipboard with `Ctrl+V` support, clear auto-save confirmation strip, and collapsible rename/extra save options (**Library**, **Quick Save**, or **Save As…**).
- **Automatic updates** — Checks GitHub for new releases on startup and updates automatically in one click (for both installer and portable builds).
- **Minimal UI** — Dark mode by default (with a light theme toggle), semantic hover colors, and a quick 4-step first-run guide.

---

## Download & Install

### Option 1: Windows Installer *(Recommended)*
1. Download **`EzWEBP-Setup-vX.X.X.exe`** from the **[Releases](https://github.com/ArtonGX/EzWEBP/releases)** page.
2. Run it — no Python and no admin password needed. It adds Start Menu & optional Desktop shortcuts and uninstalls cleanly from Windows Settings.
3. Future updates install in one click straight from inside the app.

### Option 2: Portable App
1. Download **`EzWEBP-vX.X.X-win64.zip`** from the **[Releases](https://github.com/ArtonGX/EzWEBP/releases)** page.
2. Extract it anywhere and run **`EzWEBP.exe`**.

### Option 3: Android App
1. Download **`EzWEBP-vX.X.X-android.apk`** from the **[Releases](https://github.com/ArtonGX/EzWEBP/releases)** page.
2. Open the APK on your Android phone (Android 9+) to install.
3. Share any link, video, GIF, or image straight from other apps into **EzWEBP** — includes full Crop, Trim, sticky Resize slider, Optimize + Target KB, Boomerang, WebP/GIF export, folder Library with Favorites & bulk select, and in-app GitHub update checking.

### Option 4: Run Windows from Source
Requires **Windows 10/11** and **Python 3.10+** *(check "Add Python to PATH" during installation)*.

1. Clone or download this repository.
2. Double-click **`launch.bat`**.
   - First run sets up a local `.venv` and installs dependencies automatically.
   - Subsequent runs open immediately with no console window.

---

## Tips

- **Age-restricted or login-gated X / Twitter posts**: On Windows, open **Settings → Browser cookies** and select your browser (`Chrome`, `Edge`, `Firefox`, or `Brave`). On Android, use the optional local-only **Settings → X / Twitter account → Sign in** (public posts still fetch anonymously).
- **Keyboard shortcuts**: `Ctrl+V` pastes a URL, `Enter` fetches, `Ctrl+Enter` converts/saves, `Ctrl+S` saves as, `Shift` disables slider snap, `Esc` closes modals or exits Crop/Select mode.
- **First launch on Windows**: If Windows SmartScreen pops up for the unsigned installer, click **More info → Run anyway** (only needed once — in-app updates skip this afterwards).

## Updating

- EzWEBP automatically checks GitHub for updates on startup (you can also click **Settings → Check for updates**).
- Click **Update now** to download, apply, and restart automatically on the latest version.
- Source installs can also run **`update.bat`** to pull the latest changes and update `yt-dlp`.

---

## License

Licensed under the [MIT License](LICENSE).
